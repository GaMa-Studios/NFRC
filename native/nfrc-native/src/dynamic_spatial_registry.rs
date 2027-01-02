use crate::dynamic_spatial_index::{DynamicIndexError, DynamicSpatialIndex};
use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock, RwLock};

static NEXT: AtomicU64 = AtomicU64::new(1);
static REGISTRY: OnceLock<Mutex<HashMap<u64, Arc<RwLock<DynamicSpatialIndex>>>>> = OnceLock::new();
fn registry() -> &'static Mutex<HashMap<u64, Arc<RwLock<DynamicSpatialIndex>>>> {
    REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}
#[derive(Debug)]
pub enum Error { InvalidHandle, Exhausted, Poisoned, Index(DynamicIndexError) }
impl From<DynamicIndexError> for Error { fn from(e: DynamicIndexError) -> Self { Self::Index(e) } }
pub fn create() -> Result<u64, Error> {
    let mut next = NEXT.load(Ordering::Relaxed);
    let handle = loop {
        if next == 0 || next > i64::MAX as u64 { return Err(Error::Exhausted); }
        match NEXT.compare_exchange_weak(next, next + 1, Ordering::Relaxed, Ordering::Relaxed) {
            Ok(_) => break next,
            Err(actual) => next = actual,
        }
    };
    registry().lock().map_err(|_| Error::Poisoned)?
        .insert(handle, Arc::new(RwLock::new(DynamicSpatialIndex::new())));
    Ok(handle)
}
fn get(handle: u64) -> Result<Arc<RwLock<DynamicSpatialIndex>>, Error> {
    registry().lock().map_err(|_| Error::Poisoned)?
        .get(&handle).cloned().ok_or(Error::InvalidHandle)
}
pub fn upsert(handle: u64, keys: &[u64], bounds: &[f64]) -> Result<(), Error> {
    if bounds.len() != keys.len().checked_mul(6).ok_or(Error::Index(DynamicIndexError::MalformedData))? {
        return Err(Error::Index(DynamicIndexError::MalformedData));
    }
    let updates: Vec<_> = keys.iter().enumerate().map(|(i,k)| {
        let o=i*6; (*k,[bounds[o],bounds[o+1],bounds[o+2],bounds[o+3],bounds[o+4],bounds[o+5]])
    }).collect();
    get(handle)?.write().map_err(|_| Error::Poisoned)?.upsert_batch(&updates)?;
    Ok(())
}
/// Applies upserts and removals while holding one exclusive index lock.
/// Upsert validation completes before any mutation; readers never observe a half-applied batch.
pub fn apply(
    handle: u64,
    keys: &[u64],
    bounds: &[f64],
    removals: &[u64],
) -> Result<usize, Error> {
    if bounds.len() != keys.len().checked_mul(6).ok_or(Error::Index(DynamicIndexError::MalformedData))? {
        return Err(Error::Index(DynamicIndexError::MalformedData));
    }
    let updates: Vec<_> = keys.iter().enumerate().map(|(i, key)| {
        let offset = i * 6;
        (*key, [
            bounds[offset], bounds[offset + 1], bounds[offset + 2],
            bounds[offset + 3], bounds[offset + 4], bounds[offset + 5],
        ])
    }).collect();
    let index = get(handle)?;
    let mut guard = index.write().map_err(|_| Error::Poisoned)?;
    guard.upsert_batch(&updates)?;
    Ok(guard.remove_batch(removals))
}
pub fn remove(handle: u64, keys: &[u64]) -> Result<usize, Error> {
    Ok(get(handle)?.write().map_err(|_| Error::Poisoned)?.remove_batch(keys))
}
pub fn query(handle: u64, bounds: &[f64]) -> Result<Vec<(u32,u64)>, Error> {
    Ok(get(handle)?.read().map_err(|_| Error::Poisoned)?.query_batch(bounds)?)
}
pub fn destroy(handle: u64) -> Result<(), Error> {
    registry().lock().map_err(|_| Error::Poisoned)?.remove(&handle).ok_or(Error::InvalidHandle)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn apply_is_atomic_for_validation_and_removal() {
        let handle = create().expect("create index");
        apply(handle, &[7], &[0.0, 0.0, 0.0, 1.0, 1.0, 1.0], &[])
            .expect("initial insert");

        let invalid = apply(
            handle,
            &[8],
            &[f64::NAN, 0.0, 0.0, 1.0, 1.0, 1.0],
            &[7],
        );
        assert!(invalid.is_err(), "invalid upsert batch must fail");

        let found = query(handle, &[0.0, 0.0, 0.0, 1.0, 1.0, 1.0])
            .expect("query after rejected apply");
        assert_eq!(found, vec![(0, 7)], "failed apply must not remove existing key");

        apply(handle, &[8], &[4.0, 4.0, 4.0, 5.0, 5.0, 5.0], &[7])
            .expect("valid replacement batch");
        assert_eq!(
            query(handle, &[0.0, 0.0, 0.0, 1.0, 1.0, 1.0]).expect("old query"),
            Vec::<(u32, u64)>::new()
        );
        assert_eq!(
            query(handle, &[4.0, 4.0, 4.0, 5.0, 5.0, 5.0]).expect("new query"),
            vec![(0, 8)]
        );
        destroy(handle).expect("destroy index");
    }
}
