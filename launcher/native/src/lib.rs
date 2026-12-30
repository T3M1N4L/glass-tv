//! The launcher's pixel work, moved off the Java heap: clear liquid glass, blurs and wallpaper
//! shading. `lens` works out how a piece of glass bends light, `picture` prepares what is behind
//! it, and `bake` paints one through the other. `jni` is the thin layer Java calls.
//!
//! Everything on the hot paths is whole-number arithmetic. LLVM won't use NEON for f32 on 32-bit
//! ARM, because NEON there rounds tiny numbers differently, but it does for integers.

pub mod bake;
#[cfg(any(target_os = "android", feature = "host-jni"))]
mod jni;
pub mod lens;
pub mod picture;
pub mod planes;

/// Someone else's RGBA pixels, usually a locked bitmap. Rows may have padding after them.
pub struct Pixels<'a> {
    pub data: &'a mut [u8],
    pub stride: usize,
    pub w: usize,
    pub h: usize,
}

impl Pixels<'_> {
    pub fn row(&mut self, y: usize) -> &mut [[u8; 4]] {
        self.data[y * self.stride..][..self.w * 4].as_chunks_mut().0
    }

    fn seen(&self, y: usize) -> &[[u8; 4]] { self.data[y * self.stride..][..self.w * 4].as_chunks().0 }
}

/// Each pixel of `a` over the one of `b`, and both of their right-hand neighbours, averaged.
fn averages<'a>(a: &'a [[u8; 4]], b: &'a [[u8; 4]]) -> impl Iterator<Item = [u8; 4]> + 'a {
    // Two colours at a time in one number, with room between them for the sum.
    const TWO: u32 = 0x00FF_00FF;
    a.as_chunks::<2>().0.iter().zip(b.as_chunks::<2>().0).map(|(a, b)| {
        let [p, q, r, s] = [a[0], a[1], b[0], b[1]].map(u32::from_le_bytes);
        let even = (p & TWO) + (q & TWO) + (r & TWO) + (s & TWO) + 0x0002_0002 >> 2 & TWO;
        let odd = (p >> 8 & TWO) + (q >> 8 & TWO) + (r >> 8 & TWO) + (s >> 8 & TWO) + 0x0002_0002 >> 2 & TWO;
        (even | odd << 8).to_le_bytes()
    })
}
