//! Pure, allocation-light geometry primitives for immutable server snapshots.

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Vec3 {
    pub x: f64,
    pub y: f64,
    pub z: f64,
}

impl Vec3 {
    pub const fn new(x: f64, y: f64, z: f64) -> Self { Self { x, y, z } }

    pub fn is_finite(self) -> bool {
        self.x.is_finite() && self.y.is_finite() && self.z.is_finite()
    }

    pub fn length_squared(self) -> f64 { self.x * self.x + self.y * self.y + self.z * self.z }

    pub fn distance_squared(self, other: Self) -> f64 {
        let dx = self.x - other.x;
        let dy = self.y - other.y;
        let dz = self.z - other.z;
        dx * dx + dy * dy + dz * dz
    }

    pub fn normalized(self) -> Option<Self> {
        let length_squared = self.length_squared();
        if !self.is_finite() || !length_squared.is_finite() || length_squared <= f64::EPSILON {
            return None;
        }
        let inverse_length = length_squared.sqrt().recip();
        Some(Self::new(self.x * inverse_length, self.y * inverse_length, self.z * inverse_length))
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Aabb {
    pub min: Vec3,
    pub max: Vec3,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum GeometryError {
    NonFiniteCoordinate,
    InvertedBounds,
    OutputTooSmall,
}

impl Aabb {
    pub fn try_new(min: Vec3, max: Vec3) -> Result<Self, GeometryError> {
        if !min.is_finite() || !max.is_finite() {
            return Err(GeometryError::NonFiniteCoordinate);
        }
        if min.x > max.x || min.y > max.y || min.z > max.z {
            return Err(GeometryError::InvertedBounds);
        }
        Ok(Self { min, max })
    }

    /// Uses strict overlap, matching the usual AABB intersection convention:
    /// touching faces, edges, or corners alone do not intersect.
    pub fn intersects(self, other: Self) -> bool {
        self.max.x > other.min.x && self.min.x < other.max.x
            && self.max.y > other.min.y && self.min.y < other.max.y
            && self.max.z > other.min.z && self.min.z < other.max.z
    }

    pub fn contains(self, point: Vec3) -> bool {
        point.x >= self.min.x && point.x <= self.max.x
            && point.y >= self.min.y && point.y <= self.max.y
            && point.z >= self.min.z && point.z <= self.max.z
    }
}

/// Tests a packed batch of AABBs against one query box. Each input box is
/// six doubles in minX,minY,minZ,maxX,maxY,maxZ order. The caller owns the
/// snapshot and applies any resulting game-state changes on the server thread.
pub fn batch_intersections(query: Aabb, packed_boxes: &[f64], output: &mut [bool]) -> Result<usize, GeometryError> {
    batch_intersections_impl(query, packed_boxes, output)
}

/// JNI-friendly variant: writes the JVM boolean representation directly and
/// avoids an intermediate Vec<bool> plus a second conversion allocation.
pub fn batch_intersections_bytes(query: Aabb, packed_boxes: &[f64], output: &mut [u8]) -> Result<usize, GeometryError> {
    batch_intersections_impl(query, packed_boxes, output)
}

fn batch_intersections_impl<T: From<bool> + Copy>(
    query: Aabb,
    packed_boxes: &[f64],
    output: &mut [T],
) -> Result<usize, GeometryError> {
    if packed_boxes.len() % 6 != 0 || output.len() < packed_boxes.len() / 6 {
        return Err(GeometryError::OutputTooSmall);
    }

    let count = packed_boxes.len() / 6;
    let mut intersections = 0;
    for index in 0..count {
        let offset = index * 6;
        let min = Vec3::new(packed_boxes[offset], packed_boxes[offset + 1], packed_boxes[offset + 2]);
        let max = Vec3::new(packed_boxes[offset + 3], packed_boxes[offset + 4], packed_boxes[offset + 5]);
        let candidate = Aabb::try_new(min, max)?;
        let intersects = query.intersects(candidate);
        output[index] = T::from(intersects);
        intersections += usize::from(intersects);
    }
    Ok(intersections)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn unit_box() -> Aabb {
        Aabb::try_new(Vec3::new(0.0, 0.0, 0.0), Vec3::new(1.0, 1.0, 1.0)).unwrap()
    }

    #[test]
    fn squared_distance_avoids_square_root() {
        assert_eq!(Vec3::new(1.0, 2.0, 3.0).distance_squared(Vec3::new(4.0, 6.0, 3.0)), 25.0);
    }

    #[test]
    fn normalization_handles_zero_and_non_finite_vectors() {
        assert_eq!(Vec3::new(0.0, 0.0, 0.0).normalized(), None);
        assert_eq!(Vec3::new(f64::NAN, 0.0, 0.0).normalized(), None);
        let normalized = Vec3::new(0.0, 3.0, 4.0).normalized().unwrap();
        assert!((normalized.y - 0.6).abs() < 1.0e-12);
        assert!((normalized.z - 0.8).abs() < 1.0e-12);
    }

    #[test]
    fn touching_faces_are_not_intersections() {
        let a = unit_box();
        let b = Aabb::try_new(Vec3::new(1.0, 0.0, 0.0), Vec3::new(2.0, 1.0, 1.0)).unwrap();
        assert!(!a.intersects(b));
    }

    #[test]
    fn batch_intersections_preserve_input_order() {
        let query = unit_box();
        let boxes = [
            0.5, 0.5, 0.5, 1.5, 1.5, 1.5,
            1.0, 0.0, 0.0, 2.0, 1.0, 1.0,
            -2.0, -2.0, -2.0, -1.0, -1.0, -1.0,
        ];
        let mut output = [false; 3];
        assert_eq!(batch_intersections(query, &boxes, &mut output), Ok(1));
        assert_eq!(output, [true, false, false]);
    }

    #[test]
    fn byte_output_matches_boolean_output() {
        let query = unit_box();
        let boxes = [
            0.5, 0.5, 0.5, 1.5, 1.5, 1.5,
            1.0, 0.0, 0.0, 2.0, 1.0, 1.0,
            -2.0, -2.0, -2.0, -1.0, -1.0, -1.0,
        ];
        let mut bool_output = [false; 3];
        let mut byte_output = [0_u8; 3];
        let bool_count = batch_intersections(query, &boxes, &mut bool_output).unwrap();
        let byte_count = batch_intersections_bytes(query, &boxes, &mut byte_output).unwrap();
        assert_eq!(bool_count, byte_count);
        assert_eq!(byte_output, bool_output.map(u8::from));
    }

    #[test]
    fn rejects_inverted_and_non_finite_boxes() {
        assert_eq!(Aabb::try_new(Vec3::new(2.0, 0.0, 0.0), Vec3::new(1.0, 1.0, 1.0)), Err(GeometryError::InvertedBounds));
        assert_eq!(Aabb::try_new(Vec3::new(f64::INFINITY, 0.0, 0.0), Vec3::new(1.0, 1.0, 1.0)), Err(GeometryError::NonFiniteCoordinate));
    }
}
