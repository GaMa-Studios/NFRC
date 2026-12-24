package gama.studios.nfrc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import gama.studios.nfrc.nativebridge.NativeBridge;
import net.neoforged.fml.common.Mod;

@Mod(NFRC.MOD_ID)
public final class NFRC {
    public static final String MOD_ID = "nfrc";
    public static final Logger LOGGER = LoggerFactory.getLogger("NFRC");

    public NFRC() {
        NativeBridge.initialize(LOGGER);
        LOGGER.info("NFRC initialized. Native execution available: {}", NativeBridge.isAvailable());
    }
}
