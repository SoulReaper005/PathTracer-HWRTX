package dev.pathtracer.mc.compat.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.config.EDhApiLodShading;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTransparency;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfigValue;
import com.seibel.distanthorizons.api.methods.events.DhApiEventRegister;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderCleanupEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderSetupEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import dev.pathtracer.core.render.LodAccel;
import dev.pathtracer.mc.PathTracerClient;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;

/** Switches Distant Horizons between its own renderer and {@link DhRenderDefinition}. Render thread only. */
final class DhBridge {
	private static final String NAME = "LuxelWave";

	private enum State {
		OWN_RENDERER, SWITCHING, FEEDING,
		/** Refused by Distant Horizons. Turning the setting off and on tries again. */
		REFUSED
	}

	private State state = State.OWN_RENDERER;
	private CloudStatus cloudsBefore;
	private CloudStatus cloudsTakenAway;

	private DhBridge() {}

	static DhBridge create() {
		int major = DhApi.getApiMajorVersion(), minor = DhApi.getApiMinorVersion();
		if (major != 7 || minor < 4) {
			PathTracerClient.LOGGER.warn("[pathtracer] Distant Horizons support needs its API 7.4 or a later 7.x, found {}.{}", major, minor);
			return null;
		}

		DhEmitters.register();
		DhBridge bridge = new DhBridge();
		DhApiEventRegister.on(DhApiBeforeRenderSetupEvent.class, new DhApiBeforeRenderSetupEvent() {
			@Override
			public void beforeSetup(DhApiEventParam<DhApiRenderParam> event) {
				bridge.cloudsBefore = clouds();
			}
		});
		DhApiEventRegister.on(DhApiBeforeRenderCleanupEvent.class, new DhApiBeforeRenderCleanupEvent() {
			@Override
			public void beforeCleanup(DhApiEventParam<DhApiRenderParam> event) {
				if (bridge.cloudsBefore != CloudStatus.OFF && clouds() == CloudStatus.OFF) bridge.cloudsTakenAway = bridge.cloudsBefore;
			}
		});
		return bridge;
	}

	private static CloudStatus clouds() {
		return Minecraft.getInstance().options.cloudStatus().get();
	}

	boolean update(boolean wanted, LodAccel lods) {
		if (DhApi.Delayed.renderProxy == null || DhApi.Delayed.configs == null) return false;

		if (wanted && state == State.OWN_RENDERER && hasRenderer()) {
			start(lods);
		} else if (!wanted && state == State.FEEDING) {
			stop();
		} else if (!wanted && state == State.REFUSED) {
			state = State.OWN_RENDERER;
		}

		// Distant Horizons draws over vanilla clouds and turns them off for that. The path tracer sorts them by depth.
		if (state == State.FEEDING && cloudsTakenAway != null) {
			if (clouds() == CloudStatus.OFF) Minecraft.getInstance().options.cloudStatus().set(cloudsTakenAway);
			cloudsTakenAway = null;
		}

		return state == State.SWITCHING || state == State.FEEDING;
	}

	private static boolean hasRenderer() {
		try {
			return DhApi.Delayed.renderProxy.getRenderingApi() == EDhApiRenderingApi.VULKAN;
		} catch (IllegalStateException notReady) {
			return false;
		}
	}

	private void start(LodAccel lods) {
		state = State.SWITCHING;
		DhQuads.readTextures();
		overrideConfig(true);
		DhApi.Delayed.renderProxy.setRenderDefinitionOverrideAsync(new DhRenderDefinition(lods), NAME).whenComplete((result, error) -> {
			if (error == null && result.success) {
				state = State.FEEDING;
				PathTracerClient.LOGGER.info("[pathtracer] tracing the LODs of Distant Horizons {}", DhApi.getModVersion());
				return;
			}
			state = State.REFUSED;
			overrideConfig(false);
			PathTracerClient.LOGGER.warn("[pathtracer] Distant Horizons kept its own renderer: {}", error == null ? result.message : error);
		});
	}

	private void stop() {
		state = State.SWITCHING;
		overrideConfig(false);
		DhApi.Delayed.renderProxy.clearRenderDefinitionOverrideAsync().whenComplete((result, error) -> {
			state = State.OWN_RENDERER;
			if (error != null) PathTracerClient.LOGGER.warn("[pathtracer] Distant Horizons did not take its renderer back", error);
		});
	}

	/** Best effort after an unexpected error. */
	void abandon() {
		try {
			if (state == State.SWITCHING || state == State.FEEDING) stop();
		} catch (Exception | LinkageError e) {
			PathTracerClient.LOGGER.warn("[pathtracer] could not hand rendering back to Distant Horizons", e);
		}
	}

	/** These are API overrides, so the player's own settings stay as they are and return afterwards. */
	private static void overrideConfig(boolean on) {
		var graphics = DhApi.Delayed.configs.graphics();
		// Shading baked into the colors would add to the traced lighting.
		override(graphics.lodShading(), EDhApiLodShading.DISABLED, on);
		// Rays also reach what is off screen.
		override(graphics.disableFrustumCulling(), true, on);
		// Without it there is no seabed below the water.
		override(graphics.transparency(), EDhApiTransparency.COMPLETE, on);
		// Textured LODs carry only a tint in their colors.
		override(graphics.texture().texturesEnabled(), false, on);
	}

	private static <T> void override(IDhApiConfigValue<T> option, T value, boolean on) {
		boolean done = on ? option.setValue(value, NAME) : option.clearValue();
		if (!done) PathTracerClient.LOGGER.warn("[pathtracer] Distant Horizons did not accept a setting: {}", value);
	}

	int distanceBlocks() {
		return DhApi.Delayed.configs.graphics().chunkRenderDistance().getValue() * 16;
	}
}
