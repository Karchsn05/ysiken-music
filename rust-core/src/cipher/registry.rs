use std::collections::HashMap;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::Arc;
use std::sync::OnceLock;
use parking_lot::RwLock;
use super::NativePlayerScript;

static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
static SCRIPT_REGISTRY: OnceLock<RwLock<HashMap<i64, Arc<NativePlayerScript>>>> = OnceLock::new();

fn get_registry() -> &'static RwLock<HashMap<i64, Arc<NativePlayerScript>>> {
    SCRIPT_REGISTRY.get_or_init(|| RwLock::new(HashMap::new()))
}

pub fn register_script(script: NativePlayerScript) -> i64 {
    let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    let mut reg = get_registry().write();
    // Evict oldest handle to prevent unbounded growth without dropping recent handles
    if reg.len() >= 16 {
        if let Some(&oldest) = reg.keys().min() {
            reg.remove(&oldest);
        }
    }
    reg.insert(handle, Arc::new(script));
    handle
}

pub fn get_script(handle: i64) -> Option<Arc<NativePlayerScript>> {
    if handle <= 0 {
        return None;
    }
    let reg = get_registry().read();
    reg.get(&handle).cloned()
}

pub fn unregister_script(handle: i64) -> bool {
    if handle <= 0 {
        return false;
    }
    let mut reg = get_registry().write();
    reg.remove(&handle).is_some()
}

