//! Half-size pictures, kept as separate red, green and blue planes: 3 bytes a pixel rather than 4,
//! and the colours of a bent pixel come from different places anyway.
//!
//! Positions are in half-size pixels, 16.16 fixed point, with 0 at the middle of the first pixel.

pub const ONE: i32 = 1 << 16;

/// Part of a picture, in half-size pixels; x1 and y1 are just past the end.
#[derive(Clone, Copy)]
pub struct Area { pub x0: usize, pub y0: usize, pub x1: usize, pub y1: usize }

#[derive(Clone)]
pub struct Planes {
    pub w: usize,
    pub h: usize,
    x0: i32,        // where this piece starts in the whole picture
    y0: i32,
    shift: u32,     // 1 << shift half-size pixels to each one here
    px: Vec<u8>,
}

pub struct Spot { at: usize, u: u32, v: u32 }

/// Working space for `Planes::line`.
#[derive(Default)]
pub struct Work { narrow: Vec<u16>, wide: Vec<u16> }

impl Planes {
    pub fn new(w: usize, h: usize) -> Planes { Planes { w, h, x0: 0, y0: 0, shift: 0, px: vec![0; w * h * 3] } }

    pub fn whole(&self) -> Area { Area { x0: 0, y0: 0, x1: self.w, y1: self.h } }

    pub fn bytes(&self) -> usize { self.px.capacity() }

    pub fn row(&self, c: usize, y: usize) -> &[u8] { &self.px[(c * self.h + y) * self.w..][..self.w] }

    pub fn row_mut(&mut self, c: usize, y: usize) -> &mut [u8] { &mut self.px[(c * self.h + y) * self.w..][..self.w] }

    /// One row of all three colours.
    pub fn rows_mut(&mut self, y: usize) -> [&mut [u8]; 3] {
        let (w, n) = (self.w, self.w * self.h);
        let (r, rest) = self.px.split_at_mut(n);
        let (g, b) = rest.split_at_mut(n);
        [&mut r[y * w..][..w], &mut g[y * w..][..w], &mut b[y * w..][..w]]
    }

    /// An empty piece covering `area` of a whole picture.
    pub fn piece(area: Area) -> Planes {
        Planes { x0: area.x0 as i32, y0: area.y0 as i32, ..Planes::new(area.x1 - area.x0, area.y1 - area.y0) }
    }

    /// From a position in the whole picture to one in these planes.
    #[inline(always)]
    fn own(&self, at: i32, start: i32) -> i32 { ((at + ONE / 2) >> self.shift) - ONE / 2 - start * ONE }

    /// The four pixels around a place, to blend with `at`.
    #[inline(always)]
    pub fn spot(&self, x: i32, y: i32) -> Spot {
        let (x, y) = (self.own(x, self.x0) + 128, self.own(y, self.y0) + 128);
        let x = x.clamp(0, (self.w as i32 - 1) * ONE - 1) as usize;
        let y = y.clamp(0, (self.h as i32 - 1) * ONE - 1) as usize;
        Spot { at: (y >> 16) * self.w + (x >> 16), u: (x >> 8 & 255) as u32, v: (y >> 8 & 255) as u32 }
    }

    /// One colour there, 0..255.
    #[inline(always)]
    pub fn at(&self, c: usize, s: &Spot) -> i32 {
        let plane = &self.px[c * self.w * self.h + s.at..][..self.w + 2];
        let across = |i: usize| plane[i] as u32 * (256 - s.u) + plane[i + 1] as u32 * s.u;
        ((across(0) * (256 - s.v) + across(self.w) * s.v + 32768) >> 16) as i32
    }

    #[cfg(test)]
    fn sample(&self, c: usize, x: i32, y: i32) -> i32 { self.at(c, &self.spot(x, y)) }

    /// A level line of the picture at height `y`, one value per half-size pixel from column `from`,
    /// 256 to a level. Past the sides it repeats the last pixel.
    pub fn line(&self, c: usize, y: i32, from: i32, out: &mut [u16], work: &mut Work) {
        let y = self.own(y, self.y0);
        if self.shift == 0 { return self.blend(c, y, from - self.x0, out); }
        let s = 1 << self.shift;
        let first = (from - s / 2) >> self.shift;
        let skip = (from - s / 2 - first * s) as usize;
        let n = (skip + out.len()).div_ceil(s as usize);
        work.narrow.resize(n + 1, 0);
        work.wide.resize(n * s as usize, 0);
        self.blend(c, y, first - self.x0, &mut work.narrow);
        if s == 2 { widen::<2>(&work.narrow, &mut work.wide) } else { widen::<4>(&work.narrow, &mut work.wide) }
        out.copy_from_slice(&work.wide[skip..][..out.len()]);
    }

    fn blend(&self, c: usize, y: i32, from: i32, out: &mut [u16]) {
        let y = (y + 128).clamp(0, (self.h as i32 - 1) * ONE - 1);
        let (a, b) = (self.row(c, (y >> 16) as usize), self.row(c, (y >> 16) as usize + 1));
        let v = (y >> 8 & 255) as u16;
        let (w, n) = (self.w as i32, out.len() as i32);
        let (lo, hi) = ((-from).clamp(0, n), (w - from).clamp(0, n));   // the part that is on the picture
        if lo >= hi {
            let x = from.clamp(0, w - 1) as usize;
            return out.fill(a[x] as u16 * (256 - v) + b[x] as u16 * v);
        }
        let (lo, hi, x) = (lo as usize, hi as usize, (from + lo) as usize);
        for ((o, &a), &b) in out[lo..hi].iter_mut().zip(&a[x..]).zip(&b[x..]) { *o = a as u16 * (256 - v) + b as u16 * v; }
        let (first, last) = (out[lo], out[hi - 1]);
        out[..lo].fill(first);
        out[hi..].fill(last);
    }

    /// `area` of this picture after three box blurs, which is close to a Gaussian.
    pub fn blurred(&self, area: Area, r: usize) -> Planes {
        let reach = 3 * r;   // what is further away than this can't show
        let near = Area { x0: area.x0.saturating_sub(reach), y0: area.y0.saturating_sub(reach),
                          x1: (area.x1 + reach).min(self.w), y1: (area.y1 + reach).min(self.h) };
        let mut out = Planes::piece(near);
        for c in 0..3 { for y in 0..out.h { out.row_mut(c, y).copy_from_slice(&self.row(c, near.y0 + y)[near.x0..near.x1]); } }
        out.blur(&Box3 { r, edge: 0, one: 1, inset: 0 });
        out
    }

    /// The whole picture blurred by at least 10 pixels, shrunk 2 or 4 times first. So blurred, it has
    /// no detail left to lose: drawn back at full size it is within a level or two.
    pub fn shrunk_blur(&self, r: usize) -> Planes {
        let shift = if r >= 20 { 2 } else { 1 };
        let s = 1usize << shift;
        let mut out = Planes { shift, ..Planes::new(self.w.div_ceil(s).max(2), self.h.div_ceil(s).max(2)) };
        let (mut sums, mut pairs) = (vec![], vec![]);
        for c in 0..3 { for y in 0..out.h {
            sums.clear();
            sums.resize(out.w * s, 0u16);
            for k in 0..s {
                let row = self.row(c, (y * s + k).min(self.h - 1));
                for (t, &v) in sums.iter_mut().zip(row) { *t += v as u16; }
                for t in &mut sums[self.w..] { *t += row[self.w - 1] as u16; }
            }
            for _ in 0..shift {
                pairs.clear();
                pairs.extend(sums.as_chunks::<2>().0.iter().map(|p| p[0] + p[1]));
                std::mem::swap(&mut sums, &mut pairs);
            }
            for (x, (o, &t)) in out.row_mut(c, y).iter_mut().zip(&sums).enumerate() {
                let half = (1 << (2 * shift - 1)) - (x + y & 1) as u32;   // ties go up and down in turn, or it would come out brighter
                *o = ((t as u32 + half) >> (2 * shift)) as u8;
            }
        } }
        out.blur(&Box3::spreading(r, s));
        out.edged()
    }

    /// Carries the picture on by one pixel all round. Shrunk pixels have their middles a little inside
    /// the picture's edge, and what lies outside them needs something to blend towards.
    fn edged(&self) -> Planes {
        let (w, h) = (self.w, self.h);
        let on = |edge, inside| onwards(edge, inside, 8);
        let mut out = Planes { shift: self.shift, x0: self.x0 - 1, y0: self.y0 - 1, ..Planes::new(w + 2, h + 2) };
        for c in 0..3 {
            for y in 0..h {
                let (from, to) = (self.row(c, y), out.row_mut(c, y + 1));
                to[1..=w].copy_from_slice(from);
                (to[0], to[w + 1]) = (on(from[0], from[1]), on(from[w - 1], from[w - 2]));
            }
            for x in 0..w + 2 {
                let at = |y: usize| out.row(c, y)[x];
                let (top, bottom) = (on(at(1), at(2)), on(at(h), at(h - 1)));
                (out.row_mut(c, 0)[x], out.row_mut(c, h + 1)[x]) = (top, bottom);
            }
        }
        out
    }

    fn blur(&mut self, by: &Box3) {
        let (w, h) = (self.w, self.h);
        let mut spare = vec![0u8; w * h];
        for plane in self.px.chunks_exact_mut(w * h) {
            for (w, h) in [(w, h), (h, w)] {   // down is the quick way, so across is done lying on its side
                by.down(plane, &mut spare, w, h, 0);
                by.down(&spare, plane, w, h, by.inset);
                by.down(plane, &mut spare, w, h, by.inset);
                turn(&spare, plane, w, h);
            }
        }
    }
}

/// Carries a slope on past the edge, by eighths of a pixel.
#[inline(always)]
fn onwards(edge: u8, inside: u8, eighths: i32) -> u8 {
    (edge as i32 + ((edge as i32 - inside as i32) * eighths + 4 >> 3)).clamp(0, 255) as u8
}

fn widen<const S: usize>(narrow: &[u16], wide: &mut [u16]) {
    for (o, ab) in wide.as_chunks_mut::<S>().0.iter_mut().zip(narrow.windows(2)) {
        let (a, b) = (ab[0] as u32, ab[1] as u32);
        for j in 0..S { o[j] = ((a * (2 * S - 2 * j - 1) as u32 + b * (2 * j + 1) as u32) / (2 * S) as u32) as u16; }
    }
}

/// One of three equal box blurs: `r` whole pixels each way, then one more that counts for `edge` / `one`.
/// Past a side it sees the picture's outermost pixel over and over; in a shrunk picture that one's middle
/// is `inset` eighths of a pixel out from the middle of the last.
struct Box3 { r: usize, edge: u32, one: u32, inset: i32 }

impl Box3 {
    /// The box for a picture shrunk `s` times that spreads light as far as a whole one of radius `r` does at full size.
    fn spreading(r: usize, s: usize) -> Box3 {
        let (r, s2) = (r as f32, (s * s) as f32);
        // Averaging s pixels into one, and drawing them back smoothly, spread light a little too.
        let spread = r * (r + 1.0) / 3.0 / s2 - (s2 - 1.0) / s2 / 36.0 - 1.0 / 18.0;
        let mut k = 0.0;
        while (k + 1.0) * (k + 2.0) / 3.0 <= spread { k += 1.0; }
        let edge = (2.0 * k + 1.0) * (spread - k * (k + 1.0) / 3.0) / (2.0 * ((k + 1.0) * (k + 1.0) - spread));
        Box3 { r: k as usize, edge: (edge * 64.0 + 0.5) as u32, one: 64, inset: if s == 2 { 2 } else { 3 } }
    }

    /// Blurs downwards, a whole row at a time, with running sums so the radius costs nothing.
    fn down(&self, src: &[u8], dst: &mut [u8], w: usize, h: usize, inset: i32) {
        let inside = |y: usize| &src[y * w..][..w];
        let past = |edge: usize, next: usize| -> Vec<u8> { inside(edge).iter().zip(inside(next)).map(|(&a, &b)| onwards(a, b, inset)).collect() };
        let (before, after) = (past(0, 1), past(h - 1, h - 2));
        let row = |y: isize| if y < 0 { &before[..w] } else if y >= h as isize { &after[..w] } else { inside(y as usize) };
        let r = self.r as isize;
        let total = self.one * (2 * self.r as u32 + 1) + 2 * self.edge;
        let (per, half) = ((1u32 << 24).div_ceil(total), total / 2);
        let mut sums = vec![0u16; w];
        for y in -r..=r { for (s, &v) in sums.iter_mut().zip(row(y)) { *s += v as u16; } }
        for (y, out) in dst.chunks_exact_mut(w).take(h).enumerate() {
            let y = y as isize;
            let (above, first, next) = (row(y - r - 1), row(y - r), row(y + r + 1));
            if self.edge > 0 { self.ends(out, &sums, above, next, half, per); } else { whole(out, &sums, half, per); }
            slide(&mut sums, first, next);
        }
    }

    fn ends(&self, out: &mut [u8], sums: &[u16], above: &[u8], next: &[u8], half: u32, per: u32) {
        for (((o, &s), &a), &n) in out.iter_mut().zip(sums).zip(above).zip(next) {
            *o = ((s as u32 * self.one + (a as u32 + n as u32) * self.edge + half) * per >> 24) as u8;
        }
    }
}

fn whole(out: &mut [u8], sums: &[u16], half: u32, per: u32) {
    for (o, &s) in out.iter_mut().zip(sums) { *o = ((s as u32 + half) * per >> 24) as u8; }
}

fn slide(sums: &mut [u16], first: &[u8], next: &[u8]) {
    for ((s, &f), &n) in sums.iter_mut().zip(first).zip(next) { *s = s.wrapping_add(n as u16).wrapping_sub(f as u16); }
}

/// Lays a picture on its side, 16 rows at a time. Shuffling the first 8 with the last 8 like two halves
/// of a pack of cards, four times over, puts each column's 16 pixels next to each other, and NEON can
/// do a long shuffle quickly.
fn turn(src: &[u8], dst: &mut [u8], w: usize, h: usize) {
    const N: usize = 16;
    let (mut from, mut to) = (vec![0u8; N * w], vec![0u8; N * w]);
    for y0 in (0..h / N * N).step_by(N) {
        shuffle(&src[y0 * w..][..N * w], &mut to);
        for _ in 1..4 { std::mem::swap(&mut from, &mut to); shuffle(&from, &mut to); }
        for (column, out) in to.as_chunks::<N>().0.iter().zip(dst.chunks_exact_mut(h)) { out[y0..y0 + N].copy_from_slice(column); }
    }
    for y in h / N * N..h { for x in 0..w { dst[x * h + y] = src[y * w + x]; } }
}

fn shuffle(from: &[u8], to: &mut [u8]) {
    let (a, b) = from.split_at(from.len() / 2);
    for ((o, &a), &b) in to.as_chunks_mut::<2>().0.iter_mut().zip(a).zip(b) { *o = [a, b]; }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn stripes(w: usize, h: usize) -> Planes {
        let mut p = Planes::new(w, h);
        for c in 0..3 { for y in 0..h { for x in 0..w {
            p.row_mut(c, y)[x] = if (x / 37 + y / 23 + c) % 2 == 0 { 250 } else { (x * 7 % 60) as u8 };
        } } }
        p
    }

    #[test]
    fn turning_twice_changes_nothing() {
        let (w, h) = (75, 53);
        let src: Vec<u8> = (0..w * h).map(|i| (i * 31 % 251) as u8).collect();
        let (mut on, mut back) = (vec![0; w * h], vec![0; w * h]);
        turn(&src, &mut on, w, h);
        for y in 0..h { for x in 0..w { assert_eq!(on[x * h + y], src[y * w + x]); } }
        turn(&on, &mut back, h, w);
        assert_eq!(src, back);
    }

    #[test]
    fn a_piece_blurs_like_the_whole() {
        let p = stripes(200, 120);
        let (all, some) = (p.blurred(p.whole(), 5), p.blurred(Area { x0: 60, y0: 40, x1: 110, y1: 90 }, 5));
        for y in 40..90 { for x in 60..110 { for c in 0..3 {
            let at = |p: &Planes| p.sample(c, x * ONE, y * ONE);
            assert_eq!(at(&all), at(&some));
        } } }
    }

    #[test]
    fn a_shrunk_blur_looks_the_same() {
        let p = stripes(480, 272);
        for r in [10, 15, 20, 24, 40] {
            let (whole, small) = (p.blurred(p.whole(), r), p.shrunk_blur(r));
            let (mut inside, mut edge) = (0, 0);
            for y in 0..272 { for x in 0..480 { for c in 0..3 {
                let d = (whole.sample(c, x * ONE, y * ONE) - small.sample(c, x * ONE, y * ONE)).abs();
                if (r as i32..480 - r as i32).contains(&x) && (r as i32..272 - r as i32).contains(&y) { inside = inside.max(d); } else { edge = edge.max(d); }
            } } }
            println!("radius {r}: {inside}, {edge} along the edges");
            assert!(inside <= 2 && edge <= 5);
        }
    }

    #[test]
    fn lines_match_samples_even_off_the_picture() {
        let p = stripes(80, 50);
        let mut work = Work::default();
        for p in [p.clone(), p.shrunk_blur(10), p.shrunk_blur(20)] {
            for (y, from) in [(-3 * ONE, -20), (20 * ONE + 9000, 5), (60 * ONE, 70), (ONE, 200), (ONE, -300)] {
                let mut out = [0u16; 40];
                p.line(1, y, from, &mut out, &mut work);
                for (i, v) in out.iter().enumerate() {
                    let (a, b) = (p.sample(1, (from + i as i32) * ONE, y), (*v as i32 + 128) / 256);
                    assert!((a - b).abs() <= 1, "{a} {b} at {i} from {from}, {y}, shift {}", p.shift);
                }
            }
        }
    }
}
