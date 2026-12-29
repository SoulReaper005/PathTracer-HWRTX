package dev.pathtracer.neoforge;

import dev.pathtracer.mc.Platform;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;

import java.nio.file.Path;

public final class NeoForgePlatform implements Platform {
	@Override
	public boolean isModLoaded(String id) {
		// ModList does not exist yet when Mixins ask.
		return FMLLoader.getCurrent().getLoadingModList().getModFileById(id) != null;
	}

	@Override
	public boolean isDevelopment() {
		return !FMLLoader.getCurrent().isProduction();
	}

	@Override
	public Path configDir() {
		return FMLPaths.CONFIGDIR.get();
	}

	@Override
	public Path gameDir() {
		return FMLPaths.GAMEDIR.get();
	}
}
