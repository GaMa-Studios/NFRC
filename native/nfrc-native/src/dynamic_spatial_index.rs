//! Mutable keyed uniform-grid broad-phase index for batched entity updates.
use crate::geometry::{Aabb, GeometryError, Vec3};
use std::collections::{BTreeMap, BTreeSet};

const CELL: f64 = 16.0;
const MAX_CELLS: u128 = 4096;

#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd)]
struct Cell(i64, i64, i64);

#[derive(Clone, Copy)]
struct CellRange { min: Cell, max: Cell }

impl CellRange {
    fn new(bounds: Aabb) -> Result<Self, DynamicIndexError> {
        fn axis(min: f64, max: f64) -> Result<(i64, i64), DynamicIndexError> {
            let lo = (min / CELL).floor();
            let hi = (max / CELL).floor();
            if !lo.is_finite() || !hi.is_finite()
                || lo < i64::MIN as f64
                || hi >= 9_223_372_036_854_775_808.0
            {
                return Err(DynamicIndexError::CoordinateOutOfRange);
            }
            Ok((lo as i64, hi as i64))
        }
        let (x0, x1) = axis(bounds.min.x, bounds.max.x)?;
        let (y0, y1) = axis(bounds.min.y, bounds.max.y)?;
        let (z0, z1) = axis(bounds.min.z, bounds.max.z)?;
        Ok(Self { min: Cell(x0, y0, z0), max: Cell(x1, y1, z1) })
    }

    fn count(self) -> u128 {
        let x = (self.max.0 as i128 - self.min.0 as i128 + 1) as u128;
        let y = (self.max.1 as i128 - self.min.1 as i128 + 1) as u128;
        let z = (self.max.2 as i128 - self.min.2 as i128 + 1) as u128;
        x.saturating_mul(y).saturating_mul(z)
    }

    fn each(self, mut visit: impl FnMut(Cell)) {
        let mut x = self.min.0;
        loop {
            let mut y = self.min.1;
            loop {
                let mut z = self.min.2;
                loop {
                    visit(Cell(x, y, z));
                    if z == self.max.2 { break; }
                    z += 1;
                }
                if y == self.max.1 { break; }
                y += 1;
            }
            if x == self.max.0 { break; }
            x += 1;
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DynamicIndexError {
    Geometry(GeometryError),
    CoordinateOutOfRange,
    MalformedData,
}
impl From<GeometryError> for DynamicIndexError {
    fn from(error: GeometryError) -> Self { Self::Geometry(error) }
}

/// Keyed index: entity keys are stable identities, independent of dense snapshot slots.
#[derive(Default)]
pub struct DynamicSpatialIndex {
    bounds: BTreeMap<u64, Aabb>,
    cells: BTreeMap<Cell, BTreeSet<u64>>,
    oversized: BTreeSet<u64>,
}

impl DynamicSpatialIndex {
    pub fn new() -> Self { Self::default() }

    /// Applies an atomic batch of key/AABB upserts. Duplicate keys use the last value.
    /// All input is validated before any existing entry is changed.
    pub fn upsert_batch(&mut self, data: &[(u64, [f64; 6])]) -> Result<(), DynamicIndexError> {
        let mut validated = Vec::with_capacity(data.len());
        for (key, values) in data {
            let bounds = Aabb::try_new(
                Vec3::new(values[0], values[1], values[2]),
                Vec3::new(values[3], values[4], values[5]),
            )?;
            let range = CellRange::new(bounds)?;
            validated.push((*key, bounds, range));
        }
        for (key, bounds, range) in validated {
            self.remove_entry(key);
            self.bounds.insert(key, bounds);
            if range.count() > MAX_CELLS {
                self.oversized.insert(key);
            } else {
                range.each(|cell| { self.cells.entry(cell).or_default().insert(key); });
            }
        }
        Ok(())
    }

    /// Removes a batch of keys. Missing keys are harmless and reported as absent.
    pub fn remove_batch(&mut self, keys: &[u64]) -> usize {
        let mut removed = 0;
        for key in keys {
            if self.remove_entry(*key) { removed += 1; }
        }
        removed
    }

    fn remove_entry(&mut self, key: u64) -> bool {
        let Some(bounds) = self.bounds.remove(&key) else { return false; };
        self.oversized.remove(&key);
        if let Ok(range) = CellRange::new(bounds) {
            if range.count() <= MAX_CELLS {
                range.each(|cell| {
                    if let Some(entries) = self.cells.get_mut(&cell) {
                        entries.remove(&key);
                        if entries.is_empty() { self.cells.remove(&cell); }
                    }
                });
            }
        }
        true
    }

    /// Returns sorted (query index, stable entity key) pairs.
    pub fn query_batch(&self, data: &[f64]) -> Result<Vec<(u32, u64)>, DynamicIndexError> {
        if data.len() % 6 != 0 { return Err(DynamicIndexError::MalformedData); }
        let query_count = data.len() / 6;
        if query_count > u32::MAX as usize { return Err(DynamicIndexError::MalformedData); }
        let mut result = Vec::new();
        let mut candidates = BTreeSet::new();
        for query_index in 0..query_count {
            let offset = query_index * 6;
            let query = Aabb::try_new(
                Vec3::new(data[offset], data[offset + 1], data[offset + 2]),
                Vec3::new(data[offset + 3], data[offset + 4], data[offset + 5]),
            )?;
            let range = CellRange::new(query)?;
            candidates.clear();
            candidates.extend(self.oversized.iter().copied());
            if range.count() > MAX_CELLS {
                candidates.extend(self.bounds.keys().copied());
            } else {
                range.each(|cell| {
                    if let Some(keys) = self.cells.get(&cell) {
                        candidates.extend(keys.iter().copied());
                    }
                });
            }
            for key in candidates.iter().copied() {
                if self.bounds.get(&key).is_some_and(|bounds| query.intersects(*bounds)) {
                    result.push((query_index as u32, key));
                }
            }
        }
        Ok(result)
    }

    pub fn len(&self) -> usize { self.bounds.len() }
    pub fn is_empty(&self) -> bool { self.bounds.is_empty() }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn packed(min: [f64; 3], max: [f64; 3]) -> [f64; 6] {
        [min[0], min[1], min[2], max[0], max[1], max[2]]
    }

    #[test]
    fn upsert_move_remove_and_stable_keys() {
        let mut index = DynamicSpatialIndex::new();
        index.upsert_batch(&[
            (91, packed([0.0; 3], [1.0; 3])),
            (7, packed([32.0; 3], [33.0; 3])),
        ]).unwrap();
        let near_origin = [0.0, 0.0, 0.0, 2.0, 2.0, 2.0];
        assert_eq!(index.query_batch(&near_origin).unwrap(), vec![(0, 91)]);

        index.upsert_batch(&[(91, packed([64.0; 3], [65.0; 3]))]).unwrap();
        assert!(index.query_batch(&near_origin).unwrap().is_empty());
        let near_new_position = [63.0, 63.0, 63.0, 66.0, 66.0, 66.0];
        assert_eq!(index.query_batch(&near_new_position).unwrap(), vec![(0, 91)]);

        assert_eq!(index.remove_batch(&[91, 404, 7]), 2);
        assert!(index.is_empty());
        assert!(index.query_batch(&near_new_position).unwrap().is_empty());
    }

    #[test]
    fn invalid_batch_does_not_partially_mutate_index() {
        let mut index = DynamicSpatialIndex::new();
        index.upsert_batch(&[(5, packed([0.0; 3], [1.0; 3]))]).unwrap();
        let invalid = [
            (5, packed([10.0; 3], [11.0; 3])),
            (6, [f64::NAN, 0.0, 0.0, 1.0, 1.0, 1.0]),
        ];
        assert!(index.upsert_batch(&invalid).is_err());
        assert_eq!(index.query_batch(&[0.0, 0.0, 0.0, 2.0, 2.0, 2.0]).unwrap(), vec![(0, 5)]);
        assert_eq!(index.len(), 1);
    }

    #[test]
    fn oversized_entries_and_queries_remain_queryable() {
        let mut index = DynamicSpatialIndex::new();
        index.upsert_batch(&[
            (1, packed([-10000.0; 3], [10000.0; 3])),
            (2, packed([20.0; 3], [21.0; 3])),
        ]).unwrap();
        assert_eq!(index.query_batch(&[19.0, 19.0, 19.0, 22.0, 22.0, 22.0]).unwrap(), vec![(0, 1), (0, 2)]);
        assert_eq!(index.query_batch(&[-20000.0, -20000.0, -20000.0, 20000.0, 20000.0, 20000.0]).unwrap(), vec![(0, 1), (0, 2)]);
    }

    #[test]
    fn randomized_updates_match_brute_force() {
        let mut state = 0x9e3779b97f4a7c15u64;
        let mut random = || {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            (state as f64 / u64::MAX as f64) * 2048.0 - 1024.0
        };
        let mut index = DynamicSpatialIndex::new();
        let mut expected = BTreeMap::<u64, [f64; 6]>::new();

        for batch in 0..8u64 {
            let mut updates = Vec::new();
            for n in 0..150u64 {
                let key = batch * 150 + n;
                let x = random();
                let y = random();
                let z = random();
                let bounds = packed([x, y, z], [x + 2.0, y + 2.0, z + 2.0]);
                updates.push((key, bounds));
                expected.insert(key, bounds);
            }
            index.upsert_batch(&updates).unwrap();

            let mut queries = Vec::new();
            for _ in 0..32 {
                let x = random();
                let y = random();
                let z = random();
                queries.extend_from_slice(&packed([x, y, z], [x + 24.0, y + 24.0, z + 24.0]));
            }
            let actual = index.query_batch(&queries).unwrap();
            let mut brute = Vec::new();
            for query_index in 0..queries.len() / 6 {
                let o = query_index * 6;
                let query = Aabb::try_new(
                    Vec3::new(queries[o], queries[o + 1], queries[o + 2]),
                    Vec3::new(queries[o + 3], queries[o + 4], queries[o + 5]),
                ).unwrap();
                for (key, values) in &expected {
                    let bounds = Aabb::try_new(
                        Vec3::new(values[0], values[1], values[2]),
                        Vec3::new(values[3], values[4], values[5]),
                    ).unwrap();
                    if query.intersects(bounds) { brute.push((query_index as u32, *key)); }
                }
            }
            assert_eq!(actual, brute);
        }
    }

    #[test]
    fn duplicate_upserts_keep_last_value() {
        let mut index = DynamicSpatialIndex::new();
        index.upsert_batch(&[
            (42, packed([0.0; 3], [1.0; 3])),
            (42, packed([48.0; 3], [49.0; 3])),
        ]).unwrap();
        assert_eq!(index.len(), 1);
        assert!(index.query_batch(&[0.0, 0.0, 0.0, 2.0, 2.0, 2.0]).unwrap().is_empty());
        assert_eq!(index.query_batch(&[47.0, 47.0, 47.0, 50.0, 50.0, 50.0]).unwrap(), vec![(0, 42)]);
    }
}
