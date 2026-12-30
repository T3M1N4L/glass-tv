//! Paints glass over a picture: Lens.java's bake(). Each row is gathered first, then coloured.
//!
//! Most of a row shows what is straight behind it, or straight above or below, and that is a plain
//! stretch of the picture's rows. Only the corners and the sides need a look-up for each pixel.

use crate::{Pixels, averages};
use crate::lens::{Bend, Kind, Lens, Run};
use crate::picture::Picture;
use crate::planes::{Planes, Work};
use std::ops::Range;

#[derive(Clone, Copy)]
pub enum Behind {
    /// The picture as it is, or `travel` of the way (0..1) to its blurred and dimmed look.
    Sharp { travel: f32 },
    /// Its blurred copy, sharp towards the edges.
    Soft,
    /// Blurred by a few pixels whatever its own copy is, for the clock.
    Smoked,
}

/// How much further blue is bent than green, and red less: the colour fringes along a glass edge. In 32768ths.
const SPLIT: [i32; 3] = [28508, 32768, 37028];

/// `out` is as big as the lens, or half that each way.
pub fn bake(lens: &Lens, picture: &Picture, left: i32, top: i32, dim: f32, behind: Behind, out: &mut Pixels) {
    let area = lens.area(left, top, picture.half.w, picture.half.h);
    let (mixed, soft);
    let (sharp, soft) = match behind {
        Behind::Sharp { travel } if travel > 0.0 => { mixed = picture.on_the_way(area, travel); (&mixed, None) }
        Behind::Sharp { .. } => (&picture.half, None),
        Behind::Soft => { soft = picture.soft(area); (&picture.half, Some(&*soft)) }
        Behind::Smoked => { mixed = picture.half.blurred(area, 5); (&picture.half, Some(&mixed)) }
    };
    let mut row = Row::new(lens, sharp, soft, left, top, dim);
    if out.w == lens.w {
        for y in 0..lens.h { row.gather(y); row.paint(y, out.row(y)); }
        return;
    }
    let (mut a, mut b) = (vec![[0u8; 4]; lens.w], vec![[0u8; 4]; lens.w]);
    for y in 0..out.h {
        row.gather(2 * y); row.paint(2 * y, &mut a);
        row.gather(2 * y + 1); row.paint(2 * y + 1, &mut b);
        for (o, p) in out.row(y).iter_mut().zip(averages(&a, &b)) { *o = p; }
    }
}

/// One row of the glass. Colours are in 64ths of a level.
struct Row<'a> {
    lens: &'a Lens,
    sharp: &'a Planes,
    soft: Option<&'a Planes>,
    left: i32,
    top: i32,
    dim: Option<i16>,   // in 32768ths
    near: f32,          // for ease(): all sharp from 14 pixels away, then fading a little towards the lens's reach
    full: f32,
    fades: f32,
    rgb: [Vec<i16>; 3],
    light: Vec<u8>,
    alpha: Vec<u8>,
    shade: Vec<u8>,
    blur: Vec<i16>,     // spare
    line: Vec<u16>,     // spare
    work: Work,
}

/// Where the middle of a screen pixel is in the half-size picture, 16.16.
fn halfway(at: i32) -> i32 { at * 32768 - 16384 }

impl<'a> Row<'a> {
    fn new(lens: &'a Lens, sharp: &'a Planes, soft: Option<&'a Planes>, left: i32, top: i32, dim: f32) -> Row<'a> {
        let w = lens.w;
        let pixel = 1.0 / (1 << lens.fine) as f32;
        Row { near: pixel / 14.0, full: 1.0 / 0.45, fades: pixel / (0.45 * lens.reach),
              lens, sharp, soft, left, top, dim: (dim < 1.0).then_some((dim * 32768.0) as i16), rgb: [0; 3].map(|_| vec![0; w]),
              light: vec![0; w], alpha: vec![0; w], shade: vec![255; w], blur: vec![0; w], line: vec![], work: Work::default() }
    }

    /// Fills in the row's colours, light and coverage.
    fn gather(&mut self, y: usize) {
        let lens = self.lens;
        let (runs, between, like) = lens.row(y);
        let mut x = 0;
        for run in runs {
            self.gap(x..run.x as usize, y, &between, like);
            self.bent(run, y);
            x = (run.x + run.len) as usize;
        }
        self.gap(x..lens.w, y, &between, like);
        if let Some(dim) = self.dim { for v in self.rgb.iter_mut().flatten() { *v = part(*v, dim); } }
        if let Some(s) = &lens.shadows { s.row(y, &mut self.shade); }
    }

    /// Pixels that aren't stored: `like` this between the corners, at rest elsewhere.
    fn gap(&mut self, x: Range<usize>, y: usize, between: &Range<usize>, like: Bend) {
        if like == self.lens.rest { return self.even(x, y, like); }
        let from = between.start.clamp(x.start, x.end);
        let to = between.end.clamp(from, x.end);
        self.even(x.start..from, y, self.lens.rest);
        self.even(from..to, y, like);
        self.even(to..x.end, y, self.lens.rest);
    }

    /// How much of the sharp picture shows where it's softened, in 32768ths: it eases in from the soft middle.
    fn ease(&self, dx: i32, dy: i32) -> i32 {
        let far = ((dx * dx + dy * dy) as f32).sqrt();
        ((far * self.near).min(1.0) * (self.full - far * self.fades).clamp(0.25, 1.0) * 32768.0) as i32
    }

    /// Neighbours that all bend light alike, and never sideways.
    fn even(&mut self, x: Range<usize>, y: usize, b: Bend) {
        if x.is_empty() { return; }
        self.light[x.clone()].fill(b.light);
        self.alpha[x.clone()].fill(b.alpha);
        if b.alpha == 0 { return; }
        let dy = b.dy as i32;
        let (from, at) = (self.left + x.start as i32, halfway(self.top + y as i32));
        let ease = self.ease(0, dy);
        for c in 0..3 {
            let out = &mut self.rgb[c][x.clone()];
            if dy == 0 { stretch(self.soft.unwrap_or(self.sharp), c, at, from, out, &mut self.line, &mut self.work); continue; }
            stretch(self.sharp, c, at + (dy * SPLIT[c] >> self.lens.fine), from, out, &mut self.line, &mut self.work);
            let Some(soft) = self.soft else { continue };
            let blur = &mut self.blur[x.clone()];
            stretch(soft, c, at + (dy * SPLIT[1] >> self.lens.fine), from, blur, &mut self.line, &mut self.work);
            for (o, &s) in out.iter_mut().zip(blur.iter()) { *o = (s as i32 + ((*o as i32 - s as i32) * ease >> 15)) as i16; }
        }
    }

    fn bent(&mut self, run: &Run, y: usize) {
        let at = run.at as usize..run.at as usize + run.len as usize;
        let fine = self.lens.fine;
        let sy = halfway(self.top + y as i32);
        for (i, (&[dx, dy], &[light, alpha])) in self.lens.bends[at.clone()].iter().zip(&self.lens.lights[at]).enumerate() {
            let x = run.x as usize + i;
            (self.light[x], self.alpha[x]) = (light, alpha);
            if alpha == 0 { continue; }
            let (dx, dy, sx) = (dx as i32, dy as i32, halfway(self.left + x as i32));
            if (dx, dy) == (0, 0) {
                let from = self.soft.unwrap_or(self.sharp);
                let spot = from.spot(sx, sy);
                for c in 0..3 { self.rgb[c][x] = (from.at(c, &spot) << 6) as i16; }
                continue;
            }
            let bent = |c: usize| (sx + (dx * SPLIT[c] >> fine), sy + (dy * SPLIT[c] >> fine));
            let mut rgb = [0, 1, 2].map(|c| { let (x, y) = bent(c); self.sharp.at(c, &self.sharp.spot(x, y)) << 6 });
            if let Some(soft) = self.soft {
                let ease = self.ease(dx, dy);
                let (x, y) = bent(1);
                let spot = soft.spot(x, y);
                for c in 0..3 { let s = soft.at(c, &spot) << 6; rgb[c] = s + ((rgb[c] - s) * ease >> 15); }
            }
            for c in 0..3 { self.rgb[c][x] = rgb[c] as i16; }
        }
    }

    /// Colours the row as this kind of glass would, and writes it out premultiplied.
    fn paint(&self, y: usize, out: &mut [[u8; 4]]) {
        let n = out.len();
        let [r, g, b] = &self.rgb;
        let (r, g, b, light, alpha, shade) = (&r[..n], &g[..n], &b[..n], &self.light[..n], &self.alpha[..n], &self.shade[..n]);
        let step = self.lens.kind.light_step();
        match self.lens.kind {
            Kind::Clear => for x in 0..n {
                let grey = grey(r[x], g[x], b[x]);
                let (sh, light) = (shade[x] as i16 * 128 + (shade[x] >> 1) as i16, light[x] as i16 * step);
                // ((c - grey) * 1.06 + grey) * 0.955 + 22.5, then the tiles' shadow.
                let tone = |c: i16| lit(shaded((c as i32 * 16586 - grey as i32 * 939 >> 14) as i16 + 1440, sh), light);
                out[x] = covered(tone(r[x]), tone(g[x]), tone(b[x]), alpha[x]);
            },
            Kind::Panel => for x in 0..n {
                let grey = grey(r[x], g[x], b[x]);
                let (base, light) = (curve(grey), light[x] as i16 * step);
                let tone = |c: i16| lit(base + part(c - grey, 27853), light);
                out[x] = covered(tone(r[x]), tone(g[x]), tone(b[x]), alpha[x]);
            },
            Kind::Smoked => {
                let own = ((SMOKE_TOP + (SMOKE_BOTTOM - SMOKE_TOP) * y as f32 / self.lens.h as f32) * 64.0) as i16;
                for x in 0..n {
                    let own = own + light[x] as i16 * step;
                    let tone = |c: i16| own + part(c, SMOKE_CLEAR);
                    out[x] = covered(tone(r[x]), tone(g[x]), tone(b[x]), alpha[x]);
                }
            }
        }
    }
}

/// A level stretch of the picture at height `y`, at full size from screen column `from` on.
fn stretch(p: &Planes, c: usize, y: i32, from: i32, out: &mut [i16], line: &mut Vec<u16>, work: &mut Work) {
    // Two screen pixels to one of the picture, so they sit a quarter of the way from it to either side.
    let first = (from - 1) >> 1;
    let early = (from - 1) & 1;   // starting at the second of a pair
    line.resize(out.len() / 2 + 3, 0);
    p.line(c, y, first, line, work);
    let near = |a: u16, b: u16| ((3 * a as u32 + b as u32 + 512) >> 10 << 6) as i16;
    let (head, out) = out.split_at_mut(early as usize);
    if let [o] = head { *o = near(line[1], line[0]); }
    let line = &line[early as usize..];
    let (pairs, last) = out.as_chunks_mut::<2>();
    for ((o, &a), &b) in pairs.iter_mut().zip(line).zip(&line[1..]) { *o = [near(a, b), near(b, a)]; }
    if let [o] = last { *o = near(line[pairs.len()], line[pairs.len() + 1]); }
}

/// The glass's own grey at the top and bottom of the numerals, and how much of the picture gets through, in 32768ths.
const SMOKE_TOP: f32 = 14.0;
const SMOKE_BOTTOM: f32 = 9.0;
const SMOKE_CLEAR: i16 = 5243;

// The sums below stay in 16 bits, so NEON does eight pixels at once.

/// `of` 32768ths of `v`.
#[inline(always)]
fn part(v: i16, of: i16) -> i16 { (v as i32 * of as i32 >> 15) as i16 }

/// The same, rounded. Black glass is exactly 22.5, so without this no shadow at all would darken it by a level.
#[inline(always)]
fn shaded(v: i16, of: i16) -> i16 { (v as i32 * of as i32 + 16384 >> 15) as i16 }

#[inline(always)]
fn grey(r: i16, g: i16, b: i16) -> i16 { (r as i32 * 6967 + g as i32 * 23435 + b as i32 * 2366 >> 15) as i16 }

/// Adds edge light in 4096ths: v + light * min(43 + 0.267 * v, 263 - v).
#[inline(always)]
fn lit(v: i16, light: i16) -> i16 { v + (light as i32 * (43 * 64 + part(v, 8749)).min(263 * 64 - v) as i32 >> 12) as i16 }

/// How bright panel glass shows a grey behind it: Lens.java's IN and OUT. Each stretch is flatter
/// than the one before, so the lowest of their lines is always the right one.
#[inline(always)]
fn curve(grey: i16) -> i16 {
    const LINES: [(i32, i32); 7] = [line(0, 21, 48, 51), line(48, 51, 72, 65), line(72, 65, 96, 77), line(96, 77, 128, 92),
        line(128, 92, 160, 104), line(160, 104, 200, 116), line(200, 116, 256, 122)];
    let mut v = i32::MAX;
    for (start, slope) in LINES { v = v.min(start + grey as i32 * slope); }
    (v >> 15) as i16
}

/// The line from (x0, y0) to (x1, y1), as where it crosses 0 and its slope.
const fn line(x0: i32, y0: i32, x1: i32, y1: i32) -> (i32, i32) {
    let slope = ((y1 - y0) * 32768 + (x1 - x0) / 2) / (x1 - x0);
    (y0 * 64 * 32768 - x0 * 64 * slope, slope)
}

/// Rounds to whole levels and premultiplies.
#[inline(always)]
fn covered(r: i16, g: i16, b: i16, alpha: u8) -> [u8; 4] {
    let of = |v: i16| {
        let v = (v + 32 >> 6).clamp(0, 255) as u16 * alpha as u16 + 128;
        (v + (v >> 8) >> 8) as u8
    };
    [of(r), of(g), of(b), alpha]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_curve_is_javas() {
        const IN: [f32; 9] = [0.0, 24.0, 48.0, 72.0, 96.0, 128.0, 160.0, 200.0, 256.0];
        const OUT: [f32; 9] = [21.0, 36.0, 51.0, 65.0, 77.0, 92.0, 104.0, 116.0, 122.0];
        for g in 0..=255 * 64i16 {
            let grey = g as f32 / 64.0;
            let i = (0..7).find(|&i| grey <= IN[i + 1]).unwrap_or(7);
            let java = OUT[i] + (OUT[i + 1] - OUT[i]) * (grey - IN[i]) / (IN[i + 1] - IN[i]);
            assert!((curve(g) as f32 / 64.0 - java).abs() < 0.05, "{grey}");
        }
    }

    /// Run without --release, this also checks that no sum overflows.
    #[test]
    fn anything_allowed_can_be_baked() {
        let mut seed = 7u32;
        let mut pick = |from: &[i32]| { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; from[seed as usize % from.len()] };
        for round in 0..400 {
            let (pw, ph) = (pick(&[2, 3, 31, 160]) as usize, pick(&[2, 5, 90]) as usize);
            let mut shot: Vec<u8> = (0..pw * ph * 4).map(|_| pick(&[0, 0, 1, 90, 255, 255]) as u8).collect();
            let picture = Picture::from_half(&mut Pixels { data: &mut shot, stride: pw * 4, w: pw, h: ph }, pick(&[0, 3, 10, 24, 100]) as usize);
            let (w, h) = (pick(&[1, 2, 17, 60, 300]) as usize, pick(&[1, 2, 9, 64, 200]) as usize);
            let (size, pt) = (pick(&[0, 1, 8, 30, 90, 8192]) as f32, pick(&[1, 2, 40, 8192]) as f32 / 1.5);
            let mut lens = match round % 3 {
                0 => Lens::rounded(Kind::Clear, w, h, size, pt),
                1 => Lens::rounded(Kind::Panel, w, h, size, pt),
                _ => {
                    let all = pick(&[0, 1]) == 1;
                    let cover: Vec<u8> = (0..w * h).map(|_| if all { 255 } else { pick(&[0, 0, 100, 200, 255, 255, 255]) as u8 }).collect();
                    Lens::shaped(w, h, &cover, size + 0.01, pt)
                }
            };
            if pick(&[0, 1]) == 1 {
                let tiles = crate::lens::Tiles { left: pick(&[-16384, -5, 0, 9]), top: pick(&[-3, 0, 16384]), w: pick(&[1, 30, 8192]), h: pick(&[1, 40]),
                    pitch: pick(&[1, 35, 8192]), count: pick(&[1, 6, 8192]), radius: size, drop: -3.0, blur: 0.1 };
                lens.shadows = Some(crate::lens::Shadows::new(w, h, &tiles));
            }
            let (left, top) = (pick(&[-16384, -40, -1, 0, 33, 16384]), pick(&[-16384, -7, 0, 50, 16384]));
            let dim = pick(&[0, 1, 2]) as f32 / 2.0;
            for behind in [Behind::Sharp { travel: 0.0 }, Behind::Sharp { travel: 0.3 }, Behind::Sharp { travel: 1.0 }, Behind::Soft, Behind::Smoked] {
                for half in [1, 2] {
                    if w % half + h % half > 0 { continue; }
                    let (w, h) = (w / half, h / half);
                    let mut out = vec![0; w * h * 4];
                    bake(&lens, &picture, left, top, dim, behind, &mut Pixels { data: &mut out, stride: w * 4, w, h });
                    assert!(out.chunks(4).all(|p| p[3] >= p[0].max(p[1]).max(p[2])), "not premultiplied");
                }
            }
        }
    }
}
