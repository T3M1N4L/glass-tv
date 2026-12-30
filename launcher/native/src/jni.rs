//! What Java's Glass class calls. Everything is checked here, so bad input becomes an
//! IllegalArgumentException, and a panic would too rather than cross into Java.

use crate::Pixels;
use crate::bake::{Behind, bake};
use crate::lens::{Kind, Lens, MOST, Shadows, Tiles};
use crate::picture::Picture;
use std::ffi::{CStr, c_char, c_int, c_void};
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

type Object = *mut c_void;
/// JNI's function table, as far as it's used here; the places are fixed by the JNI specification.
type Env = *mut *const [*const c_void; 15];
const FIND_CLASS: usize = 6;
const THROW_NEW: usize = 14;

type Checked<T> = Result<T, &'static CStr>;

/// Runs `f`, and turns what goes wrong into a Java exception.
fn run<T: Default>(env: Env, f: impl FnOnce() -> Checked<T>) -> T {
    let message = match catch_unwind(AssertUnwindSafe(f)) {
        Ok(Ok(v)) => return v,
        Ok(Err(message)) => message,
        Err(_) => c"Something went wrong in libglass",
    };
    unsafe {
        let find: extern "C" fn(Env, *const c_char) -> Object = std::mem::transmute((**env)[FIND_CLASS]);
        let throw: extern "C" fn(Env, Object, *const c_char) -> c_int = std::mem::transmute((**env)[THROW_NEW]);
        let class = find(env, c"java/lang/IllegalArgumentException".as_ptr());
        if !class.is_null() { throw(env, class, message.as_ptr()); }
    }
    T::default()
}

fn check(ok: bool, message: &'static CStr) -> Checked<()> { if ok { Ok(()) } else { Err(message) } }

/// Borrows what a handle points at. Java must not free it meanwhile; it all runs on one thread there.
fn held<'a, T>(handle: i64, message: &'static CStr) -> Checked<&'a mut T> {
    unsafe { (handle as usize as *mut T).as_mut() }.ok_or(message)
}

fn handle<T>(v: T) -> i64 { Box::into_raw(Box::new(v)) as usize as i64 }

fn free<T>(handle: i64, message: &'static CStr) -> Checked<()> {
    check(handle != 0, message)?;
    drop(unsafe { Box::from_raw(handle as usize as *mut T) });
    Ok(())
}

const NO_LENS: &CStr = c"No lens";
const NO_PICTURE: &CStr = c"No picture";

fn side(v: i32) -> Checked<usize> {
    check((1..=MOST as i32).contains(&v), c"The size must be from 1 to 8192")?;
    Ok(v as usize)
}

/// A length that has to be more than nothing, or may be nothing. False for NaN too.
fn some(v: f32) -> bool { v > 0.0 && v <= MOST as f32 }
fn any(v: f32) -> bool { v == 0.0 || some(v) }
fn near(v: i32) -> bool { v.unsigned_abs() as usize <= 2 * MOST }

// ---------------------------------------------------------------- bitmaps

#[repr(C)]
#[derive(Default)]
struct Info { width: u32, height: u32, stride: u32, format: i32, flags: u32 }
const RGBA_8888: i32 = 1;

#[link(name = "jnigraphics")]
unsafe extern "C" {
    fn AndroidBitmap_getInfo(env: Env, bitmap: Object, info: *mut Info) -> c_int;
    fn AndroidBitmap_lockPixels(env: Env, bitmap: Object, pixels: *mut *mut c_void) -> c_int;
    fn AndroidBitmap_unlockPixels(env: Env, bitmap: Object) -> c_int;
}

/// A bitmap's pixels, held in place until this is dropped.
struct Locked { env: Env, bitmap: Object, info: Info, pixels: *mut c_void }

impl Locked {
    fn new(env: Env, bitmap: Object) -> Checked<Locked> {
        check(!bitmap.is_null(), c"No bitmap")?;
        let mut info = Info::default();
        check(unsafe { AndroidBitmap_getInfo(env, bitmap, &mut info) } == 0, c"Not a usable bitmap")?;
        check(info.format == RGBA_8888, c"The bitmap must be ARGB_8888")?;
        check((1..=MOST as u32).contains(&info.width) && (1..=MOST as u32).contains(&info.height) && info.stride >= info.width * 4,
            c"The bitmap's sides must be from 1 to 8192")?;
        let mut pixels = null_mut();
        check(unsafe { AndroidBitmap_lockPixels(env, bitmap, &mut pixels) } == 0, c"The bitmap's pixels can't be reached")?;
        let locked = Locked { env, bitmap, info, pixels };
        check(!pixels.is_null(), c"The bitmap has no pixels")?;
        Ok(locked)
    }

    fn pixels(&mut self) -> Pixels<'_> {
        let (w, h, stride) = (self.info.width as usize, self.info.height as usize, self.info.stride as usize);
        let data = unsafe { std::slice::from_raw_parts_mut(self.pixels as *mut u8, stride * (h - 1) + w * 4) };
        Pixels { data, stride, w, h }
    }
}

impl Drop for Locked {
    fn drop(&mut self) { unsafe { AndroidBitmap_unlockPixels(self.env, self.bitmap); } }
}

// ---------------------------------------------------------------- Glass.java

#[unsafe(no_mangle)]
extern "system" fn Java_com_mihir_tvhome_Glass_lens(env: Env, _: Object, panel: u8, w: i32, h: i32, radius: f32, pt: f32) -> i64 {
    run(env, || {
        check(any(radius) && some(pt), c"The radius or density makes no sense")?;
        Ok(handle(Lens::rounded(if panel != 0 { Kind::Panel } else { Kind::Clear }, side(w)?, side(h)?, radius, pt)))
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_mihir_tvhome_Glass_shapeLens(env: Env, _: Object, mask: Object, stroke: f32, pt: f32) -> i64 {
    run(env, || {
        check(some(stroke) && some(pt), c"The stroke or density makes no sense")?;
        let mut mask = Locked::new(env, mask)?;
        let mut p = mask.pixels();
        let (w, h) = (p.w, p.h);
        let mut coverage = Vec::with_capacity(w * h);
        for y in 0..h { coverage.extend(p.row(y).iter().map(|c| c[3])); }
        Ok(handle(Lens::shaped(w, h, &coverage, stroke, pt)))
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_mihir_tvhome_Glass_tileShadows(env: Env, _: Object, lens: i64, left: i32, top: i32, w: i32, h: i32,
        pitch: i32, count: i32, radius: f32, drop: f32, blur: f32) {
    run(env, || {
        let lens: &mut Lens = held(lens, NO_LENS)?;
        side(w)?; side(h)?; side(pitch)?; side(count)?;
        check(near(left) && near(top) && any(radius) && any(drop.abs()) && some(blur), c"The tiles' shadows make no sense")?;
        lens.shadows = Some(Shadows::new(lens.w, lens.h, &Tiles { left, top, w, h, pitch, count, radius, drop, blur }));
        Ok(())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_mihir_tvhome_Glass_freeLens(env: Env, _: Object, lens: i64) { run(env, || free::<Lens>(lens, NO_LENS)) }

fn radius(v: i32) -> Checked<usize> {
    check((0..=100).contains(&v), c"The blur must be from 0 to 100")?;
    Ok(v as usize)
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_mihir_tvhome_Glass_picture(env: Env, _: Object, screen: Object, soft: i32) -> i64 {
    run(env, || {
        let soft = radius(soft)?;
        let mut screen = Locked::new(env, screen)?;
        check(screen.info.width >= 4 && screen.info.height >= 4, c"The picture is too small")?;
        Ok(handle(Picture::new(&mut screen.pixels(), soft)))
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_mihir_tvhome_Glass_pictureFrom(env: Env, _: Object, half: Object, soft: i32) -> i64 {
    run(env, || {
        let soft = radius(soft)?;
        let mut half = Locked::new(env, half)?;
        check(half.info.width >= 2 && half.info.height >= 2, c"The picture is too small")?;
        Ok(handle(Picture::from_half(&mut half.pixels(), soft)))
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_mihir_tvhome_Glass_dimmed(env: Env, _: Object, picture: i64, out: Object, light: f32) {
    run(env, || {
        let picture: &mut Picture = held(picture, NO_PICTURE)?;
        check((0.0..=1.0).contains(&light), c"The light must be from 0 to 1")?;
        let mut out = Locked::new(env, out)?;
        let mut out = out.pixels();
        check((out.w, out.h) == (picture.half.w, picture.half.h), c"The bitmap must be half the picture's size")?;
        picture.dimmed(&mut out, light);
        Ok(())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_mihir_tvhome_Glass_bake(env: Env, _: Object, lens: i64, picture: i64, left: i32, top: i32, dim: f32,
        mode: i32, travel: f32, out: Object) {
    run(env, || {
        let (lens, picture): (&mut Lens, &mut Picture) = (held(lens, NO_LENS)?, held(picture, NO_PICTURE)?);
        check(near(left) && near(top), c"The glass is too far off the screen")?;
        check((0.0..=1.0).contains(&dim) && (0.0..=1.0).contains(&travel), c"The light and travel must be from 0 to 1")?;
        let behind = match mode {
            0 => Behind::Sharp { travel },
            1 => Behind::Soft,
            2 => Behind::Smoked,
            _ => return Err(c"The mode must be 0, 1 or 2"),
        };
        let mut out = Locked::new(env, out)?;
        let mut out = out.pixels();
        check((out.w, out.h) == (lens.w, lens.h) || (2 * out.w, 2 * out.h) == (lens.w, lens.h), c"The bitmap must be the lens's size, or exactly half")?;
        bake(lens, picture, left, top, dim, behind, &mut out);
        Ok(())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_com_mihir_tvhome_Glass_freePicture(env: Env, _: Object, picture: i64) { run(env, || free::<Picture>(picture, NO_PICTURE)) }

/// For parity/: how much memory a lens (0) or a picture (1) holds.
#[cfg(feature = "host-jni")]
#[unsafe(no_mangle)]
extern "system" fn Java_com_mihir_tvhome_Parity_bytes(_: Env, _: Object, which: i32, handle: i64) -> i64 {
    match which { 0 => held::<Lens>(handle, NO_LENS).unwrap().bytes() as i64, _ => held::<Picture>(handle, NO_PICTURE).unwrap().bytes() as i64 }
}
