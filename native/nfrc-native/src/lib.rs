use jni::objects::{JClass,JDoubleArray,JLongArray};
use jni::sys::{jdouble,jint,jlong,jlongArray,jboolean,JNI_FALSE,JNI_TRUE};
use jni::JNIEnv;
use std::cell::RefCell;
pub mod geometry;
pub mod spatial_index;
pub mod dynamic_spatial_index;
mod spatial_registry;
const ABI:jint=1;
#[derive(Default)] struct Scratch{boxes:Vec<f64>,flags:Vec<jni::sys::jboolean>}
thread_local!{static SCRATCH:RefCell<Scratch>=RefCell::new(Scratch::default());}
#[no_mangle] pub extern "system" fn Java_gama_studios_nfrc_nativebridge_NativeBridge_nativeAbiVersion(_:JNIEnv,_:JClass)->jint{ABI}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_NativeGeometry_nativeAabbIntersections(
 mut env:JNIEnv,_:JClass,boxes:JDoubleArray,x0:jdouble,y0:jdouble,z0:jdouble,x1:jdouble,y1:jdouble,z1:jdouble,mut output:jni::objects::JBooleanArray
)->jint{
 let n=match env.get_array_length(&boxes){Ok(v)=>v as usize,Err(_)=>return -1};
 let out=match env.get_array_length(&output){Ok(v)=>v as usize,Err(_)=>return -1};
 if n%6!=0||out<n/6{let _=env.throw_new("java/lang/IllegalArgumentException","Invalid packed AABB arrays");return -1;}
 let q=match geometry::Aabb::try_new(geometry::Vec3::new(x0,y0,z0),geometry::Vec3::new(x1,y1,z1)){Ok(v)=>v,Err(_)=>{let _=env.throw_new("java/lang/IllegalArgumentException","Invalid query AABB");return -1;}};
 SCRATCH.with(|c|{
  let Ok(mut s)=c.try_borrow_mut() else{let _=env.throw_new("java/lang/IllegalStateException","Reentrant native geometry call");return -1;};
  let Scratch { boxes: packed, flags } = &mut *s;
  packed.resize(n,0.0); flags.resize(n/6,0);
  if env.get_double_array_region(&boxes,0,packed).is_err(){return -1;}
  let count=match geometry::batch_intersections_bytes(q,packed,flags){Ok(v)=>v,Err(_)=>{let _=env.throw_new("java/lang/IllegalArgumentException","Invalid candidate AABB");return -1;}};
  if env.set_boolean_array_region(&mut output,0,flags).is_err(){return -1;}count as jint
 })
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_SpatialIndexSnapshot_nativeBuildAndQuery(
 mut env:JNIEnv,_:JClass,bounds:JDoubleArray,queries:JDoubleArray
)->jlongArray{
 let n=match env.get_array_length(&bounds){Ok(v)=>v as usize,Err(_)=>return std::ptr::null_mut()};
 let m=match env.get_array_length(&queries){Ok(v)=>v as usize,Err(_)=>return std::ptr::null_mut()};
 if n%6!=0||m%6!=0{let _=env.throw_new("java/lang/IllegalArgumentException","Arrays must contain packed AABBs");return std::ptr::null_mut();}
 let mut b=vec![0.0;n];let mut q=vec![0.0;m];
 if env.get_double_array_region(&bounds,0,&mut b).is_err()||env.get_double_array_region(&queries,0,&mut q).is_err(){return std::ptr::null_mut();}
 let index=match spatial_index::SpatialIndex::build(&b){Ok(v)=>v,Err(_)=>{let _=env.throw_new("java/lang/IllegalArgumentException","Invalid spatial snapshot");return std::ptr::null_mut();}};
 let pairs=match index.query_batch(&q){Ok(v)=>v,Err(_)=>{let _=env.throw_new("java/lang/IllegalArgumentException","Invalid spatial query");return std::ptr::null_mut();}};
 let encoded:Vec<jlong>=pairs.into_iter().map(|(qi,ei)|(((qi as u64)<<32)|ei as u64) as jlong).collect();
 let array:JLongArray=match env.new_long_array(encoded.len() as jint){Ok(v)=>v,Err(_)=>return std::ptr::null_mut()};
 if env.set_long_array_region(&array,0,&encoded).is_err(){return std::ptr::null_mut();}
 array.into_raw()
}

fn read_aabbs(env: &mut JNIEnv, values: &JDoubleArray, label: &str) -> Result<Vec<f64>, ()> {
    let len = env.get_array_length(values).map_err(|_| ())? as usize;
    if len % 6 != 0 {
        let _ = env.throw_new("java/lang/IllegalArgumentException", format!("{label} must contain packed AABBs"));
        return Err(());
    }
    let mut data = vec![0.0; len];
    env.get_double_array_region(values, 0, &mut data).map_err(|_| ())?;
    Ok(data)
}

fn throw_registry_error(env: &mut JNIEnv, error: spatial_registry::RegistryError) {
    let (class, message) = match error {
        spatial_registry::RegistryError::InvalidHandle =>
            ("java/lang/IllegalStateException", "Unknown or closed native spatial-index handle"),
        spatial_registry::RegistryError::HandleSpaceExhausted =>
            ("java/lang/IllegalStateException", "Native spatial-index handle space exhausted"),
        spatial_registry::RegistryError::Poisoned =>
            ("java/lang/IllegalStateException", "Native spatial-index registry is unavailable"),
        spatial_registry::RegistryError::Index =>
            ("java/lang/IllegalArgumentException", "Invalid spatial-index AABB data"),
    };
    let _ = env.throw_new(class, message);
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_PersistentSpatialIndex_nativeCreate(
    mut env: JNIEnv, _class: JClass, bounds: JDoubleArray
) -> jlong {
    let data = match read_aabbs(&mut env, &bounds, "Snapshot") { Ok(v) => v, Err(_) => return 0 };
    match spatial_registry::create(&data) {
        Ok(handle) => handle as jlong,
        Err(error) => { throw_registry_error(&mut env, error); 0 }
    }
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_PersistentSpatialIndex_nativeReplace(
    mut env: JNIEnv, _class: JClass, handle: jlong, bounds: JDoubleArray
) -> jboolean {
    if handle <= 0 {
        let _ = env.throw_new("java/lang/IllegalStateException", "Invalid native spatial-index handle");
        return JNI_FALSE;
    }
    let data = match read_aabbs(&mut env, &bounds, "Replacement snapshot") { Ok(v) => v, Err(_) => return JNI_FALSE };
    match spatial_registry::replace(handle as u64, &data) {
        Ok(()) => JNI_TRUE,
        Err(error) => { throw_registry_error(&mut env, error); JNI_FALSE }
    }
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_PersistentSpatialIndex_nativeQuery(
    mut env: JNIEnv, _class: JClass, handle: jlong, queries: JDoubleArray
) -> jlongArray {
    if handle <= 0 {
        let _ = env.throw_new("java/lang/IllegalStateException", "Invalid native spatial-index handle");
        return std::ptr::null_mut();
    }
    let data = match read_aabbs(&mut env, &queries, "Query batch") { Ok(v) => v, Err(_) => return std::ptr::null_mut() };
    let pairs = match spatial_registry::query(handle as u64, &data) {
        Ok(v) => v,
        Err(error) => { throw_registry_error(&mut env, error); return std::ptr::null_mut(); }
    };
    let encoded: Vec<jlong> = pairs.into_iter()
        .map(|(query, entry)| (((query as u64) << 32) | entry as u64) as jlong)
        .collect();
    let array = match env.new_long_array(encoded.len() as jint) {
        Ok(v) => v,
        Err(_) => return std::ptr::null_mut(),
    };
    if env.set_long_array_region(&array, 0, &encoded).is_err() { return std::ptr::null_mut(); }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_PersistentSpatialIndex_nativeDestroy(
    mut env: JNIEnv, _class: JClass, handle: jlong
) -> jboolean {
    if handle <= 0 {
        let _ = env.throw_new("java/lang/IllegalStateException", "Invalid native spatial-index handle");
        return JNI_FALSE;
    }
    match spatial_registry::destroy(handle as u64) {
        Ok(_) => JNI_TRUE,
        Err(error) => { throw_registry_error(&mut env, error); JNI_FALSE }
    }
}

#[cfg(test)]mod tests{#[test]fn abi_version_is_positive(){assert!(super::ABI>0);}}

mod dynamic_spatial_registry;

fn throw_dynamic_error(env: &mut JNIEnv, error: dynamic_spatial_registry::Error) {
    let (class, message) = match error {
        dynamic_spatial_registry::Error::InvalidHandle => ("java/lang/IllegalStateException", "Unknown incremental spatial-index handle"),
        dynamic_spatial_registry::Error::Exhausted => ("java/lang/IllegalStateException", "Incremental spatial-index handle space exhausted"),
        dynamic_spatial_registry::Error::Poisoned => ("java/lang/IllegalStateException", "Incremental spatial-index registry is unavailable"),
        dynamic_spatial_registry::Error::Index(_) => ("java/lang/IllegalArgumentException", "Invalid incremental spatial-index data"),
    };
    let _ = env.throw_new(class, message);
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_IncrementalSpatialIndex_nativeCreate(
    mut env: JNIEnv, _class: JClass
) -> jlong {
    match dynamic_spatial_registry::create() {
        Ok(handle) => handle as jlong,
        Err(error) => { throw_dynamic_error(&mut env, error); 0 }
    }
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_IncrementalSpatialIndex_nativeUpsert(
    mut env: JNIEnv, _class: JClass, handle: jlong, keys: JLongArray, bounds: JDoubleArray
) {
    if handle <= 0 { let _ = env.throw_new("java/lang/IllegalStateException", "Invalid incremental index handle"); return; }
    let key_len = match env.get_array_length(&keys) { Ok(v) => v as usize, Err(_) => return };
    let mut raw_keys = vec![0 as jlong; key_len];
    if env.get_long_array_region(&keys, 0, &mut raw_keys).is_err() { return; }
    let data = match read_aabbs(&mut env, &bounds, "Incremental upsert") { Ok(v) => v, Err(_) => return };
    let stable_keys: Vec<u64> = raw_keys.into_iter().map(|v| v as u64).collect();
    if let Err(error) = dynamic_spatial_registry::upsert(handle as u64, &stable_keys, &data) {
        throw_dynamic_error(&mut env, error);
    }
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_IncrementalSpatialIndex_nativeApply(
    mut env: JNIEnv, _class: JClass, handle: jlong,
    keys: JLongArray, bounds: JDoubleArray, removals: JLongArray
) -> jint {
    if handle <= 0 {
        let _ = env.throw_new("java/lang/IllegalStateException", "Invalid incremental index handle");
        return -1;
    }
    let key_len = match env.get_array_length(&keys) { Ok(v) => v as usize, Err(_) => return -1 };
    let mut raw_keys = vec![0 as jlong; key_len];
    if env.get_long_array_region(&keys, 0, &mut raw_keys).is_err() { return -1; }
    let data = match read_aabbs(&mut env, &bounds, "Incremental apply upserts") {
        Ok(v) => v, Err(_) => return -1
    };
    let remove_len = match env.get_array_length(&removals) { Ok(v) => v as usize, Err(_) => return -1 };
    let mut raw_removals = vec![0 as jlong; remove_len];
    if env.get_long_array_region(&removals, 0, &mut raw_removals).is_err() { return -1; }
    let stable_keys: Vec<u64> = raw_keys.into_iter().map(|v| v as u64).collect();
    let stable_removals: Vec<u64> = raw_removals.into_iter().map(|v| v as u64).collect();
    match dynamic_spatial_registry::apply(handle as u64, &stable_keys, &data, &stable_removals) {
        Ok(count) => count.min(jint::MAX as usize) as jint,
        Err(error) => { throw_dynamic_error(&mut env, error); -1 }
    }
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_IncrementalSpatialIndex_nativeRemove(
    mut env: JNIEnv, _class: JClass, handle: jlong, keys: JLongArray
) -> jint {
    if handle <= 0 { let _ = env.throw_new("java/lang/IllegalStateException", "Invalid incremental index handle"); return -1; }
    let len = match env.get_array_length(&keys) { Ok(v) => v as usize, Err(_) => return -1 };
    let mut raw = vec![0 as jlong; len];
    if env.get_long_array_region(&keys, 0, &mut raw).is_err() { return -1; }
    let stable: Vec<u64> = raw.into_iter().map(|v| v as u64).collect();
    match dynamic_spatial_registry::remove(handle as u64, &stable) {
        Ok(count) => count.min(jint::MAX as usize) as jint,
        Err(error) => { throw_dynamic_error(&mut env, error); -1 }
    }
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_IncrementalSpatialIndex_nativeQuery(
    mut env: JNIEnv, _class: JClass, handle: jlong, queries: JDoubleArray
) -> jlongArray {
    if handle <= 0 { let _ = env.throw_new("java/lang/IllegalStateException", "Invalid incremental index handle"); return std::ptr::null_mut(); }
    let data = match read_aabbs(&mut env, &queries, "Incremental query") { Ok(v) => v, Err(_) => return std::ptr::null_mut() };
    let pairs = match dynamic_spatial_registry::query(handle as u64, &data) {
        Ok(v) => v,
        Err(error) => { throw_dynamic_error(&mut env, error); return std::ptr::null_mut(); }
    };
    let mut encoded = Vec::with_capacity(pairs.len() * 2);
    for (query, key) in pairs { encoded.push(query as jlong); encoded.push(key as jlong); }
    let array = match env.new_long_array(encoded.len() as jint) { Ok(v) => v, Err(_) => return std::ptr::null_mut() };
    if env.set_long_array_region(&array, 0, &encoded).is_err() { return std::ptr::null_mut(); }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_IncrementalSpatialIndex_nativeDestroy(
    mut env: JNIEnv, _class: JClass, handle: jlong
) {
    if handle <= 0 { let _ = env.throw_new("java/lang/IllegalStateException", "Invalid incremental index handle"); return; }
    if let Err(error) = dynamic_spatial_registry::destroy(handle as u64) { throw_dynamic_error(&mut env, error); }
}
