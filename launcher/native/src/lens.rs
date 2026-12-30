//! How each kind of glass bends and lights what is behind it. This is Lens.java's constructors; the
//! reasons for the numbers are told there, and parity/java keeps a copy. The bevel and the rounder
//! corner it bends towards work as in the open source shaders of Kyant0/AndroidLiquidGlass (Apache
//! License 2.0, Copyright 2025 Kyant; see launcher/licenses).
//!
//! What differs is how little of it is kept:
//!
//! * Pixels that show what is straight behind them, or nothing at all, aren't stored.
//! * Away from its corners, a rounded panel is the same all along each side. So only the corners are
//!   stored, with one row and one column to stand for everything between them.
//! * Bends are 16-bit and edge light 8-bit, both finer than a screen can show.

use crate::planes::Area;

/// Strength of the edge light by distance from the edge, in pixels at 2x.
const EDGE: [f32; 17] = [2.0, 1.14, 0.407, 0.29, 0.233, 0.175, 0.136, 0.116, 0.085, 0.075, 0.058, 0.04, 0.03, 0.02, 0.012, 0.005, 0.0];
/// The light added at each pixel in from an upright edge of the clock's numerals.
const RIM: [f32; 13] = [163.0, 57.0, 32.0, 24.0, 18.0, 13.0, 11.0, 8.0, 6.0, 5.0, 3.0, 2.0, 0.0];

/// The largest panel or picture side accepted, which keeps all the fixed-point sums in range.
pub const MOST: usize = 8192;

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Kind { Clear, Panel, Smoked }

impl Kind {
    /// What one step of the 8-bit edge light is worth, so that 255 is just over the strongest there is:
    /// 1, 1.2 and 163. In 4096ths, but for smoked glass, whose light is in levels, in 64ths.
    pub fn light_step(self) -> i16 { match self { Kind::Clear => 17, Kind::Panel => 20, Kind::Smoked => 41 } }

    fn brightest(self) -> f32 { 255.0 * self.light_step() as f32 / if self == Kind::Smoked { 64.0 } else { 4096.0 } }
}

/// What the glass does at one pixel.
#[derive(Clone, Copy, PartialEq)]
pub struct Bend { pub dx: i16, pub dy: i16, pub light: u8, pub alpha: u8 }

/// Solid glass that bends nothing.
pub const FLAT: Bend = Bend { dx: 0, dy: 0, light: 0, alpha: 255 };
const NOTHING: Bend = Bend { dx: 0, dy: 0, light: 0, alpha: 0 };

/// Neighbouring pixels of one row that are stored, from table entry `at` on.
#[derive(Clone, Copy)]
pub struct Run { pub x: u16, pub len: u16, pub at: u32 }

pub struct Lens {
    pub w: usize,
    pub h: usize,
    pub kind: Kind,
    pub reach: f32,         // the furthest light is bent, in pixels
    pub fine: u32,          // bends are in 1 / (1 << fine) pixels
    pub rest: Bend,         // what pixels outside every run are like
    corner: usize,          // rows and columns from here to as far from the other side are all alike
    starts: Vec<u32>,       // the first run of each stored row
    runs: Vec<Run>,
    middle: Vec<Bend>,      // the column that stands for all between the corners, by stored row
    pub bends: Vec<[i16; 2]>,
    pub lights: Vec<[u8; 2]>,   // edge light, coverage
    pub shadows: Option<Shadows>,
}

impl Lens {
    fn empty(w: usize, h: usize, kind: Kind, reach: f32, corner: usize, rest: Bend) -> Lens {
        let mut fine = 8;
        while reach * (1 << fine) as f32 > 32767.0 { fine -= 1; }
        Lens { w, h, kind, reach, fine, rest, corner, starts: vec![0], runs: vec![], middle: vec![], bends: vec![], lights: vec![], shadows: None }
    }

    fn pack(&self, dx: f32, dy: f32, light: f32, alpha: u8) -> Bend {
        // Under a tenth of a pixel, a bend can't be seen, and going without shows a softened picture's middle.
        let k = if dx * dx + dy * dy < 0.01 { 0.0 } else { (1 << self.fine) as f32 };
        let light = (light / self.kind.brightest() * 255.0).round() as u8;
        Bend { dx: (dx * k).round() as i16, dy: (dy * k).round() as i16, light, alpha }
    }

    fn push(&mut self, x: usize, b: Bend) {
        if b == self.rest || b.alpha == 0 && self.rest.alpha == 0 { return; }
        let row = *self.starts.last().unwrap() as usize;
        match self.runs[row..].last_mut() {
            Some(r) if (r.x + r.len) as usize == x => r.len += 1,
            _ => self.runs.push(Run { x: x as u16, len: 1, at: self.bends.len() as u32 }),
        }
        self.bends.push([b.dx, b.dy]);
        self.lights.push([b.light, b.alpha]);
    }

    fn end_row(&mut self) { self.starts.push(self.runs.len() as u32); }

    fn packed(mut self) -> Lens {
        self.runs.shrink_to_fit(); self.bends.shrink_to_fit(); self.lights.shrink_to_fit();
        self
    }

    /// A rounded panel: `Kind::Clear` floats over the wallpaper, `Kind::Panel` has text on it.
    pub fn rounded(kind: Kind, w: usize, h: usize, radius: f32, pt: f32) -> Lens {
        let (fw, fh) = (w as f32, h as f32);
        let small = fw.min(fh);
        let (bevel, bend) = ((20.0 * pt).min(0.36 * small), (60.0 * pt).min(0.65 * small));
        let shape = Shape::new(fw, fh, radius);
        let turn = (1.5 * radius).min(small / 2.0);
        let corner = shape.reach.max(bevel).max(turn).ceil() as usize + 1;
        let mut lens = Lens::empty(w, h, kind, bend, corner, FLAT);
        // Finding the edge is the slow part, and all four corners are alike.
        let (qw, qh) = (w.div_ceil(2).min(corner + 1), h.div_ceil(2).min(corner + 1));
        let quarter: Vec<_> = (0..qw * qh).map(|i| shape.at((i % qw) as f32 + 0.5, (i / qw) as f32 + 0.5)).collect();

        let at = |lens: &Lens, x: usize, y: usize| {
            let (depth, ox, oy) = quarter[y.min(h - 1 - y) * qw + x.min(w - 1 - x)];
            let (x, y) = (x as f32, y as f32);
            let alpha = (255.0 * (depth + 0.5).clamp(0.0, 1.0)) as u8;
            if depth >= bevel || depth < -1.0 { return Bend { alpha, ..FLAT }; }
            let t = 1.0 - depth.max(0.0) / bevel;
            let shift = bend * (1.0 - (1.0 - t * t).max(0.0).sqrt());
            // Which way it bends follows a rounder corner than the outline has.
            let (cx, cy) = (x + 0.5 - fw / 2.0, y + 0.5 - fh / 2.0);
            let (mut gx, mut gy) = ((cx.abs() - (fw / 2.0 - turn)).max(0.0), (cy.abs() - (fh / 2.0 - turn)).max(0.0));
            let len = (gx * gx + gy * gy).sqrt();
            if len > 0.0 { gx *= sign(cx) / len; gy *= sign(cy) / len; } else { gx = if cx < 0.0 { -ox } else { ox }; gy = if cy < 0.0 { -oy } else { oy }; }
            let edge = along(&EDGE, depth.max(0.0) * 2.0 / pt - 0.5);
            let light = edge * if kind == Kind::Panel { 0.6 * upright(gy) } else { facing(gx, gy) };
            lens.pack(-gx * shift, -gy * shift, light, alpha)
        };
        let cut = |n: usize| if n > 2 * corner + 1 { (corner, n - corner) } else { (n, n) };
        let ((left, right), (top, bottom)) = (cut(w), cut(h));
        for y in (0..top).chain((top < h).then_some(corner)).chain(bottom..h) {
            for x in (0..left).chain(right..w) { let b = at(&lens, x, y); lens.push(x, b); }
            if left < w { let b = at(&lens, corner, y); lens.middle.push(b); }
            lens.end_row();
        }
        lens.packed()
    }

    /// Glass in any shape, such as numerals, from a picture of it: 255 inside, 0 outside.
    /// `stroke` is about how thick its lines are; they bend light right to their middle, like a rod.
    pub fn shaped(w: usize, h: usize, coverage: &[u8], stroke: f32, pt: f32) -> Lens {
        let (bevel, bend) = (0.5 * stroke, 0.8 * stroke);
        let mut lens = Lens::empty(w, h, Kind::Smoked, bend, w.max(h), NOTHING);
        let depth = depths(coverage, w, h);
        let smooth = Smooth::across(&depth, w, h);
        // The smoothed rows above, at and below this one.
        let mut near = [vec![0i32; w], vec![0i32; w], vec![0i32; w]];
        smooth.row(0, &mut near[0]);
        smooth.row(0, &mut near[1]);
        let mut side = vec![0f32; w];
        for y in 0..h {
            if y + 1 < h { smooth.row(y + 1, &mut near[2]); } else { let [_, me, below] = &mut near; below.copy_from_slice(me); }
            let cover = &coverage[y * w..][..w];
            sides(cover, &mut side);
            for x in 0..w {
                if cover[x] == 0 { continue; }
                let mut gx = (near[1][x.saturating_sub(1)] - near[1][(x + 1).min(w - 1)]) as f32 / DEEP;
                let mut gy = (near[0][x] - near[2][x]) as f32 / DEEP;
                let len = (gx * gx + gy * gy).sqrt();
                let b = if len < 1e-3 { Bend { alpha: cover[x], ..FLAT } } else {
                    gx /= len; gy /= len;
                    let t = (1.0 - depth[y * w + x] as f32 / DEEP / bevel).max(0.0);
                    let shift = bend * (1.0 - (1.0 - t * t).sqrt()) * (len * len / 2.5).min(1.0);   // len, 2 on a plain slope, fades where two sides meet
                    let light = along(&RIM, side[x] * gx.abs() * 2.0 / pt - 0.5) * gx * gx;          // on upright edges only
                    lens.pack(-gx * shift, -gy * shift, light, cover[x])
                };
                lens.push(x, b);
            }
            lens.end_row();
            near.rotate_left(1);
        }
        lens.packed()
    }

    /// The stored pixels of row `y`, and the columns between the corners with what they are all like.
    pub fn row(&self, y: usize) -> (&[Run], std::ops::Range<usize>, Bend) {
        let stored = self.starts.len() - 1;
        let y = if stored == self.h || y < self.corner { y } else if y >= self.h - self.corner { y - (self.h - stored) } else { self.corner };
        let runs = &self.runs[self.starts[y] as usize..self.starts[y + 1] as usize];
        match self.middle.get(y) {
            Some(b) => (runs, self.corner..self.w - self.corner, *b),
            None => (runs, 0..0, self.rest),
        }
    }

    /// The part of a half-size picture that shows through it, at `left`, `top` on a full-size screen.
    pub fn area(&self, left: i32, top: i32, w: usize, h: usize) -> Area {
        // Rounded panels bend inwards by less than their size; a shape can throw light past its edge.
        let past = if self.kind == Kind::Smoked { (self.reach * 1.13) as i32 + 2 } else { 2 };
        let cut = |from: i32, size: usize, most: usize| {
            let start = ((from - past) >> 1).clamp(0, most as i32 - 2);
            (start as usize, (((from + size as i32 + past) >> 1) + 1).clamp(start + 2, most as i32) as usize)
        };
        let ((x0, x1), (y0, y1)) = (cut(left, self.w, w), cut(top, self.h, h));
        Area { x0, y0, x1, y1 }
    }

    /// Memory held, in bytes.
    pub fn bytes(&self) -> usize {
        use std::mem::size_of_val as size;
        size(self) + size(&*self.starts) + size(&*self.runs) + size(&*self.middle) + size(&*self.bends) + size(&*self.lights)
            + self.shadows.as_ref().map_or(0, |s| size(&*s.shade) + size(&*s.column))
    }
}

/// Soft shadows for a row of tiles resting on the panel, so the tiles needn't draw their own.
/// All tiles are alike and so are both halves of one, so half a tile's shadow is kept.
pub struct Shadows { shade: Vec<u8>, wide: usize, column: Vec<u16> }

pub struct Tiles { pub left: i32, pub top: i32, pub w: i32, pub h: i32, pub pitch: i32, pub count: i32, pub radius: f32, pub drop: f32, pub blur: f32 }

impl Shadows {
    pub fn new(w: usize, h: usize, t: &Tiles) -> Shadows {
        let from_middle = |x: i32| {
            let col = ((x - t.left + (t.pitch - t.w) / 2) / t.pitch).clamp(0, t.count - 1);
            (x as f32 + 0.5 - ((t.left + col * t.pitch) as f32 + t.w as f32 / 2.0)).abs()
        };
        let column: Vec<u16> = (0..w as i32).map(|x| from_middle(x) as u16).collect();
        let wide = column.iter().max().map_or(0, |m| *m as usize + 1);
        let odd = if t.w % 2 == 0 { 0.5 } else { 0.0 };   // an even tile's middle falls between two pixels
        let mut shade = Vec::with_capacity(wide * h);
        for y in 0..h { for d in 0..wide {
            let qx = d as f32 + odd - (t.w as f32 / 2.0 - t.radius);
            let qy = (y as f32 + 0.5 - (t.top as f32 + t.h as f32 / 2.0 + t.drop)).abs() - (t.h as f32 / 2.0 - t.radius);
            let (ox, oy) = (qx.max(0.0), qy.max(0.0));
            let out = ((ox * ox + oy * oy).sqrt() - t.radius).max(0.0);
            shade.push((255.0 * (1.0 - 0.28 * (-out * out / (2.0 * t.blur * t.blur)).exp())) as u8);
        } }
        Shadows { shade, wide, column }
    }

    pub fn row(&self, y: usize, out: &mut [u8]) {
        let shade = &self.shade[y * self.wide..][..self.wide];
        for (o, &x) in out.iter_mut().zip(&self.column) { *o = shade[x as usize]; }
    }
}

fn sign(v: f32) -> f32 { if v > 0.0 { 1.0 } else if v < 0.0 { -1.0 } else { 0.0 } }

fn along(steps: &[f32], p: f32) -> f32 {
    if p <= 0.0 { return steps[0]; }
    let i = p as usize;
    if i >= steps.len() - 1 { 0.0 } else { steps[i] + (steps[i + 1] - steps[i]) * (p - i as f32) }
}

/// Light from above and a little to the left, with a weak echo from the opposite side.
fn facing(nx: f32, ny: f32) -> f32 {
    let d = -0.35 * nx - 0.937 * ny;
    let strength = d.abs() * d.abs().sqrt();
    0.5 * if d > 0.0 { strength } else { 0.26 * strength }
}

/// On panels the light comes straight from above and below, and dies away towards the sides.
fn upright(ny: f32) -> f32 {
    let t = 1.0 - ny.abs().min(1.0).acos() / 1.5708;
    t * t
}

/// How far each pixel of a row is from the shape's edge straight left or right, to a fraction of a pixel.
fn sides(cover: &[u8], d: &mut [f32]) {
    let mut sum = 0.0;
    for (d, &c) in d.iter_mut().zip(cover) { sum = if c == 0 { 0.0 } else { sum + c as f32 / 255.0 }; *d = sum; }
    sum = 0.0;
    for (d, &c) in d.iter_mut().zip(cover).rev() { sum = if c == 0 { 0.0 } else { sum + c as f32 / 255.0 }; *d = (d.min(sum) - 0.5).max(0.0); }
}

/// Depths are whole numbers of 1/1024 pixel, up to 127 pixels: deeper than any stroke's bevel.
const DEEP: f32 = 1024.0;
const DEEPEST: i32 = 127 * 1024;

/// How far each pixel is inside the shape (Felzenszwalb and Huttenlocher's distance transform).
fn depths(cover: &[u8], w: usize, h: usize) -> Vec<i32> {
    const FAR: i32 = 30000;
    // Up and down first, where it's only counting, a row at a time.
    let mut d: Vec<i32> = cover.iter().map(|&c| if c >= 128 { FAR } else { 0 }).collect();
    for y in 1..h { let (a, b) = d.split_at_mut(y * w); for (b, a) in b.iter_mut().zip(&a[(y - 1) * w..]) { *b = (*b).min(a + 1); } }
    for y in (1..h).rev() { let (a, b) = d.split_at_mut(y * w); for (a, b) in a[(y - 1) * w..].iter_mut().zip(b.iter()) { *a = (*a).min(b + 1); } }
    let (mut line, mut cut, mut at) = (vec![0f32; w], vec![0f32; w + 1], vec![0usize; w]);
    for row in d.chunks_exact_mut(w) {
        for (l, &v) in line.iter_mut().zip(row.iter()) { *l = if v >= FAR { 1e9 } else { (v * v) as f32 }; }
        nearest(&line, &mut cut, &mut at, |q, dd| row[q] = (((dd.sqrt() - 0.5).max(0.0) * DEEP) as i32).min(DEEPEST));
    }
    d
}

fn nearest(line: &[f32], cut: &mut [f32], at: &mut [usize], mut found: impl FnMut(usize, f32)) {
    let n = line.len();
    let mut k = 0;
    at[0] = 0; cut[0] = f32::NEG_INFINITY; cut[1] = f32::INFINITY;
    for q in 1..n {
        let s = loop {
            let p = at[k];
            let s = (line[q] - line[p] + (q * q) as f32 - (p * p) as f32) / (2 * (q - p)) as f32;
            if s > cut[k] || k == 0 { break s; }
            k -= 1;
        };
        if s > cut[k] { k += 1; cut[k] = s; }
        at[k] = q; cut[k + 1] = f32::INFINITY;
    }
    k = 0;
    for q in 0..n {
        while cut[k + 1] < q as f32 { k += 1; }
        let away = q.abs_diff(at[k]) as f32;
        found(q, away * away + line[at[k]]);
    }
}

/// Depths averaged with their neighbours 24 times over, because whole-pixel distances would make the
/// light jitter. Averaging (1 2 1) / 4 that often equals one pass with binomial weights. Java left the
/// outermost pixels as they were, which is the same as continuing the picture upside down past them.
struct Smooth { d: Vec<i32>, w: usize, h: usize, weights: [i32; TAPS + 1] }

const TAPS: usize = 13;   // weights further out round to nothing

impl Smooth {
    fn across(depth: &[i32], w: usize, h: usize) -> Smooth {
        let mut weights = [0; TAPS + 1];
        let mut share = 0.114567;   // 48 over 24, / 2^48
        for (k, t) in weights.iter_mut().enumerate() {
            *t = (share * 16384.0f32).round() as i32;
            share *= (24 - k) as f32 / (25 + k) as f32;
        }
        weights[0] = 16384 - 2 * weights[1..].iter().sum::<i32>();
        let mut d = vec![0; w * h];
        let mut wide = vec![0; w + 2 * TAPS];
        for (row, out) in depth.chunks_exact(w).zip(d.chunks_exact_mut(w)) {
            wide[TAPS..][..w].copy_from_slice(row);
            for k in 1..=TAPS {
                wide[TAPS - k] = past(row[0], row[k.min(w - 1)]);
                wide[TAPS + w - 1 + k] = past(row[w - 1], row[(w - 1).saturating_sub(k)]);
            }
            for (o, v) in out.iter_mut().zip(row) { *o = v * weights[0]; }
            for k in 1..=TAPS { add(out, &wide[TAPS - k..][..w], &wide[TAPS + k..][..w], weights[k]); }
            for o in out.iter_mut() { *o >>= 14; }
        }
        Smooth { d, w, h, weights }
    }

    fn row(&self, y: usize, out: &mut [i32]) {
        let row = |y: usize| &self.d[y * self.w..][..self.w];
        for (o, v) in out.iter_mut().zip(row(y)) { *o = v * self.weights[0]; }
        let (mut above, mut below) = (vec![], vec![]);
        for k in 1..=TAPS {
            let up = if k <= y { row(y - k) } else {
                above.clear();
                above.extend(row(0).iter().zip(row((k - y).min(self.h - 1))).map(|(&a, &b)| past(a, b)));
                &above
            };
            let down = if y + k < self.h { row(y + k) } else {
                below.clear();
                below.extend(row(self.h - 1).iter().zip(row((2 * self.h - 2).saturating_sub(y + k))).map(|(&a, &b)| past(a, b)));
                &below
            };
            add(out, up, down, self.weights[k]);
        }
        for o in out.iter_mut() { *o >>= 14; }
    }
}

fn past(edge: i32, inside: i32) -> i32 { (2 * edge - inside).clamp(-DEEPEST, DEEPEST) }

fn add(out: &mut [i32], a: &[i32], b: &[i32], weight: i32) {
    for ((o, a), b) in out.iter_mut().zip(a).zip(b) { *o += (a + b) * weight; }
}

/// Distance to the edge of a rectangle with continuous corners, as drawn by Apple's systems.
struct Shape { radius: f32, reach: f32, corner: Vec<[f32; 2]> }   // the corner as short lines, or none when it's a plain circle

/// One corner as Bézier curves, in radii from the corner: along one edge, then the other.
const CORNER: [[f32; 2]; 10] = [[1.52866483, 0.0], [1.08849296, 0.0], [0.86840694, 0.0], [0.63149379, 0.07491139],
    [0.37282383, 0.16905956], [0.16905956, 0.37282383], [0.07491139, 0.63149379], [0.0, 0.86840694], [0.0, 1.08849296], [0.0, 1.52866483]];
const STEPS: usize = 14;

impl Shape {
    fn new(w: f32, h: f32, radius: f32) -> Shape {
        let eased = radius * CORNER[0][0];
        if eased > w.min(h) / 2.0 { return Shape { radius, reach: radius, corner: vec![] }; }   // no room to ease in: a capsule
        let mut corner = vec![[0.0; 2]; 3 * STEPS + 1];
        for c in 0..3 { for s in 0..=STEPS {
            let t = s as f32 / STEPS as f32;
            let m = 1.0 - t;
            let k = [m * m * m, 3.0 * m * m * t, 3.0 * m * t * t, t * t * t];
            corner[c * STEPS + s] = [0, 1].map(|i| radius * (0..4).map(|j| k[j] * CORNER[c * 3 + j][i]).sum::<f32>());
        } }
        Shape { radius, reach: eased, corner }
    }

    /// In the top left quarter: the distance inwards from the edge (negative outside), then how far out
    /// goes sideways and how far up.
    fn at(&self, u: f32, v: f32) -> (f32, f32, f32) {
        let (depth, nu, nv);
        if u >= self.reach || v >= self.reach {
            depth = u.min(v);
            (nu, nv) = if u < v { (1.0, 0.0) } else { (0.0, 1.0) };
        } else if self.corner.is_empty() {
            let (dx, dy) = (self.radius - u, self.radius - v);
            let len = (dx * dx + dy * dy).sqrt().max(1e-4);
            depth = self.radius - len;
            (nu, nv) = (dx / len, dy / len);
        } else {
            let (mut best, mut away, mut side) = (f32::MAX, [0.0; 2], 1.0);
            for ends in self.corner.windows(2) {
                let ([ax, ay], [bx, by]) = (ends[0], ends[1]);
                let (ex, ey, px, py) = (bx - ax, by - ay, u - ax, v - ay);
                let t = ((px * ex + py * ey) / (ex * ex + ey * ey)).clamp(0.0, 1.0);
                let (qx, qy) = (px - t * ex, py - t * ey);
                let dd = qx * qx + qy * qy;
                if dd < best { best = dd; away = [qx, qy]; side = ey * px - ex * py; }
            }
            let len = best.sqrt();
            depth = if side > 0.0 { len } else { -len };
            (nu, nv) = (away[0].abs() / len.max(1e-4), away[1].abs() / len.max(1e-4));
        }
        (depth, nu, nv)
    }
}
