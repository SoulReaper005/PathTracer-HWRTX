package dev.pathtracer.tools;

import dev.pathtracer.mc.pack.PackCompiler;
import dev.pathtracer.mc.pack.ShaderPack;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

public final class PackCheck {
	public static void main(String[] args) throws Exception {
		ShaderPack pack = args.length > 0 ? ShaderPack.fromPath(Path.of(args[0])) : ShaderPack.builtin();
		long t0 = System.nanoTime();
		byte[][] spirv = PackCompiler.compile(pack, Map.of());

		FrameLayoutCheck.verify(ByteBuffer.wrap(spirv[0]));
		int size = Arrays.stream(spirv).mapToInt(module -> module.length).sum();
		System.out.printf("OK: pack '%s' -> %d bytes of SPIR-V in %d ms%n", pack.name, size, (System.nanoTime() - t0) / 1_000_000);
	}
}
