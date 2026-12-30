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
	/** FluidRenderer puts the surface of still water at 8/9 of the block minus 0.001. Here it is at the full block. */
	private static final float WATER_DROP = 1f - (8f / 9f - 0.001f);
	private static final Identifier WATER_TEXTURE = Identifier.withDefaultNamespace("textures/block/water_still.png");

	/** Average brightness of the water texture, which Distant Horizons multiplied into its water colors. */
	private static int waterBrightness = 178;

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
			int top = water && face != 0 ? Math.max(Math.max(corner[1], corner[4]), Math.max(corner[7], corner[10])) : -1;
			long position = memory + (long) quads * LodAccel.POSITION_BYTES;
			for (int i = 0; i < 12; i++) {
				float value = i % 3 == 1 && corner[i] == top ? corner[i] - WATER_DROP : corner[i];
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
			} else {
				// The block light is light received, not emitted, so it stays out.
				info = face | (source.getShort(base + 6) & 15) << 26;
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

	/** Averages the first frame in linear light, weighted by alpha, as Distant Horizons does. */
	static void readWaterTexture() {
		try (InputStream in = Minecraft.getInstance().getResourceManager().open(WATER_TEXTURE); NativeImage image = NativeImage.read(in)) {
			int size = Math.min(image.getWidth(), image.getHeight());
			double sum = 0, weight = 0;
			for (int y = 0; y < size; y++) {
				for (int x = 0; x < size; x++) {
					int argb = image.getPixel(x, y);
					int alpha = argb >>> 24;
					sum += alpha * (linear(argb >> 16 & 255) + linear(argb >> 8 & 255) + linear(argb & 255)) / 3;
					weight += alpha;
				}
			}
			if (weight == 0) return;
			double average = sum / weight;
			double srgb = average <= 0.0031308 ? average * 12.92 : 1.055 * Math.pow(average, 1 / 2.4) - 0.055;
			waterBrightness = Math.clamp(Math.round(srgb * 255), 1, 255);
		} catch (Exception e) {
			PathTracerClient.LOGGER.warn("[pathtracer] cannot read {}, distant water may differ in color: {}", WATER_TEXTURE, e.toString());
		}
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
