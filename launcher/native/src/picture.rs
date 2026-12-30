//! What is behind the glass: a wallpaper or a capture of the screen, at half size, sharp and blurred.
//! This is the pixel half of Scene.java.

use crate::{Pixels, averages};
use crate::planes::{Area, ONE, Planes, Work};
use std::borrow::Cow;

/// How bright the wallpaper stays behind the app grid.
const GRID_LIGHT: f32 = 0.6;

pub struct Picture {
    pub half: Planes,
    soft: Soft,
}

/// A wide blur is kept, shrunk. A narrow one can't be shrunk, so it's worked out when and where it's
/// needed, which costs less than keeping it: glass only covers part of the screen.
enum Soft { Kept(Planes), Later(usize) }

impl Picture {
    /// From a wallpaper the size of the screen, which is also made ready to show: its black made
    /// truly black, and shaded behind the app's name.
    pub fn new(screen: &mut Pixels, radius: usize) -> Picture {
        let (w, h) = (screen.w, screen.h);
        let floor = flat_dark(screen);
        let mut half = Planes::new(w / 2, h / 2);
        let mut veil = Veil::new(w, h);
        for y in 0..h {
            blacken(screen.row(y), floor);
            veil.over(screen.row(y), y);
            if y % 2 == 0 { continue; }
            let [r, g, b] = half.rows_mut(y / 2);
            for (((p, r), g), b) in averages(screen.seen(y - 1), screen.seen(y)).zip(r).zip(g).zip(b) { (*r, *g, *b) = (p[0], p[1], p[2]); }
        }
        Picture::of(half, radius)
    }

    /// From a capture that is already half size.
    pub fn from_half(shot: &mut Pixels, radius: usize) -> Picture {
        let mut half = Planes::new(shot.w, shot.h);
        for y in 0..shot.h {
            let [r, g, b] = half.rows_mut(y);
            for (((p, r), g), b) in shot.row(y).iter().zip(r).zip(g).zip(b) { (*r, *g, *b) = (p[0], p[1], p[2]); }
        }
        Picture::of(half, radius)
    }

    fn of(half: Planes, radius: usize) -> Picture {
        let soft = if radius >= 10 { Soft::Kept(half.shrunk_blur(radius)) } else { Soft::Later(radius) };
        Picture { half, soft }
    }

    /// The blurred copy, good for at least `area`.
    pub fn soft(&self, area: Area) -> Cow<'_, Planes> {
        match &self.soft {
            Soft::Kept(p) => Cow::Borrowed(p),
            Soft::Later(r) => Cow::Owned(self.half.blurred(area, *r)),
        }
    }

    /// `area` part of the way, `t`, from the picture itself to how it looks behind the app grid.
    pub fn on_the_way(&self, area: Area, t: f32) -> Planes {
        let soft = self.soft(area);
        let (sharp, blurred) = (((1.0 - t) * 32768.0) as u32, (GRID_LIGHT * t * 32768.0) as u32);
        let mut out = Planes::piece(area);
        let (mut line, mut work) = (vec![0u16; out.w], Work::default());
        for c in 0..3 { for y in 0..out.h {
            soft.line(c, (area.y0 + y) as i32 * ONE, area.x0 as i32, &mut line, &mut work);
            let half = &self.half.row(c, area.y0 + y)[area.x0..];
            for ((o, &a), &b) in out.row_mut(c, y).iter_mut().zip(half).zip(&line) {
                *o = (((a as u32) << 8) * sharp + b as u32 * blurred >> 23) as u8;
            }
        } }
        out
    }

    /// The blurred copy at `light` of its brightness. A little noise stops its darks from showing bands on a TV.
    pub fn dimmed(&self, out: &mut Pixels, light: f32) {
        let soft = self.soft(self.half.whole());
        let light = (light * 32768.0 + 0.5) as i32;
        let mut noise = Noise::new();
        let mut work = Work::default();
        let mut lines = [0; 3].map(|_| vec![0u16; out.w]);
        let mut grain = vec![[0i16; 8]; out.w.div_ceil(8)];
        for y in 0..out.h {
            for (c, line) in lines.iter_mut().enumerate() { soft.line(c, y as i32 * ONE, 0, line, &mut work); }
            for g in &mut grain { *g = noise.next(); }
            let [r, g, b] = &lines;
            for ((((o, r), g), b), &n) in out.row(y).iter_mut().zip(r).zip(g).zip(b).zip(grain.as_flattened()) {
                let level = |v: u16| ((v as i32 * light >> 15) + n as i32 >> 8).clamp(0, 255) as u8;
                let seen = if *r.max(g).max(b) < 4 * 256 - 128 { 0 } else { 255 };   // black stays off on an OLED
                *o = [level(*r) & seen, level(*g) & seen, level(*b) & seen, 255];
            }
        }
    }

    /// Memory held, in bytes.
    pub fn bytes(&self) -> usize {
        size_of::<Picture>() + self.half.bytes() + if let Soft::Kept(p) = &self.soft { p.bytes() } else { 0 }
    }
}

/// Two dice for each pixel, as Java's was: from -0.5 to 1.5 and mostly around 0.5, in 1/256ths.
/// Marsaglia's xorshift, eight side by side.
struct Noise([u32; 8]);

impl Noise {
    fn new() -> Noise { Noise(std::array::from_fn(|i| 0x9E37_79B9u32.wrapping_mul(2 * i as u32 + 5))) }

    #[inline(always)]
    fn next(&mut self) -> [i16; 8] {
        for v in &mut self.0 { *v ^= *v << 13; *v ^= *v >> 17; *v ^= *v << 5; }
        self.0.map(|v| ((v >> 8 & 255) + (v >> 20 & 255)) as i16 - 128)
    }
}

/// Pictures that look black often sit a few levels above it, which an OLED shows as grey. Finds the
/// level such a picture's flat background ends at, or None when it hasn't got one.
fn flat_dark(p: &mut Pixels) -> Option<i32> {
    let mut count = [0usize; 24];
    for y in 0..p.h { for some in p.row(y).chunks(64) {
        let mut most = [255u8; 64];
        for (m, c) in most.iter_mut().zip(some) { *m = c[0].max(c[1]).max(c[2]); }
        if most.iter().fold(255, |a, &b| a.min(b)) >= 24 { continue; }
        for m in most { if m < 24 { count[m as usize] += 1; } }
    } }
    let mut floor = 0;
    for i in 1..24 { if count[i] > count[floor] { floor = i; } }
    if count[floor] < p.w * p.h / 50 { None } else { Some(floor as i32 + 2) }   // and the JPEG noise around it
}

/// Everything above the floor is stretched to fill the gap.
fn blacken(row: &mut [[u8; 4]], floor: Option<i32>) {
    let floor = floor.unwrap_or(0);
    let stretch = stretch(floor);
    for p in row {
        for v in &mut *p { *v = level(*v, floor, stretch); }
        p[3] = 255;
    }
}

fn stretch(floor: i32) -> u32 { (255u32 << 16).div_ceil(255 - floor as u32) }

#[inline(always)]
fn level(v: u8, floor: i32, stretch: u32) -> u8 { ((v.saturating_sub(floor as u8) as u32 * stretch + 32768) >> 16) as u8 }

/// Settles the wallpaper a little behind the app's name, so white text always reads: a black oval
/// that fades out from its middle.
struct Veil { w: f32, h: f32, row: Vec<[u32; 2]> }   // for each pixel, how much gets through in 65536ths, and what to round it with

impl Veil {
    fn new(w: usize, h: usize) -> Veil { Veil { w: w as f32, h: h as f32, row: vec![[0; 2]; w] } }

    fn over(&mut self, row: &mut [[u8; 4]], y: usize) {
        let (cx, rx) = (self.w * 0.12, self.w * 0.36);
        let v = (y as f32 + 0.5 - self.h * 0.085) / (self.h * 0.24);
        if v.abs() >= 1.0 { return; }
        let half = (1.0 - v * v).sqrt() * rx;
        let (from, to) = ((cx - half).max(0.0) as usize / 8 * 8, (((cx + half) as usize / 8 + 1) * 8).min(row.len()));
        // Worked out every 8 pixels, and evenly spaced in between.
        let through = |x: usize| {
            let u = (x as f32 + 0.5 - cx) / rx;
            (65536.0 * (1.0 - darkness((u * u + v * v).sqrt()) / 255.0) + 0.5) as i32
        };
        let dither = dither(y);
        let mut k = through(from);
        for (i, some) in self.row[from..to].chunks_mut(8).enumerate() {
            let next = through(from + 8 * i + 8);
            for (j, o) in some.iter_mut().enumerate() {
                let k = (k + ((next - k) * j as i32 >> 3)) as u32;
                *o = [k, 32768 + if k < 65536 { dither[j] } else { 0 }];   // outside the oval nothing changes, dither included
            }
            k = next;
        }
        for (p, &[k, up]) in row[from..to].iter_mut().zip(&self.row[from..to]) {
            let of = |v: u8| (v as u32 * k + up >> 16) as u8;
            *p = [of(p[0]), of(p[1]), of(p[2]), 255];
        }
    }
}

/// The black's strength, 0..255, by distance from the oval's middle to its rim at 1.
fn darkness(r: f32) -> f32 {
    const AT: [f32; 4] = [0.0, 0.4, 0.75, 1.0];
    const DARK: [f32; 4] = [148.0, 112.0, 43.0, 0.0];
    for i in 0..3 { if r < AT[i + 1] { return DARK[i] + (DARK[i + 1] - DARK[i]) * (r - AT[i]) / (AT[i + 1] - AT[i]); } }
    0.0
}

/// One row of the 8x8 pattern Android's software canvas dithers gradients with, in 65536ths of a
/// level. It could only ever brighten this one, as a black can't go below black.
fn dither(y: usize) -> [u32; 8] {
    std::array::from_fn(|x| {
        let y = y ^ x;
        let m = (y & 1) << 5 | (x & 1) << 4 | (y & 2) << 2 | (x & 2) << 1 | (y & 4) >> 1 | (x & 4) >> 2;
        (m as u32 * 1024).saturating_sub(63 * 512)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pixels(data: &mut [u8], w: usize, h: usize) -> Pixels<'_> { Pixels { data, stride: w * 4, w, h } }

    #[test]
    fn levels_match_javas_rounding() {
        for floor in 0..26 { for v in 0..256 {
            let java = if v < floor { 0 } else { ((v - floor) as f32 * 255.0 / (255 - floor) as f32 + 0.5).floor() as u8 };
            assert_eq!(level(v as u8, floor, stretch(floor)), java, "{v} over {floor}");
        } }
    }

    #[test]
    fn shading_matches_the_gradient() {
        let (w, h) = (1920, 1080);
        let mut data: Vec<u8> = (0..w * h).flat_map(|i| [255, (i * 7 % 256) as u8, 0, 255]).collect();
        let before = data.clone();
        let mut p = pixels(&mut data, w, h);
        let mut veil = Veil::new(w, h);
        for y in 0..h { veil.over(p.row(y), y); }
        for (i, (a, b)) in data.chunks(4).zip(before.chunks(4)).enumerate() {
            let (u, v) = (((i % w) as f32 + 0.5 - w as f32 * 0.12) / (w as f32 * 0.36), ((i / w) as f32 + 0.5 - h as f32 * 0.085) / (h as f32 * 0.24));
            let k = 1.0 - darkness((u * u + v * v).sqrt()) / 255.0;
            for c in 0..3 { assert!((a[c] as f32 - b[c] as f32 * k).abs() < 1.3, "{i}: {a:?} {b:?} {k}"); }
            assert_eq!((a[2], a[3]), (0, 255));
        }
    }

    #[test]
    fn a_flat_dark_background_turns_black() {
        let (w, h) = (200, 100);
        let mut data: Vec<u8> = (0..w * h).flat_map(|i| if i % 3 == 0 { [200, 90, 255, 255] } else { [6, 7, 5, 255] }).collect();
        let p = Picture::new(&mut pixels(&mut data, w, h), 3);
        assert_eq!(data[4..8], [0, 0, 0, 255]);
        let end = (w * h - 2) / 3 * 3 * 4;   // far from the shading
        assert_eq!(data[end..end + 4], [198, 84, 255, 255]);
        assert_eq!((p.half.w, p.half.h), (100, 50));
    }

    #[test]
    fn dimming_keeps_black_and_brightness() {
        for (v, light, want) in [(3u8, 0.6, 0.0), (0, 1.0, 0.0), (100, 0.6, 60.0), (255, 0.6, 153.0), (40, 0.33, 13.2)] {
            let mut shot = vec![v; 160 * 90 * 4];
            let p = Picture::from_half(&mut pixels(&mut shot, 160, 90), 24);
            let mut out = vec![0; 160 * 90 * 4];
            p.dimmed(&mut pixels(&mut out, 160, 90), light);
            let mean = out.chunks(4).map(|p| p[1] as f32).sum::<f32>() / (160.0 * 90.0);
            assert!((mean - want).abs() < 0.15, "{v} at {light}: {mean}");
            assert!(out.chunks(4).all(|p| p[3] == 255 && p[0] == p[1] && (p[0] as f32 - want).abs() < 2.0));
        }
    }
}
