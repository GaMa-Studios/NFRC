use crate::spatial_index::{SpatialIndex, SpatialIndexError};
use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

static NEXT_HANDLE: AtomicU64 = AtomicU64::new(1);
static REGISTRY: OnceLock<Mutex<HashMap<u64, Arc<SpatialIndex>>>> = OnceLock::new();

fn registry() -> &'static Mutex<HashMap<u64, Arc<SpatialIndex>>> {
    REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}

#[derive(Debug)]
pub enum RegistryError {
    InvalidHandle,
    HandleSpaceExhausted,
    Poisoned,
    Index,
}

impl From<SpatialIndexError> for RegistryError {
    fn from(value: SpatialIndexError) -> Self { Self::Index(value) }
}

/// Builds the index before taking the registry lock. The returned handle is opaque,
/// monotonically allocated, and never reused during this process lifetime.
pub fn create(bounds: &[f64]) -> Result<u64, RegistryError> {
    let index = Arc::new(SpatialIndex::build(bounds)?);
    let mut next = NEXT_HANDLE.load(Ordering::Relaxed);
    let handle = loop {
        if next == 0 || next > i64::MAX as u64 {
            return Err(RegistryError::HandleSpaceExhausted);
        }
        match NEXT_HANDLE.compare_exchange_weak(
            next, next + 1, Ordering::Relaxed, Ordering::Relaxed
        ) {
            Ok(_) => break next,
            Err(actual) => next = actual,
        }
    };
    registry().lock().map_err(|_| RegistryError::Poisoned)?.insert(handle, index);
    Ok(handle)
}

/// Atomically publishes a replacement snapshot. Existing queries retain their Arc
/// and finish against the old immutable index; later queries see the new snapshot.
pub fn replace(handle: u64, bounds: &[f64]) -> Result<(), RegistryError> {
    let replacement = Arc::new(SpatialIndex::build(bounds)?);
    let mut entries = registry().lock().map_err(|_| RegistryError::Poisoned)?;
    let slot = entries.get_mut(&handle).ok_or(RegistryError::InvalidHandle)?;
    *slot = replacement;
    Ok(())
}

/// Clones the immutable index under the registry lock, then performs the expensive
/// query after releasing the lock. Multiple queries can therefore run concurrently.
pub fn query(handle: u64, queries: &[f64]) -> Result<Vec<(u32, u32)>, RegistryError> {
    let index = {
        let entries = registry().lock().map_err(|_| RegistryError::Poisoned)?;
        Arc::clone(entries.get(&handle).ok_or(RegistryError::InvalidHandle)?)
    };
    Ok(index.query_batch(queries)?)
}

pub fn destroy(handle: u64) -> Result<bool, RegistryError> {
    let removed = registry().lock().map_err(|_| RegistryError::Poisoned)?.remove(&handle);
    if removed.is_none() { return Err(RegistryError::InvalidHandle); }
    Ok(true)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::thread;

    fn box_data(max: f64) -> Vec<f64> { vec![0.0, 0.0, 0.0, max, max, max] }
    fn box_range(min: f64, max: f64) -> Vec<f64> {
        vec![min, min, min, max, max, max]
    }

    #[test]
    fn create_query_replace_destroy_and_stale_handle() {
        let handle = create(&box_data(1.0)).unwrap();
        assert_eq!(query(handle, &box_data(0.5)).unwrap(), vec![(0, 0)]);
        replace(handle, &box_range(10.0, 11.0)).unwrap();
        assert!(query(handle, &box_data(0.5)).unwrap().is_empty());
        assert_eq!(query(handle, &box_range(10.0, 10.5)).unwrap(), vec![(0, 0)]);
        assert!(destroy(handle).unwrap());
        assert!(matches!(query(handle, &box_data(0.5)), Err(RegistryError::InvalidHandle)));
        assert!(matches!(destroy(handle), Err(RegistryError::InvalidHandle)));
    }

    #[test]
    fn concurrent_queries_share_an_immutable_index() {
        let handle = create(&box_data(10.0)).unwrap();
        let workers: Vec<_> = (0..12).map(|_| {
            thread::spawn(move || {
                for _ in 0..100 {
                    assert_eq!(query(handle, &box_data(1.0)).unwrap(), vec![(0, 0)]);
                }
            })
        }).collect();
        for worker in workers { worker.join().unwrap(); }
        destroy(handle).unwrap();
    }

    #[test]
    fn replacement_is_built_before_publication() {
        let handle = create(&box_data(2.0)).unwrap();
        assert!(replace(handle, &[f64::NAN, 0.0, 0.0, 1.0, 1.0, 1.0]).is_err());
        assert_eq!(query(handle, &box_data(1.0)).unwrap(), vec![(0, 0)]);
        destroy(handle).unwrap();
    }
}
