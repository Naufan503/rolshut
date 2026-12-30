// Diambil dari core.rs versi desktop; hanya bagian FFmpeg yang dibuang.
use rayon::prelude::*;

pub const W: usize = 480;
const GX: usize = 8;
const GY: usize = 10;
pub const B: usize = 8;
pub type Bands = [[f32; 2]; B];
pub type Zooms = Vec<(usize, usize)>;

pub struct Analysis { pub distort: Vec<[f32; 2]>, pub bands: Vec<Bands>, pub path: Vec<[f32; 4]>, pub w: usize, pub h: usize, pub fps: f32 }

#[derive(Clone)]
pub struct Settings {
    pub on: [bool; 4], pub smooth: [usize; 4],
    pub mode: usize, pub max_crop: f32, pub jelly: f32, pub keep_zoom: bool,
}
pub struct Seg { pub start: usize, pub end: usize, pub s: Settings }
pub fn fps(a: &Analysis) -> f32 { a.fps }

pub fn motion(a: &[u8], b: &[u8], h: usize) -> ([f32; 4], Bands, [f32; 2]) {
    let found: Vec<[f32; 4]> = (0..GX * GY).into_par_iter().filter_map(|n| {
        let (x, y) = ((W * (n % GX + 1) / (GX + 1)) as i32, (h * (n / GX + 1) / (GY + 1)) as i32);
        let at = |f: &[u8], x: i32, y: i32| f[y.clamp(0, h as i32 - 1) as usize * W + x.clamp(0, W as i32 - 1) as usize] as i32;
        let (mut lo, mut hi) = (255, 0);
        for v in -8..8 { for u in -8..8 { let g = at(a, x + u, y + v); lo = lo.min(g); hi = hi.max(g); } }
        if hi - lo < 25 { return None; }
        let sad = |dx: i32, dy: i32| {
            let mut e = 0;
            for v in (-8..8).step_by(2) { for u in (-8..8).step_by(2) { e += (at(a, x + u, y + v) - at(b, x + u + dx, y + v + dy)).abs(); } }
            e
        };
        let mut best = (sad(0, 0), 0, 0);
        for dy in (-32..=32).step_by(2) { for dx in (-32..=32).step_by(2) { let e = sad(dx, dy); if e < best.0 { best = (e, dx, dy); } } }
        let (cx, cy) = (best.1, best.2);
        for dy in cy - 1..=cy + 1 { for dx in cx - 1..=cx + 1 { let e = sad(dx, dy); if e < best.0 { best = (e, dx, dy); } } }
        let (be, bx, by) = best;
        let sub = |l: i32, r: i32| { let q = l - 2 * be + r; if q > 0 { (0.5 * (l - r) as f32 / q as f32).clamp(-0.5, 0.5) } else { 0.0 } };
        Some([x as f32 - W as f32 / 2.0, y as f32 - h as f32 / 2.0,
              bx as f32 + sub(sad(bx - 1, by), sad(bx + 1, by)), by as f32 + sub(sad(bx, by - 1), sad(bx, by + 1))])
    }).collect();
    let mut p = found.clone();
    let mut t = [0.0f32; 4];
    for _ in 0..3 {
        if p.len() < 3 { break; }
        let n = p.len() as f32;
        let m: Vec<f32> = (0..4).map(|k| p.iter().map(|q| q[k]).sum::<f32>() / n).collect();
        let (mut s, mut r, mut d) = (0.0, 0.0, 0.0);
        for q in &p {
            let (x, y, u, v) = (q[0] - m[0], q[1] - m[1], q[2] - m[2], q[3] - m[3]);
            s += x * u + y * v; r += x * v - y * u; d += x * x + y * y;
        }
        if d == 0.0 { break; }
        s /= d; r /= d;
        t = [m[2] - s * m[0] + r * m[1], m[3] - r * m[0] - s * m[1], r.atan2(1.0 + s), (1.0 + s).hypot(r).ln()];
        let err = |q: &[f32; 4]| (q[2] - (t[0] + s * q[0] - r * q[1])).hypot(q[3] - (t[1] + r * q[0] + s * q[1]));
        let mut all: Vec<f32> = p.iter().map(&err).collect();
        all.sort_by(f32::total_cmp);
        let limit = all[all.len() / 2] * 2.0 + 0.5;
        p.retain(|q| err(q) <= limit);
    }
    // distorsi rolling shutter: kemiringan & regangan vertikal (tidak terpengaruh rotasi/zoom)
    let distort = match (fit(&p, |q| [1.0, q[0], q[1]], 2), fit(&p, |q| [1.0, q[0], q[1]], 3)) {
        (Some(u), Some(v)) => [u[2] + v[1], v[2] - u[1]],
        _ => [0.0; 2],
    };
    // wobble: lengkungan halus (kuadrat & kubik) dari sisa gerakan, tidak bisa membuat tepi zig-zag
    let (sc, r) = (t[3].exp() * t[2].cos() - 1.0, t[3].exp() * t[2].sin());
    let res: Vec<[f32; 4]> = p.iter().map(|q| [q[0], q[1] / h as f32,
        q[2] - (t[0] + sc * q[0] - r * q[1]), q[3] - (t[1] + r * q[0] + sc * q[1])]).collect();
    let curve: [Option<[f32; 4]>; 2] = std::array::from_fn(|k| fit4(&res, 2 + k));
    let bands = std::array::from_fn(|b| std::array::from_fn(|k| {
        let y = (b + 1) as f32 / 9.0 - 0.5;
        match curve[k] { Some(c) if res.len() >= 20 => (c[2] * (y * y - 1.0 / 12.0) + c[3] * (y * y * y - 0.15 * y)).clamp(-3.0, 3.0), _ => 0.0 }
    }));
    (t, bands, distort)
}

/// kuadrat terkecil dengan N suku
fn solve<const N: usize>(p: &[[f32; 4]], basis: impl Fn(&[f32; 4]) -> [f32; N], col: usize) -> Option<[f32; N]> {
    let mut a = [[0.0f64; N]; N];
    let mut b = [0.0f64; N];
    for q in p {
        let x = basis(q);
        for i in 0..N { b[i] += x[i] as f64 * q[col] as f64; for j in 0..N { a[i][j] += x[i] as f64 * x[j] as f64; } }
    }
    for i in 0..N {
        if a[i][i].abs() < 1e-9 { return None; }
        for r in i + 1..N {
            let f = a[r][i] / a[i][i];
            for c in i..N { a[r][c] -= f * a[i][c]; }
            b[r] -= f * b[i];
        }
    }
    let mut x = [0.0f64; N];
    for i in (0..N).rev() { x[i] = (b[i] - (i + 1..N).map(|j| a[i][j] * x[j]).sum::<f64>()) / a[i][i]; }
    Some(x.map(|v| v as f32))
}
fn fit(p: &[[f32; 4]], basis: impl Fn(&[f32; 4]) -> [f32; 3], col: usize) -> Option<[f32; 3]> {
    if p.len() < 8 { None } else { solve(p, basis, col) }
}
fn fit4(p: &[[f32; 4]], col: usize) -> Option<[f32; 4]> {
    solve(p, |q| { let y = q[1]; [1.0, y, y * y - 1.0 / 12.0, y * y * y - 0.15 * y] }, col)
}

fn smooth(v: &[f32], rad: usize) -> Vec<f32> {
    let (n, rad) = (v.len() as isize, rad.max(1) as isize);
    (0..n).map(|f| {
        let (mut sum, mut tot) = (0.0, 0.0);
        for i in -rad..=rad {
            let g = (-4.5 * (i * i) as f32 / (rad * rad) as f32).exp();
            sum += v[(f + i).clamp(0, n - 1) as usize] * g; tot += g;
        }
        sum / tot
    }).collect()
}
fn fix(v: &[f32], rad: usize) -> Vec<f32> { smooth(v, rad).iter().zip(v).map(|(s, x)| s - x).collect() }

/// tandai bagian yang skalanya berubah terus ke satu arah
pub fn detect_zoom(a: &Analysis) -> Zooms {
    let rate: Vec<f32> = (0..a.path.len()).map(|f| if f == 0 { 0.0 } else { a.path[f][3] - a.path[f - 1][3] }).collect();
    let mut out = Zooms::new();
    let mut start = None;
    for (f, r) in smooth(&rate, 10).iter().chain([0.0].iter()).enumerate() {
        if r.abs() > 0.004 { start.get_or_insert(f); }
        else if let Some(s) = start.take() { if f - s >= 8 { out.push((s, f)); } }
    }
    out
}

#[derive(Clone)]
pub struct Corr { pub m: [f32; 4], pub band: Bands }

/// koreksi per frame untuk satu klip, dan zoom global
pub fn plan(a: &Analysis, g: &Seg, zooms: &Zooms) -> (Vec<Corr>, f32) {
    let s = &g.s;
    let path = &a.path[g.start..g.end];
    let n = path.len();
    let k_px = a.w as f32 / W as f32;
    // pisahkan zoom disengaja dari getaran skala
    let mut zp = vec![0.0f32; n];
    for i in 1..n {
        let f = g.start + i;
        let zooming = zooms.iter().any(|&(x, y)| f >= x && f < y);
        zp[i] = zp[i - 1] + if zooming { path[i][3] - path[i - 1][3] } else { 0.0 };
    }
    let col: [Vec<f32>; 4] = std::array::from_fn(|k| {
        if !s.on[k] { return vec![0.0; n]; }
        let v: Vec<f32> = (0..n).map(|i| path[i][k] - if k == 3 { zp[i] } else { 0.0 }).collect();
        let mut d = fix(&v, s.smooth[k]);
        if k == 3 && !s.keep_zoom { for (x, z) in d.iter_mut().zip(fix(&zp, 8)) { *x += z; } }
        d
    });
    let mut c: Vec<Corr> = (0..n).map(|i| Corr {
        m: [col[0][i] * k_px, col[1][i] * k_px, col[2][i], col[3][i].exp()],
        band: [[0.0; 2]; B],
    }).collect();
    for b in 0..B { for k in 0..2 {
        let v: Vec<f32> = a.bands[g.start..g.end].iter().map(|x| x[b][k]).collect();
        for (i, d) in fix(&v, 8).iter().enumerate() { c[i].band[b][k] = d * k_px * s.jelly; }
    }}
    let (hw, hh) = (a.w as f32 / 2.0, a.h as f32 / 2.0);
    let corners = [(-hw, -hh), (hw, -hh), (hw, hh), (-hw, hh)];
    let mut zoom = 1.0f32;
    if s.mode == 0 {
        // kurangi koreksi hanya di sekitar hentakan besar, supaya seluruh klip tidak ikut di-crop dalam
        let limit = s.max_crop.max(1.0);
        let weaken = |m: [f32; 4], k: f32| [m[0] * k, m[1] * k, m[2] * k, 1.0 + (m[3] - 1.0) * k];
        let strength: Vec<f32> = c.iter().map(|x| {
            if need(x.m, hw, hh) <= limit { return 1.0; }
            let (mut lo, mut hi) = (0.0, 1.0);
            for _ in 0..12 { let k = (lo + hi) / 2.0; if need(weaken(x.m, k), hw, hh) <= limit { lo = k } else { hi = k } }
            lo
        }).collect();
        let r = (fps(a) / 2.0) as usize;
        let low: Vec<f32> = (0..n).map(|i| strength[i.saturating_sub(r)..(i + r + 1).min(n)].iter().fold(1.0f32, |m, &v| m.min(v))).collect();
        for (x, k) in c.iter_mut().zip(smooth(&low, r)) { x.m = weaken(x.m, k); }
    }
    for x in &c {
        let m = x.m;
        let (sin, cos) = m[2].sin_cos();
        if s.mode == 0 {
            zoom = zoom.max(need(m, hw, hh));
        } else if s.mode == 2 {
            // sudut gambar harus tetap di dalam layar
            for &(x, y) in &corners {
                let u = m[3] * (cos * x - sin * y) + m[0];
                let v = m[3] * (sin * x + cos * y) + m[1];
                zoom = zoom.min(hw / u.abs().max(1.0)).min(hh / v.abs().max(1.0));
            }
        }
    }
    (c, zoom)
}

/// zoom minimum supaya sudut layar tetap di dalam gambar
fn need(m: [f32; 4], hw: f32, hh: f32) -> f32 {
    let (sin, cos) = m[2].sin_cos();
    let inside = |z: f32| [(-hw, -hh), (hw, -hh), (hw, hh), (-hw, hh)].iter().all(|&(x, y)| {
        let (u, v) = (x / z - m[0], y / z - m[1]);
        ((cos * u + sin * v) / m[3]).abs() <= hw + 0.5 && ((-sin * u + cos * v) / m[3]).abs() <= hh + 0.5
    });
    let (mut lo, mut hi) = (1.0, 2.0);
    for _ in 0..12 { let z = (lo + hi) / 2.0; if inside(z) { hi = z } else { lo = z } }
    hi
}

/// kecepatan kamera di tengah frame f (piksel analisis per frame)
fn velocity(a: &Analysis, f: usize) -> [f32; 2] {
    let (p, n) = (f.saturating_sub(1), (f + 1).min(a.path.len() - 1));
    let d = (n - p).max(1) as f32;
    [(a.path[n][0] - a.path[p][0]) / d, (a.path[n][1] - a.path[p][1]) / d]
}
/// pergeseran baris atas->bawah akibat rolling shutter, dalam piksel video asli
/// [geser x, geser y, lengkung x, lengkung y]; lengkung = percepatan selama waktu baca sensor
pub fn skew(a: &Analysis, f: usize, rs: f32) -> [f32; 4] {
    let k = a.w as f32 / W as f32;
    let v = velocity(a, f);
    let acc: [f32; 2] = std::array::from_fn(|i| {
        if f == 0 || f + 1 >= a.path.len() { return 0.0; }
        // dibatasi supaya salah baca gerak tidak membengkokkan gambar
        (a.path[f + 1][i] - 2.0 * a.path[f][i] + a.path[f - 1][i]).clamp(-20.0, 20.0)
    });
    [v[0] * k * rs, v[1] * k * rs, acc[0] * k * rs * rs, acc[1] * k * rs * rs]
}

/// taksir nilai rolling shutter langsung dari video yang sedang diedit
pub fn auto_rs(a: &Analysis) -> Result<f32, String> {
    let gh = ((W * a.h / a.w) & !1) as f32;
    let mut s: Vec<(f32, f32)> = Vec::new(); // (perubahan kecepatan / tinggi, distorsi)
    for f in 1..a.path.len() {
        let (v0, v1) = (velocity(a, f - 1), velocity(a, f));
        for k in 0..2 {
            let (x, y) = ((v1[k] - v0[k]) / gh, a.distort[f][k]);
            if x.abs() > 0.5 / gh && x.abs() < 20.0 / gh && y.abs() < 0.1 { s.push((x, y)); }
        }
    }
    let fail = || "Guncangan di video ini kurang untuk diukur, pakai kalibrasi pola".to_string();
    if s.len() < 30 { return Err(fail()); }
    // regresi tahan pencilan (bobot Huber)
    let (mut k, mut se) = (0.0f32, 1.0f32);
    for _ in 0..8 {
        let mut e: Vec<f32> = s.iter().map(|q| (q.1 - k * q.0).abs()).collect();
        e.sort_by(f32::total_cmp);
        let c = (2.0 * e[e.len() / 2]).max(1e-5);
        let w = |q: &(f32, f32)| (c / (q.1 - k * q.0).abs().max(c)).min(1.0);
        let (num, den) = s.iter().fold((0.0, 0.0), |(x, y), q| (x + w(q) * q.0 * q.1, y + w(q) * q.0 * q.0));
        let ss: f32 = s.iter().map(|q| w(q) * (q.1 - num / den * q.0).powi(2)).sum();
        se = (ss / (s.len() - 1) as f32 / den).sqrt();
        k = num / den;
    }
    if se > 0.12 || k.abs() > 1.2 { return Err(fail()); }
    Ok(k.clamp(-1.0, 1.0))
}


pub const CAL_H: usize = 180;
#[derive(Default)]
pub struct Calib { prev: Vec<u8>, vel: Vec<f32>, tilt: Vec<f32> }
impl Calib {
    pub fn push(&mut self, cur: &[u8]) {
        let h = CAL_H;
    let shift = |a: &[u8], ya: usize, b: &[u8], yb: usize| {
        let e: Vec<i32> = (-60i32..=60).map(|d| (60..W - 60).map(|x| (b[yb * W + x] as i32 - a[ya * W + (x as i32 - d) as usize] as i32).abs()).sum()).collect();
        let i = (0..e.len()).min_by_key(|&i| e[i]).unwrap();
        let mut v = i as f32 - 60.0;
        if i > 0 && i < 120 { let q = e[i - 1] - 2 * e[i] + e[i + 1]; if q > 0 { v += 0.5 * (e[i - 1] - e[i + 1]) as f32 / q as f32; } }
        v
    };
        if !self.prev.is_empty() {
            self.vel.push(shift(&self.prev, h / 2, cur, h / 2));
            self.tilt.push(shift(cur, h / 5, cur, h * 4 / 5) / 0.6);
        }
        self.prev = cur.to_vec();
    }
    pub fn finish(&self) -> Result<f32, String> {
        let (vel, tilt) = (&self.vel, &self.tilt);
    let s: Vec<(f32, f32)> = (0..vel.len().saturating_sub(1)).filter_map(|i| {
        let (a, b) = (vel[i], vel[i + 1]);
        let v = (a + b) / 2.0;
        (v.abs() > 2.0 && a.abs() < 55.0 && b.abs() < 55.0).then_some((v, tilt[i]))
    }).collect();
    if s.len() < 10 { return Err("Gerakan kurang terbaca, rekam ulang".into()); }
    let n = s.len() as f32;
    let (mv, ms) = (s.iter().map(|q| q.0).sum::<f32>() / n, s.iter().map(|q| q.1).sum::<f32>() / n);
    let (num, den) = s.iter().fold((0.0, 0.0), |(x, y), q| (x + (q.0 - mv) * (q.1 - ms), y + (q.0 - mv) * (q.0 - mv)));
    if den / n < 9.0 { return Err("Gerakkan kamera ke kanan DAN kiri".into()); }
    Ok((num / den).clamp(-1.0, 1.0))
}
}
