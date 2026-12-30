package dev.pathtracer.mc.compat.dh;

import dev.pathtracer.core.render.LodAccel;
import dev.pathtracer.mc.PathTracerClient;
import dev.pathtracer.mc.Platform;

/**
 * Entry point to the optional Distant Horizons support. This class loads without that mod. The other classes in this
 * package need its API, so only this one may be used from outside. If anything goes wrong, Distant Horizons keeps its
 * own renderer and there are no LODs in the path tracer.
 */
public final class DistantHorizons {
	public static final boolean INSTALLED = Platform.INSTANCE.isModLoaded("distanthorizons");

	private static DhBridge bridge;
	private static boolean failed;

	private DistantHorizons() {}

	/**
	 * Call before the first world loads. Starts watching for the block states that Distant Horizons wraps, once each, and
	 * for the changes that it makes to vanilla options on its first frame.
	 */
	public static void attach() {
		if (!INSTALLED || failed || bridge != null) return;
		try {
			bridge = DhBridge.create();
			if (bridge == null) failed = true;
		} catch (Exception | LinkageError e) {
			fail(e);
		}
	}

	/** Call every frame. Returns whether Distant Horizons may be delivering its LODs to the given store. */
	public static boolean update(boolean wanted, LodAccel lods) {
		attach();
		if (failed || bridge == null) return false;
		try {
			return bridge.update(wanted, lods);
		} catch (Exception | LinkageError e) {
			fail(e);
			return false;
		}
	}

	public static int distanceBlocks() {
		return failed || bridge == null ? 0 : bridge.distanceBlocks();
	}

	private static void fail(Throwable e) {
		failed = true;
		PathTracerClient.LOGGER.warn("[pathtracer] Distant Horizons support is off, its API did not work as expected", e);
		if (bridge != null) bridge.abandon();
	}
}
