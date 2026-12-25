//! Immutable uniform-grid broad-phase index for batched AABB queries.
use std::collections::BTreeMap;
use crate::geometry::{Aabb, GeometryError, Vec3};

const CELL: f64 = 16.0;
const MAX_CELLS: u128 = 4096;
#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd)]
struct Cell(i64, i64, i64);
#[derive(Clone, Copy)]
struct Range { min: Cell, max: Cell }

impl Range {
    fn new(b: Aabb) -> Result<Self, SpatialIndexError> {
        fn axis(a: f64, b: f64) -> Result<(i64,i64), SpatialIndexError> {
            let lo=(a/CELL).floor(); let hi=(b/CELL).floor();
            if !lo.is_finite() || !hi.is_finite() || lo < i64::MIN as f64 || hi >= 9_223_372_036_854_775_808.0 {
                return Err(SpatialIndexError::CoordinateOutOfRange);
            }
            Ok((lo as i64,hi as i64))
        }
        let (x0,x1)=axis(b.min.x,b.max.x)?; let (y0,y1)=axis(b.min.y,b.max.y)?; let (z0,z1)=axis(b.min.z,b.max.z)?;
        Ok(Self { min:Cell(x0,y0,z0), max:Cell(x1,y1,z1) })
    }
    fn count(self)->u128 {
        let x=(self.max.0 as i128-self.min.0 as i128+1) as u128;
        let y=(self.max.1 as i128-self.min.1 as i128+1) as u128;
        let z=(self.max.2 as i128-self.min.2 as i128+1) as u128;
        x.saturating_mul(y).saturating_mul(z)
    }
    fn each(self, mut f:impl FnMut(Cell)) {
        let mut x=self.min.0;
        loop { let mut y=self.min.1;
            loop { let mut z=self.min.2;
                loop { f(Cell(x,y,z)); if z==self.max.2 {break;} z+=1; }
                if y==self.max.1 {break;} y+=1;
            }
            if x==self.max.0 {break;} x+=1;
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SpatialIndexError { Geometry(GeometryError), CoordinateOutOfRange, TooManyEntries, MalformedData }
impl From<GeometryError> for SpatialIndexError { fn from(e:GeometryError)->Self { Self::Geometry(e) } }

pub struct SpatialIndex { boxes:Vec<Aabb>, cells:BTreeMap<Cell,Vec<u32>>, oversized:Vec<u32> }
impl SpatialIndex {
    pub fn build(data:&[f64])->Result<Self,SpatialIndexError> {
        if data.len()%6!=0 {return Err(SpatialIndexError::MalformedData);}
        let n=data.len()/6; if n>u32::MAX as usize {return Err(SpatialIndexError::TooManyEntries);}
        let mut boxes=Vec::with_capacity(n); let mut cells:BTreeMap<Cell,Vec<u32>>=BTreeMap::new(); let mut oversized=Vec::new();
        for i in 0..n {
            let o=i*6;
            let b=Aabb::try_new(Vec3::new(data[o],data[o+1],data[o+2]),Vec3::new(data[o+3],data[o+4],data[o+5]))?;
            let r=Range::new(b)?;
            if r.count()>MAX_CELLS {oversized.push(i as u32);}
            else {r.each(|c| cells.entry(c).or_default().push(i as u32));}
            boxes.push(b);
        }
        Ok(Self{boxes,cells,oversized})
    }

    /// Stable (query index, snapshot index) pairs; exact tests eliminate broad-phase false positives.
    pub fn query_batch(&self,data:&[f64])->Result<Vec<(u32,u32)>,SpatialIndexError> {
        if data.len()%6!=0 {return Err(SpatialIndexError::MalformedData);}
        let nq=data.len()/6; if nq>u32::MAX as usize {return Err(SpatialIndexError::TooManyEntries);}
        let mut result=Vec::new(); let mut seen=vec![u32::MAX;self.boxes.len()]; let mut candidates=Vec::new();
        for q in 0..nq {
            let o=q*6;
            let b=Aabb::try_new(Vec3::new(data[o],data[o+1],data[o+2]),Vec3::new(data[o+3],data[o+4],data[o+5]))?;
            let r=Range::new(b)?; candidates.clear(); candidates.extend_from_slice(&self.oversized);
            if r.count()>MAX_CELLS {candidates.extend(0..self.boxes.len() as u32);}
            else {r.each(|c| if let Some(v)=self.cells.get(&c) {candidates.extend_from_slice(v);});}
            candidates.sort_unstable(); candidates.dedup();
            for &e in &candidates {
                if seen[e as usize]==q as u32 {continue;}
                seen[e as usize]=q as u32;
                if b.intersects(self.boxes[e as usize]) {result.push((q as u32,e));}
            }
        }
        Ok(result)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn add(v:&mut Vec<f64>,a:[f64;3],b:[f64;3]) {v.extend_from_slice(&[a[0],a[1],a[2],b[0],b[1],b[2]]);}
    fn brute(e:&[f64],q:&[f64])->Vec<(u32,u32)> {
        let mut out=Vec::new();
        for qi in 0..q.len()/6 {let o=qi*6;let qb=Aabb::try_new(Vec3::new(q[o],q[o+1],q[o+2]),Vec3::new(q[o+3],q[o+4],q[o+5])).unwrap();
            for ei in 0..e.len()/6 {let o=ei*6;let eb=Aabb::try_new(Vec3::new(e[o],e[o+1],e[o+2]),Vec3::new(e[o+3],e[o+4],e[o+5])).unwrap();if qb.intersects(eb){out.push((qi as u32,ei as u32));}}
        } out
    }
    #[test] fn grid_matches_brute_force_randomized() {
        let mut s=0x123456789abcdefu64; let mut rnd=||{s^=s<<13;s^=s>>7;s^=s<<17;(s as f64/u64::MAX as f64)*2048.0-1024.0};
        let mut e=Vec::new();let mut q=Vec::new();
        for _ in 0..1500 {let x=rnd();let y=rnd();let z=rnd();add(&mut e,[x,y,z],[x+1.0,y+1.0,z+1.0]);}
        for _ in 0..300 {let x=rnd();let y=rnd();let z=rnd();add(&mut q,[x,y,z],[x+32.0,y+32.0,z+32.0]);}
        assert_eq!(SpatialIndex::build(&e).unwrap().query_batch(&q).unwrap(),brute(&e,&q));
    }
    #[test] fn oversized_boxes_and_queries_are_safe() {
        let mut e=Vec::new();add(&mut e,[-10000.0;3],[10000.0;3]);add(&mut e,[20.0;3],[21.0;3]);
        let mut q=Vec::new();add(&mut q,[19.0;3],[22.0;3]);add(&mut q,[-20000.0;3],[20000.0;3]);
        assert_eq!(SpatialIndex::build(&e).unwrap().query_batch(&q).unwrap(),brute(&e,&q));
    }
    #[test] fn stable_order_and_touching_faces() {
        let mut e=Vec::new();add(&mut e,[0.0;3],[1.0;3]);add(&mut e,[1.0,0.0,0.0],[2.0,1.0,1.0]);
        let mut q=Vec::new();add(&mut q,[-1.0;3],[1.0,2.0,2.0]);
        assert_eq!(SpatialIndex::build(&e).unwrap().query_batch(&q).unwrap(),vec![(0,0)]);
    }
    #[test] fn rejects_bad_data() {
        assert!(matches!(SpatialIndex::build(&[1.0,2.0]),Err(SpatialIndexError::MalformedData)));
        assert!(matches!(SpatialIndex::build(&[f64::NAN,0.0,0.0,1.0,1.0,1.0]),Err(SpatialIndexError::Geometry(GeometryError::NonFiniteCoordinate))));
    }
}
