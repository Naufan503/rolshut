pub mod core;
use crate::core::*;
use jni::objects::{JByteArray, JClass, JFloatArray, JIntArray};
use jni::sys::{jboolean, jfloat, jint, jlong};
use jni::JNIEnv;

struct An { a: Analysis, prev: Vec<u8>, gh: usize }

fn floats<'l>(env: &mut JNIEnv<'l>, v: &[f32]) -> JFloatArray<'l> {
    let out = env.new_float_array(v.len() as i32).unwrap();
    env.set_float_array_region(&out, 0, v).unwrap();
    out
}
unsafe fn an<'a>(h: jlong) -> &'a mut An { &mut *(h as *mut An) }

#[no_mangle]
pub extern "system" fn Java_com_olahvideo_Core_create(_: JNIEnv, _: JClass, w: jint, h: jint, fps: jfloat) -> jlong {
    let a = Analysis { distort: vec![], bands: vec![], path: vec![], w: w as usize, h: h as usize, fps };
    let gh = (W * h as usize / w as usize) & !1;
    Box::into_raw(Box::new(An { a, prev: vec![], gh })) as jlong
}
#[no_mangle]
pub extern "system" fn Java_com_olahvideo_Core_destroy(_: JNIEnv, _: JClass, h: jlong) {
    if h != 0 { unsafe { drop(Box::from_raw(h as *mut An)) } }
}
/// gray: 480 x gh
#[no_mangle]
pub extern "system" fn Java_com_olahvideo_Core_push(env: JNIEnv, _: JClass, h: jlong, gray: JByteArray) {
    let s = unsafe { an(h) };
    let cur = env.convert_byte_array(&gray).unwrap();
    if cur.len() != W * s.gh { return; }
    let (next, band, dist) = match (s.a.path.last(), s.a.bands.last()) {
        (Some(last), Some(lb)) => {
            let (m, d, e) = motion(&s.prev, &cur, s.gh);
            (std::array::from_fn(|k| last[k] + m[k]), std::array::from_fn(|i| [lb[i][0] + d[i][0], lb[i][1] + d[i][1]]), e)
        }
        _ => ([0.0; 4], [[0.0; 2]; B], [0.0; 2]),
    };
    s.a.path.push(next);
    s.a.bands.push(band);
    s.a.distort.push(dist);
    s.prev = cur;
}
/// pasangan [mulai, selesai]
#[no_mangle]
pub extern "system" fn Java_com_olahvideo_Core_detectZoom<'l>(env: JNIEnv<'l>, _: JClass<'l>, h: jlong) -> JIntArray<'l> {
    let v: Vec<i32> = detect_zoom(&unsafe { an(h) }.a).iter().flat_map(|&(x, y)| [x as i32, y as i32]).collect();
    let out = env.new_int_array(v.len() as i32).unwrap();
    env.set_int_array_region(&out, 0, &v).unwrap();
    out
}
/// [zoom, lalu 20 angka per frame: 4 koreksi + 8x2 band]
#[no_mangle]
pub extern "system" fn Java_com_olahvideo_Core_plan<'l>(
    mut env: JNIEnv<'l>, _: JClass<'l>, h: jlong, start: jint, end: jint, on: jint, smooth: JIntArray<'l>,
    mode: jint, max_crop: jfloat, jelly: jfloat, keep_zoom: jboolean, zooms: JIntArray<'l>,
) -> JFloatArray<'l> {
    let a = &unsafe { an(h) }.a;
    let mut sm = [0i32; 4];
    env.get_int_array_region(&smooth, 0, &mut sm).unwrap();
    let mut z = vec![0i32; env.get_array_length(&zooms).unwrap() as usize];
    env.get_int_array_region(&zooms, 0, &mut z).unwrap();
    let zooms: Zooms = z.chunks_exact(2).map(|p| (p[0] as usize, p[1] as usize)).collect();
    let end = (end.max(0) as usize).min(a.path.len());
    let g = Seg { start: (start.max(0) as usize).min(end), end, s: Settings {
        on: std::array::from_fn(|k| on & (1 << k) != 0), smooth: sm.map(|x| x as usize),
        mode: mode as usize, max_crop, jelly, keep_zoom: keep_zoom != 0 } };
    let (c, zoom) = plan(a, &g, &zooms);
    let mut v = vec![zoom];
    for x in c { v.extend_from_slice(&x.m); v.extend(x.band.iter().flatten()); }
    floats(&mut env, &v)
}
/// 4 angka per frame untuk seluruh video
#[no_mangle]
pub extern "system" fn Java_com_olahvideo_Core_skew<'l>(mut env: JNIEnv<'l>, _: JClass<'l>, h: jlong, rs: jfloat) -> JFloatArray<'l> {
    let a = &unsafe { an(h) }.a;
    let v: Vec<f32> = (0..a.path.len()).flat_map(|f| skew(a, f, rs)).collect();
    floats(&mut env, &v)
}
/// NaN = tidak bisa diukur
#[no_mangle]
pub extern "system" fn Java_com_olahvideo_Core_autoRs(_: JNIEnv, _: JClass, h: jlong) -> jfloat {
    auto_rs(&unsafe { an(h) }.a).unwrap_or(f32::NAN)
}
#[no_mangle]
pub extern "system" fn Java_com_olahvideo_Core_calCreate(_: JNIEnv, _: JClass) -> jlong {
    Box::into_raw(Box::<Calib>::default()) as jlong
}
/// gray: 480 x 180
#[no_mangle]
pub extern "system" fn Java_com_olahvideo_Core_calPush(env: JNIEnv, _: JClass, c: jlong, gray: JByteArray) {
    let g = env.convert_byte_array(&gray).unwrap();
    if g.len() == W * CAL_H { unsafe { &mut *(c as *mut Calib) }.push(&g); }
}
#[no_mangle]
pub extern "system" fn Java_com_olahvideo_Core_calFinish(_: JNIEnv, _: JClass, c: jlong) -> jfloat {
    let c = unsafe { Box::from_raw(c as *mut Calib) };
    c.finish().unwrap_or(f32::NAN)
}
