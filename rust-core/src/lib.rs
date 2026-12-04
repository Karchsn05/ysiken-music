#[cfg(all(target_os = "android", not(feature = "jni")))]
compile_error!("ysiken-core android cdylib requires the jni feature (Java_* symbols)");

#[cfg(feature = "jni")]
#[macro_use]
pub mod jni_guard;
pub mod buffer;
pub mod cipher;
pub mod palette;
pub mod search;
pub mod shazam;
pub mod waveform;

#[cfg(feature = "jni")]
mod android_bridge;
