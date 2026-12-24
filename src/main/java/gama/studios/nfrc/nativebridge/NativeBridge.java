package gama.studios.nfrc.nativebridge;

import org.slf4j.Logger;

public final class NativeBridge {
    private static final int EXPECTED_ABI_VERSION = 1;
    private static volatile boolean available;

    private NativeBridge() {}

    public static void initialize(Logger logger) {
        if (Boolean.getBoolean("nfrc.native.disable")) {
            logger.info("NFRC native bridge disabled by system property; using compatibility mode.");
            return;
        }
        try {
            System.loadLibrary("nfrc_native");
            int actualAbiVersion = nativeAbiVersion();
            if (actualAbiVersion != EXPECTED_ABI_VERSION) {
                logger.error("NFRC native ABI mismatch: expected {}, received {}. Using compatibility mode.",
                        EXPECTED_ABI_VERSION, actualAbiVersion);
                return;
            }
            available = true;
            logger.info("NFRC native library loaded (ABI {}).", actualAbiVersion);
        } catch (LinkageError error) {
            logger.warn("NFRC native library unavailable; using compatibility mode: {}", error.toString());
        } catch (SecurityException error) {
            logger.warn("NFRC native library could not be loaded; using compatibility mode: {}", error.toString());
        }
    }

    public static boolean isAvailable() { return available; }

    private static native int nativeAbiVersion();
}
