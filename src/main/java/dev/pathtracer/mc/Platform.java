package dev.pathtracer.mc;

import java.nio.file.Path;
import java.util.ServiceLoader;

/**
 * What the shared code needs from the mod loader. Each loader registers one implementation in META-INF/services.
 * {@code SodiumMixinPlugin} calls this before Minecraft classes may load, so implementations must not reference any.
 */
public interface Platform {
	Platform INSTANCE = ServiceLoader.load(Platform.class, Platform.class.getClassLoader()).findFirst()
			.orElseThrow(() -> new IllegalStateException("No path tracer platform for this mod loader"));

	boolean isModLoaded(String id);

	boolean isDevelopment();

	Path configDir();

	Path gameDir();
}
