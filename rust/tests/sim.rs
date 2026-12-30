use olahcore::core::*;

/// frame bertekstur yang digeser tajam bolak-balik; koreksi harus melawan getaran
#[test]
fn getaran_terkoreksi() {
    let h = 270usize;
    let tex = |x: i32, y: i32| {
        let (a, b) = ((x + 1000) as u32 / 6, (y + 1000) as u32 / 6);
        (a.wrapping_mul(73856093) ^ b.wrapping_mul(19349663)).wrapping_mul(2654435761).to_be_bytes()[0]
    };
    let shift: Vec<i32> = (0..60).map(|f| if f % 2 == 0 { 4 } else { -4 }).collect();
    let frames: Vec<Vec<u8>> = shift.iter().map(|&s| (0..W * h).map(|i| tex((i % W) as i32 - s, (i / W) as i32)).collect()).collect();
    let mut path = vec![[0.0f32; 4]];
    for f in 1..frames.len() {
        let m = motion(&frames[f - 1], &frames[f], h).0;
        path.push(std::array::from_fn(|k| path[f - 1][k] + m[k]));
    }
    let n = path.len();
    let a = Analysis { distort: vec![[0.0; 2]; n], bands: vec![[[0.0; 2]; B]; n], path, w: W, h, fps: 30.0 };
    let s = Settings { on: [true, true, true, false], smooth: [24; 4], mode: 0, max_crop: 1.15, jelly: 0.0, keep_zoom: false };
    let (c, zoom) = plan(&a, &Seg { start: 0, end: n, s }, &vec![]);
    let sisa: f32 = (20..40).map(|f| (shift[f] as f32 + c[f].m[0]).abs()).sum::<f32>() / 20.0;
    println!("sisa getaran {sisa} px (asal 4), zoom {zoom}");
    assert!(sisa < 0.6, "{sisa}");
}
