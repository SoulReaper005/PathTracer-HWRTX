package dev.pathtracer.mc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PathTracerClient {
	public static final String MOD_ID = "pathtracer";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	public static final boolean SODIUM_LOADED = Platform.INSTANCE.isModLoaded("sodium");

	private PathTracerClient() {}

	public static boolean isBlockedByOtherMods() {
		return Platform.INSTANCE.isModLoaded("iris");
	}
}
