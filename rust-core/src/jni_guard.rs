/// # Safety
/// `ptr` must point to `count * size_of::<T>()` readable bytes, and each resulting
/// bit pattern must be a valid `T`.
#[inline]
pub(crate) unsafe fn read_unaligned_values<T: Copy>(ptr: *const u8, count: usize) -> Vec<T> {
    let value_size = std::mem::size_of::<T>();
    (0..count)
        .map(|index| std::ptr::read_unaligned(ptr.add(index * value_size).cast::<T>()))
        .collect()
}

/// # Safety
/// `ptr` must point to `values.len() * size_of::<T>()` writable bytes.
#[inline]
pub(crate) unsafe fn write_unaligned_values<T: Copy>(ptr: *mut u8, values: &[T]) {
    let value_size = std::mem::size_of::<T>();
    for (index, value) in values.iter().enumerate() {
        std::ptr::write_unaligned(ptr.add(index * value_size).cast::<T>(), *value);
    }
}

#[cfg(test)]
mod tests {
    use super::{read_unaligned_values, write_unaligned_values};

    #[test]
    fn unaligned_values_can_be_read_and_written() {
        let values = [0x1234_i16, -2_i16];
        let mut bytes = [0_u8; 5];
        unsafe {
            write_unaligned_values(bytes.as_mut_ptr().add(1), &values);
            let read: Vec<i16> = read_unaligned_values(bytes.as_ptr().add(1), values.len());
            assert_eq!(read, values);
        }
    }

    #[test]
    fn unaligned_float_values_can_be_written() {
        let values = [0.25_f32, 0.75_f32];
        let mut bytes = [0_u8; 9];
        unsafe {
            write_unaligned_values(bytes.as_mut_ptr().add(1), &values);
            let read: Vec<f32> = read_unaligned_values(bytes.as_ptr().add(1), values.len());
            assert_eq!(read, values);
        }
    }
}

/// Macro for protecting JNI calls from Rust panics that would trigger SIGABRT.
#[macro_export]
macro_rules! jni_safe_call {
    ($env:expr, $fallback:expr, $body:expr) => {
        match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| $body)) {
            Ok(val) => val,
            Err(panic_payload) => {
                let msg = if let Some(s) = panic_payload.downcast_ref::<&str>() {
                    s.to_string()
                } else if let Some(s) = panic_payload.downcast_ref::<String>() {
                    s.clone()
                } else {
                    "Unknown Rust panic in JNI call".to_string()
                };
                log::error!("Rust panic caught across JNI boundary: {}", msg);
                let _ = $env.throw_new("java/lang/RuntimeException", msg);
                $fallback
            }
        }
    };
    ($fallback:expr, $body:expr) => {
        match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| $body)) {
            Ok(val) => val,
            Err(panic_payload) => {
                let msg = if let Some(s) = panic_payload.downcast_ref::<&str>() {
                    s.to_string()
                } else if let Some(s) = panic_payload.downcast_ref::<String>() {
                    s.clone()
                } else {
                    "Unknown Rust panic in JNI call".to_string()
                };
                log::error!("Rust panic caught across JNI boundary: {}", msg);
                $fallback
            }
        }
    };
}
