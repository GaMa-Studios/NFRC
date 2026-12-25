use jni::objects::{JClass,JDoubleArray,JLongArray};
use jni::sys::{jdouble,jint,jlong,jlongArray};
use jni::JNIEnv;
use std::cell::RefCell;
pub mod geometry;
pub mod spatial_index;
const ABI:jint=1;
const MAX_RETAINED:usize=65_536;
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
  s.boxes.resize(n,0.0);s.flags.resize(n/6,0);
  if env.get_double_array_region(&boxes,0,&mut s.boxes).is_err(){return -1;}
  let count=match geometry::batch_intersections_bytes(q,&s.boxes,&mut s.flags){Ok(v)=>v,Err(_)=>{let _=env.throw_new("java/lang/IllegalArgumentException","Invalid candidate AABB");return -1;}};
  if env.set_boolean_array_region(&mut output,0,&s.flags).is_err(){return -1;}count as jint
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

#[cfg(test)]mod tests{#[test]fn abi_version_is_positive(){assert!(super::ABI>0);}}
