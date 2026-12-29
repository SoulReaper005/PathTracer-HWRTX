package dev.pathtracer.mc.pack;

import dev.pathtracer.core.render.TraceLayout;
import dev.pathtracer.core.shader.PassWorkers;
import dev.pathtracer.core.shader.ShaderCompiler;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public final class PackCompiler {
	/**
	 * Goes into the source text that the SPIR-V embeds. Raising it changes the keys of the mod's own caches and of the
	 * driver's disk cache, without changing the generated code. Revision 1 drops binaries from the parallel compile race
	 * described in TracePipelines.warmCompiler.
	 */
	private static final int COMPILED_REVISION = 1;

	private PackCompiler() {}

	public static byte[][] compile(ShaderPack pack, Map<String, String> userOptions) {
		return compile(pack, userOptions, null);
	}

	public static byte[][] compile(ShaderPack pack, Map<String, String> userOptions, Path cache) {
		Map<String, String> defines = new LinkedHashMap<>();
		for (ShaderPack.Option option : pack.options.values()) {
			String value = option.normalize(userOptions.get(option.id()));
			defines.put(option.id(), value == null ? option.fallback() : value);
		}

		for (String entry : ShaderPack.ENTRY_POINTS) {
			if (!pack.entryPoints.containsKey(entry)) throw new ShaderCompiler.CompileException("pack.json: missing entry point \"" + entry + "\"");
		}

		String source = ShaderCompiler.expand(core(), "core/trace.comp", name -> include(pack, name))
				+ "\n// compiled revision " + COMPILED_REVISION + "\n";
		byte[][] modules = new byte[TraceLayout.PASS_COUNT][];

		PassWorkers.run(pass -> {
			var macros = new LinkedHashMap<>(defines);
			macros.put("PT_TRACE_PASS", Integer.toString(pass));
			var code = ShaderCompiler.compileExpanded(source, "core/trace.comp", macros, cache);

			try {
				modules[pass] = new byte[code.remaining()];
				code.get(modules[pass]);
			} finally {
				MemoryUtil.memFree(code);
			}
		});

		return modules;
	}

	public static int sourceHash(ShaderPack pack) throws IOException {
		String expanded = ShaderCompiler.expand(core(), "core/trace.comp", name -> include(pack, name));
		return Objects.hash(expanded, pack.read("pack.json"), pack.options);
	}

	private static String core() {
		try {
			return ShaderPack.classpath("/assets/pathtracer/shaders/core/trace.comp");
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static String include(ShaderPack pack, String name) {
		try {
			if (name.equals(pack.optionsFile)) return "";
			if (name.startsWith("pt/")) return ShaderPack.classpath("/assets/pathtracer/shaders/" + name);

			if (name.startsWith("pack/")) {
				String file = pack.entryPoints.get(name.substring(5));
				return file == null ? null : pack.read(file);
			}

			return pack.read(name);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
