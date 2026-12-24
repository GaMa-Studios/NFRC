package gama.studios.nfrc.nativebridge;

import org.slf4j.LoggerFactory;

/**
 * Process-level smoke test for the JNI bridge.
 *
 * Run in a fresh JVM because the native library path and loaded-library state
 * are fixed for the lifetime of a class loader/JVM.
 */
public final class NativeBridgeSmokeTest {
    private NativeBridgeSmokeTest() {
    }

    public static void main(String[] args) {
        boolean expectedAvailable = Boolean.getBoolean("nfrc.test.expect-native");

        NativeBridge.initialize(LoggerFactory.getLogger("NFRC-JNI-SmokeTest"));

        boolean actualAvailable = NativeBridge.isAvailable();
        if (actualAvailable != expectedAvailable) {
            throw new AssertionError(
                    "Expected native availability to be " + expectedAvailable
                            + " but was " + actualAvailable
            );
        }

        testBatchGeometryBridge();
        System.out.println("NFRC JNI smoke test passed; native available=" + actualAvailable);
    }
}
