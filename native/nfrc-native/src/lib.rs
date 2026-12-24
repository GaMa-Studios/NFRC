use jni::objects::{JBooleanArray, JClass, JDoubleArray};
use jni::sys::{jboolean, jint};
use jni::JNIEnv;

pub mod geometry;

const NFRC_NATIVE_ABI_VERSION: jint = 1;

/// Returns the native bridge ABI version without transferring game state.
#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_NativeBridge_nativeAbiVersion(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    NFRC_NATIVE_ABI_VERSION
}

/// Batch AABB test. Inputs are packed as six doubles per box and one six-double query.
/// Returns the intersection count, or -1 with a pending Java exception for invalid input.
#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_NativeGeometry_nativeAabbIntersections(
    mut env: JNIEnv,
    _class: JClass,
    boxes: JDoubleArray,
    query: JDoubleArray,
    mut output: JBooleanArray,
) -> jint {
    let boxes_len = match env.get_array_length(&boxes) {
        Ok(value) => value as usize,
        Err(_) => return -1,
    };
    let query_len = match env.get_array_length(&query) {
        Ok(value) => value as usize,
        Err(_) => return -1,
    };
    let output_len = match env.get_array_length(&output) {
        Ok(value) => value as usize,
        Err(_) => return -1,
    };

    if boxes_len % 6 != 0 || query_len != 6 || output_len < boxes_len / 6 {
        let _ = env.throw_new("java/lang/IllegalArgumentException", "Expected packed AABBs, a six-value query, and sufficient output capacity");
        return -1;
    }

    let mut packed_boxes = vec![0.0f64; boxes_len];
    let mut packed_query = [0.0f64; 6];
    if env.get_double_array_region(&boxes, 0, &mut packed_boxes).is_err()
        || env.get_double_array_region(&query, 0, &mut packed_query).is_err() {
        return -1;
    }

    let query_box = match geometry::Aabb::try_new(
        geometry::Vec3::new(packed_query[0], packed_query[1], packed_query[2]),
        geometry::Vec3::new(packed_query[3], packed_query[4], packed_query[5]),
    ) {
        Ok(value) => value,
        Err(_) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", "Query AABB coordinates must be finite and ordered");
            return -1;
        }
    };

    let mut flags = vec![0 as jboolean; boxes_len / 6];
    let count = match geometry::batch_intersections(query_box, &packed_boxes, &mut flags.iter_mut().map(|v| *v != 0).collect::<Vec<_>>()) {
        Ok(value) => value,
        Err(_) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", "Candidate AABB coordinates must be finite and ordered");
            return -1;
        }
    };
    // Recompute the compact flags without allocating any game objects.
    for index in 0..flags.len() {
        let offset = index * 6;
        let min = geometry::Vec3::new(packed_boxes[offset], packed_boxes[offset + 1], packed_boxes[offset + 2]);
        let max = geometry::Vec3::new(packed_boxes[offset + 3], packed_boxes[offset + 4], packed_boxes[offset + 5]);
        let candidate = match geometry::Aabb::try_new(min, max) {
            Ok(value) => value,
            Err(_) => {
                let _ = env.throw_new("java/lang/IllegalArgumentException", "Candidate AABB coordinates must be finite and ordered");
                return -1;
            }
        };
        flags[index] = if query_box.intersects(candidate) { 1 } else { 0 };
    }
    if env.set_boolean_array_region(&mut output, 0, &flags).is_err() {
        return -1;
    }
    count as jint
}

#[cfg(test)]
mod tests {
    use super::NFRC_NATIVE_ABI_VERSION;

    #[test]
    fn abi_version_is_positive() {
        assert!(NFRC_NATIVE_ABI_VERSION > 0);
    }
}
