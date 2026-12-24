use jni::objects::JClass;
use jni::sys::jint;
use jni::JNIEnv;

const NFRC_NATIVE_ABI_VERSION: jint = 1;

/// Returns the native bridge ABI version without transferring game state.
#[no_mangle]
pub extern "system" fn Java_gama_studios_nfrc_nativebridge_NativeBridge_nativeAbiVersion(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    NFRC_NATIVE_ABI_VERSION
}

#[cfg(test)]
mod tests {
    use super::NFRC_NATIVE_ABI_VERSION;

    #[test]
    fn abi_version_is_positive() {
        assert!(NFRC_NATIVE_ABI_VERSION > 0);
    }
}
