use jni::objects::{JBooleanArray, JClass, JDoubleArray};
use jni::sys::{jboolean, jint};
use jni::JNIEnv;
use std::cell::RefCell;

pub mod geometry;

const NFRC_NATIVE_ABI_VERSION: jint = 1;
const MAX_RETAINED_SCRATCH_BOXES: usize = 65_536;

#[derive(Default)]
struct NativeScratch {
    packed_boxes: Vec<f64>,
    flags: Vec<jboolean>,
}

thread_local! {
    /// Reuses transfer buffers per calling thread. Retained capacity is bounded:
    /// larger one-off batches use temporary buffers and release them on return.
    static NATIVE_SCRATCH: RefCell<NativeScratch> = RefCell::new(NativeScratch::default());
}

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

    if boxes_len / 6 > MAX_RETAINED_SCRATCH_BOXES {
        let mut packed_boxes = Vec::with_capacity(boxes_len);
        let mut flags = Vec::with_capacity(boxes_len / 6);
        return execute_aabb_batch(&mut env, &boxes, &query, &mut output, boxes_len, &mut packed_boxes, &mut flags);
    }

    NATIVE_SCRATCH.with(|scratch_cell| {
        let Ok(mut scratch) = scratch_cell.try_borrow_mut() else {
            let _ = env.throw_new("java/lang/IllegalStateException", "Reentrant NFRC native geometry call on the same thread");
            return -1;
        };
        let NativeScratch { packed_boxes, flags } = &mut *scratch;
        execute_aabb_batch(
            &mut env,
            &boxes,
            &query,
            &mut output,
            boxes_len,
            packed_boxes,
            flags,
        )
    })
}

fn execute_aabb_batch(
    env: &mut JNIEnv,
    boxes: &JDoubleArray,
    query: &JDoubleArray,
    output: &mut JBooleanArray,
    boxes_len: usize,
    packed_boxes: &mut Vec<f64>,
    flags: &mut Vec<jboolean>,
) -> jint {
    packed_boxes.resize(boxes_len, 0.0);
    flags.resize(boxes_len / 6, 0);
    let mut packed_query = [0.0f64; 6];
    if env.get_double_array_region(boxes, 0, packed_boxes).is_err()
        || env.get_double_array_region(query, 0, &mut packed_query).is_err() {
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

    let count = match geometry::batch_intersections_bytes(query_box, packed_boxes, flags) {
        Ok(value) => value,
        Err(_) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", "Candidate AABB coordinates must be finite and ordered");
            return -1;
        }
    };
    if env.set_boolean_array_region(output, 0, flags).is_err() {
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
