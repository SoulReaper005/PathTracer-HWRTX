package dev.pathtracer.mc.compat.dh;

import com.mojang.blaze3d.platform.NativeImage;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import dev.pathtracer.core.render.LodAccel;
import dev.pathtracer.mc.PathTracerClient;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

import java.io.InputStream;
import java.nio.ByteBuffer;

/** Converts vertices in the format POS_META_COLOR_MATERIAL_NORMAL_TEXTURE. */
final class DhQuads {
	static final int VERTEX_BYTES = 16;
	/** Face index to axis, in the order down, up, north, south, west, east. Odd faces point along the positive axis. */
	private static final int[] AXIS = {1, 1, 2, 2, 0, 0};
	/** MATERIAL_WATER in geometry.glsl. */
	private static final int WATER = 1 << 21;
	/** TERRAIN_LAVA in geometry.glsl. The shader makes these quads glow. */
	private static final int LAVA = 1 << 30;
	/** LOD_EMISSIVE in geometry.glsl. Kept apart from lava, whose bounce light the shader amplifies in the Overworld. */
	private static final int EMISSIVE = 1 << 6;
	/** FluidRenderer puts the surface of still water and lava at 8/9 of the block minus 0.001. Here it is at the full block. */
	private static final float FLUID_DROP = 1f - (8f / 9f - 0.001f);
	private static final Identifier WATER_TEXTURE = Identifier.withDefaultNamespace("textures/block/water_still.png");
	private static final Identifier LAVA_TEXTURE = Identifier.withDefaultNamespace("textures/block/lava_still.png");

	/** Average brightness of the water texture, which Distant Horizons multiplied into its water colors. */
	private static int waterBrightness = 178;
	/** Average color of the lava texture. Distant Horizons takes the first frame alone, which is yellower than the rest. */
	private static int lavaColor = 0xD55E15;

	private DhQuads() {}

	static void upload(ByteBuffer source, int vertexCount, LodAccel.Mesh solid, LodAccel.Mesh translucent) {
		// A section meshed just before a switch of renderers still has the old format. Distant Horizons builds it again.
		if (source.remaining() != (long) vertexCount * VERTEX_BYTES) vertexCount = 0;
		int capacity = vertexCount / 4;
		int translucentCount = 0;
		for (int quad = 0; quad < capacity; quad++) {
			if (isTranslucent(source, source.position() + quad * 4 * VERTEX_BYTES)) translucentCount++;
		}
		upload(source, capacity, capacity - translucentCount, false, solid);
		upload(source, capacity, translucentCount, true, translucent);
	}

	private static boolean isWater(ByteBuffer source, int base) {
		return source.get(base + 12) == EDhApiBlockMaterial.WATER.index;
	}

	private static boolean isLava(ByteBuffer source, int base) {
		return source.get(base + 12) == EDhApiBlockMaterial.LAVA.index;
	}

	/** {@link DhEmitters} decides which blocks have this material. */
	private static boolean isEmissive(ByteBuffer source, int base) {
		return source.get(base + 12) == EDhApiBlockMaterial.ILLUMINATED.index;
	}

	private static boolean isTranslucent(ByteBuffer source, int base) {
		return isWater(source, base) || (source.get(base + 11) & 255) < 255;
	}

	private static void upload(ByteBuffer source, int sourceQuads, int capacity, boolean translucent, LodAccel.Mesh mesh) {
		long memory = MemoryUtil.nmemAllocChecked(Math.max(1L, (long) capacity * (LodAccel.POSITION_BYTES + LodAccel.INFO_BYTES)));
		long infos = memory + (long) capacity * LodAccel.POSITION_BYTES;
		int quads = 0;
		int[] corner = new int[12];
		for (int quad = 0; quad < sourceQuads && capacity > 0; quad++) {
			int base = source.position() + quad * 4 * VERTEX_BYTES;
			if (isTranslucent(source, base) != translucent) continue;
			for (int i = 0; i < 12; i++) {
				corner[i] = Short.toUnsignedInt(source.getShort(base + i / 3 * VERTEX_BYTES + i % 3 * 2));
			}

			int face = face(corner, source.get(base + 13));
			if (face < 0) continue;

			boolean water = isWater(source, base);
			boolean lava = isLava(source, base);
			int top = (water || lava) && face != 0 ? Math.max(Math.max(corner[1], corner[4]), Math.max(corner[7], corner[10])) : -1;
			long position = memory + (long) quads * LodAccel.POSITION_BYTES;
			for (int i = 0; i < 12; i++) {
				float value = i % 3 == 1 && corner[i] == top ? corner[i] - FLUID_DROP : corner[i];
				MemoryUtil.memPutFloat(position + i * 4L, value);
			}

			int red = source.get(base + 8) & 255, green = source.get(base + 9) & 255, blue = source.get(base + 10) & 255;
			int info;
			if (water) {
				// Like the quads of real water: the biome tint, and no sky light. The shader multiplies the brightness back in.
				info = face | WATER;
				red = tint(red);
				green = tint(green);
				blue = tint(blue);
			} else if (lava) {
				info = face | (source.getShort(base + 6) & 15) << 26 | LAVA;
				red = lavaColor >> 16;
				green = lavaColor >> 8 & 255;
				blue = lavaColor & 255;
			} else {
				// The block light is what reaches the block above, not what this one emits, so it stays out.
				info = face | (source.getShort(base + 6) & 15) << 26 | (isEmissive(source, base) ? EMISSIVE : 0);
			}
			int brightness = water ? waterBrightness : 255;
			MemoryUtil.memPutInt(infos + quads * 8L, brightness << 24 | red << 16 | green << 8 | blue);
			MemoryUtil.memPutInt(infos + quads * 8L + 4, info);
			quads++;
		}
		mesh.upload(memory, capacity, quads);
	}

	private static int tint(int color) {
		return Math.min(255, (color * 255 + waterBrightness / 2) / waterBrightness);
	}

	static void readTextures() {
		double[] water = average(WATER_TEXTURE, false);
		if (water != null) waterBrightness = Math.max(1, srgb((water[0] + water[1] + water[2]) / 3));
		double[] lava = average(LAVA_TEXTURE, true);
		if (lava != null) lavaColor = srgb(lava[0]) << 16 | srgb(lava[1]) << 8 | srgb(lava[2]);
	}

	/** Averages the first frame or all frames in linear light, weighted by alpha, as Distant Horizons does. */
	private static double[] average(Identifier texture, boolean allFrames) {
		try (InputStream in = Minecraft.getInstance().getResourceManager().open(texture); NativeImage image = NativeImage.read(in)) {
			int size = Math.min(image.getWidth(), image.getHeight());
			int width = allFrames ? image.getWidth() : size, height = allFrames ? image.getHeight() : size;
			double red = 0, green = 0, blue = 0, weight = 0;
			for (int y = 0; y < height; y++) {
				for (int x = 0; x < width; x++) {
					int argb = image.getPixel(x, y);
					int alpha = argb >>> 24;
					red += alpha * linear(argb >> 16 & 255);
					green += alpha * linear(argb >> 8 & 255);
					blue += alpha * linear(argb & 255);
					weight += alpha;
				}
			}
			return weight == 0 ? null : new double[] {red / weight, green / weight, blue / weight};
		} catch (Exception e) {
			PathTracerClient.LOGGER.warn("[pathtracer] cannot read {}, its distant color may differ: {}", texture, e.toString());
			return null;
		}
	}

	private static int srgb(double linear) {
		double value = linear <= 0.0031308 ? linear * 12.92 : 1.055 * Math.pow(linear, 1 / 2.4) - 0.055;
		return (int) Math.clamp(Math.round(value * 255), 0, 255);
	}

	private static double linear(int srgb) {
		double value = srgb / 255.0;
		return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
	}

	/** Shading works out the normal from the face, so anything that is not a flat axis-aligned quad is left out. */
	private static int face(int[] corner, int declared) {
		int flat = -1;
		for (int axis = 0; axis < 3; axis++) {
			if (corner[axis] != corner[axis + 3] || corner[axis] != corner[axis + 6] || corner[axis] != corner[axis + 9]) continue;
			if (flat >= 0) return -1;
			flat = axis;
		}
		if (flat < 0) return -1;
		if (declared >= 0 && declared < 6 && AXIS[declared] == flat) return declared;
		return flat == 1 ? 1 : flat == 2 ? 3 : 5;
	}
}
