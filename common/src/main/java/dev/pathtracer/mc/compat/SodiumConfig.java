package dev.pathtracer.mc.compat;

import dev.pathtracer.core.render.DlssMode;
import dev.pathtracer.core.render.NgxRayReconstruction;
import dev.pathtracer.mc.Config;
import dev.pathtracer.mc.Config.Denoiser;
import dev.pathtracer.mc.HdrDisplay;
import dev.pathtracer.mc.PathTracer;
import dev.pathtracer.mc.Reflex;
import dev.pathtracer.mc.compat.dh.DistantHorizons;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.ConfigState;
import net.caffeinemc.mods.sodium.api.config.StorageEventHandler;
import net.caffeinemc.mods.sodium.api.config.option.Range;
import net.caffeinemc.mods.sodium.api.config.structure.BooleanOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.EnumOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.IntegerOptionBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.EnumSet;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Sodium replaces the vanilla video settings screen, so its Path Tracing page mirrors the controls of
 * VideoSettingsScreenMixin. Keep the two in step.
 */
public final class SodiumConfig implements ConfigEntryPoint {
	/** The PathTracer setters already write the config file. */
	private static final StorageEventHandler SAVED_BY_SETTER = () -> {};

	@Override
	public void registerConfigLate(ConfigBuilder builder) {
		PathTracer tracer = PathTracer.get();
		Config defaults = new Config();
		boolean nvidiaAvailable = NgxRayReconstruction.requested();

		var hdr = toggle(builder, "hdr", defaults.hdr, tracer::setHdrRequested, tracer::hdrRequested)
				.setTooltip(value -> text(HdrDisplay.available() ? "hdr.tooltip" : "hdr.unavailable"));
		var reflex = choice(builder, "reflex", Reflex.Mode.class, defaults.reflex, tracer::setReflexMode, tracer::reflexMode)
				.setName(Component.literal("NVIDIA Reflex"))
				.setTooltip(value -> text(Reflex.available() ? "reflex.tooltip" : "reflex.unavailable"))
				.setEnabledProvider(state -> Reflex.available(), ConfigState.UPDATE_ON_REBUILD);
		var display = builder.createOptionGroup().addOption(hdr).addOption(reflex);
		if (nvidiaAvailable) {
			display.addOption(toggle(builder, "frame_generation", defaults.frameGeneration,
					tracer::setFrameGeneration, tracer::frameGenerationRequested));
		}

		// Sodium saves a replacement for any loaded value outside the allowed set, so an unavailable NVIDIA
		// denoiser must load as the built-in one or opening the screen would overwrite the config.
		var denoiser = choice(builder, "denoiser", Denoiser.class, nvidiaAvailable ? Denoiser.NVIDIA : Denoiser.BUILTIN,
				tracer::setDenoiser, () -> {
					Denoiser mode = tracer.denoiser();
					return !nvidiaAvailable && mode == Denoiser.NVIDIA ? Denoiser.BUILTIN : mode;
				})
				.setAllowedValues(nvidiaAvailable ? EnumSet.allOf(Denoiser.class) : EnumSet.of(Denoiser.OFF, Denoiser.BUILTIN));
		var reconstruction = builder.createOptionGroup().addOption(denoiser);
		if (nvidiaAvailable) {
			reconstruction.addOption(choice(builder, "dlss", DlssMode.class, PathTracer.defaultDlssMode(), tracer::setDlssMode, tracer::dlssMode)
					.setName(Component.literal("DLSS")));
		}
		reconstruction.addOption(toggle(builder, "half_res_rr_gi", defaults.halfResRrGi,
				tracer::setHalfResRrGi, tracer::halfResRrGiEnabled));

		// Sodium sliders step linearly, so the 1, 2 and 4 ray choices are held as powers of two.
		var rays = slider(builder, "diffuse_rays", 0, 2, exponent(defaults.diffuseRays),
				value -> tracer.setDiffuseRays(1 << value), () -> exponent(tracer.diffuseRays()))
				.setValueFormatter(value -> Component.literal(Integer.toString(1 << value)));
		var bounces = slider(builder, "diffuse_bounces", 1, 3, defaults.diffuseBounces,
				tracer::setDiffuseBounces, tracer::diffuseBounces)
				.setValueFormatter(value -> Component.literal(Integer.toString(value)));
		var lighting = builder.createOptionGroup()
				.addOption(toggle(builder, "diffuse_gi", defaults.diffuseGi, tracer::setDiffuseGi, tracer::diffuseGiEnabled))
				.addOption(toggle(builder, "reflections", defaults.specularGi, tracer::setSpecularGi, tracer::specularGiEnabled))
				.addOption(rays)
				.addOption(bounces);
		if (DistantHorizons.INSTALLED) {
			lighting.addOption(toggle(builder, "distant_horizons", defaults.distantHorizons,
					tracer::setDistantHorizons, tracer::distantHorizonsEnabled));
		}

		builder.registerOwnModOptions().addPage(builder.createOptionPage()
				.setName(text("graphics"))
				.addOptionGroup(display)
				.addOptionGroup(reconstruction)
				.addOptionGroup(lighting));
	}

	private static BooleanOptionBuilder toggle(ConfigBuilder builder, String key, boolean fallback,
			Consumer<Boolean> setter, Supplier<Boolean> getter) {
		return builder.createBooleanOption(id(key))
				.setName(text(key))
				.setTooltip(text(key + ".tooltip"))
				.setStorageHandler(SAVED_BY_SETTER)
				.setDefaultValue(fallback)
				.setBinding(setter, getter);
	}

	private static <E extends Enum<E>> EnumOptionBuilder<E> choice(ConfigBuilder builder, String key, Class<E> type,
			E fallback, Consumer<E> setter, Supplier<E> getter) {
		return builder.createEnumOption(id(key), type)
				.setName(text(key))
				.setTooltip(text(key + ".tooltip"))
				.setElementNameProvider(value -> text(key + "." + value.name().toLowerCase(Locale.ROOT)))
				.setStorageHandler(SAVED_BY_SETTER)
				.setDefaultValue(fallback)
				.setBinding(setter, getter);
	}

	private static IntegerOptionBuilder slider(ConfigBuilder builder, String key, int min, int max, int fallback,
			Consumer<Integer> setter, Supplier<Integer> getter) {
		return builder.createIntegerOption(id(key))
				.setName(text(key))
				.setTooltip(text(key + ".tooltip"))
				.setRange(new Range(min, max, 1))
				.setStorageHandler(SAVED_BY_SETTER)
				.setDefaultValue(fallback)
				.setBinding(setter, getter);
	}

	private static int exponent(int rays) {
		return Integer.numberOfTrailingZeros(rays);
	}

	private static Component text(String key) {
		return Component.translatable("pathtracer." + key);
	}

	private static Identifier id(String key) {
		return Identifier.fromNamespaceAndPath("pathtracer", key);
	}
}
