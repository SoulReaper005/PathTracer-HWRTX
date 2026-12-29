package dev.pathtracer.mc.compat.dh;

import dev.pathtracer.core.render.LodAccel;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/** Converts vertices in the format POS_META_COLOR_MATERIAL_NORMAL_TEXTURE. */
final class DhQuads {
	static final int VERTEX_BYTES = 16;
	/** Face index to axis, in the order down, up, north, south, west, east. Odd faces point along the positive axis. */
	private static final int[] AXIS = {1, 1, 2, 2, 0, 0};

	private DhQuads() {}

	static void upload(ByteBuffer source, int vertexCount, LodAccel.Mesh mesh) {
		// A section meshed just before a switch of renderers still has the old format. Distant Horizons builds it again.
		if (source.remaining() != (long) vertexCount * VERTEX_BYTES) vertexCount = 0;
		int capacity = vertexCount / 4;
		long memory = MemoryUtil.nmemAllocChecked(Math.max(1L, (long) capacity * (LodAccel.POSITION_BYTES + LodAccel.INFO_BYTES)));
		long infos = memory + (long) capacity * LodAccel.POSITION_BYTES;
		int quads = 0;
		int[] corner = new int[12];
		for (int quad = 0; quad < capacity; quad++) {
			int base = source.position() + quad * 4 * VERTEX_BYTES;
			for (int i = 0; i < 12; i++) {
				corner[i] = Short.toUnsignedInt(source.getShort(base + i / 3 * VERTEX_BYTES + i % 3 * 2));
			}

			int face = face(corner, source.get(base + 13));
			if (face < 0) continue;

			long position = memory + (long) quads * LodAccel.POSITION_BYTES;
			for (int i = 0; i < 12; i++) MemoryUtil.memPutFloat(position + i * 4L, corner[i]);

			int skyLight = source.getShort(base + 6) & 15;
			int color = 0xFF000000 | (source.get(base + 8) & 255) << 16 | (source.get(base + 9) & 255) << 8 | source.get(base + 10) & 255;
			MemoryUtil.memPutInt(infos + quads * 8L, color);
			// The block light is light received, not emitted, so it stays out.
			MemoryUtil.memPutInt(infos + quads * 8L + 4, face | skyLight << 26);
			quads++;
		}
		mesh.upload(memory, capacity, quads);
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
