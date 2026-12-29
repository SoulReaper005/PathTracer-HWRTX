package dev.pathtracer.core.render;

import dev.pathtracer.core.vk.Buf;
import dev.pathtracer.core.vk.FrameRing;
import dev.pathtracer.core.vk.VkCtx;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterable;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.lwjgl.system.MemoryUtil;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

/**
 * Chunk columns whose real geometry is completely built. Shaders reject LOD hits inside them, see lodCovered in
 * geometry.glsl. The GPU gets them as a bitmap around the camera.
 */
public final class LodCoverage implements AutoCloseable {
	/** Chunks along each side of the bitmap. geometry.glsl has the same number. */
	static final int SIZE = 256;
	private static final int ROW_LONGS = SIZE / 64;
	private static final int RECENTER_DISTANCE = 32;

	enum Overlap {NONE, PARTIAL, FULL}

	private final VkCtx ctx;
	private final Long2ObjectOpenHashMap<LongOpenHashSet> unfinished = new Long2ObjectOpenHashMap<>();
	private final LongOpenHashSet covered = new LongOpenHashSet();
	private final long[] bits = new long[SIZE * ROW_LONGS];
	private final Buf[] buffers = new Buf[FrameRing.SLOTS];
	private final int[] bufferVersion = new int[FrameRing.SLOTS];
	private int version = 1;
	private int originX, originZ;
	private boolean stale = true;

	LodCoverage(VkCtx ctx) {
		this.ctx = ctx;
	}

	/** Starts tracking a loaded chunk. It counts as covered once every section key given here was built. */
	public void load(int chunkX, int chunkZ, LongIterable missingSections) {
		long column = column(chunkX, chunkZ);
		var missing = new LongOpenHashSet(missingSections.iterator());
		if (missing.isEmpty()) {
			unfinished.remove(column);
			if (covered.add(column)) stale = true;
		} else {
			unfinished.put(column, missing);
			if (covered.remove(column)) stale = true;
		}
	}

	public void sectionBuilt(long key, int chunkX, int chunkZ) {
		long column = column(chunkX, chunkZ);
		LongOpenHashSet missing = unfinished.get(column);
		if (missing == null || !missing.remove(key) || !missing.isEmpty()) return;
		unfinished.remove(column);
		covered.add(column);
		stale = true;
	}

	public void unload(int chunkX, int chunkZ) {
		long column = column(chunkX, chunkZ);
		unfinished.remove(column);
		if (covered.remove(column)) stale = true;
	}

	void clear() {
		unfinished.clear();
		covered.clear();
		stale = true;
	}

	/** Call after waiting for the frame slot, since it writes that slot's buffer. */
	void update(int slot, int cameraChunkX, int cameraChunkZ) {
		int x = cameraChunkX - SIZE / 2, z = cameraChunkZ - SIZE / 2;
		if (Math.abs(x - originX) > RECENTER_DISTANCE || Math.abs(z - originZ) > RECENTER_DISTANCE) {
			originX = x;
			originZ = z;
			stale = true;
		}

		if (stale) {
			stale = false;
			version++;
			java.util.Arrays.fill(bits, 0);
			for (var it = covered.iterator(); it.hasNext(); ) {
				long column = it.nextLong();
				int bx = (int) column - originX, bz = (int) (column >> 32) - originZ;
				if (bx >= 0 && bx < SIZE && bz >= 0 && bz < SIZE) bits[bz * ROW_LONGS + (bx >> 6)] |= 1L << (bx & 63);
			}
		}

		if (buffers[slot] == null) {
			buffers[slot] = Buf.dynamic(ctx, (long) bits.length * Long.BYTES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
		}
		if (bufferVersion[slot] != version) {
			MemoryUtil.memLongBuffer(buffers[slot].mapped, bits.length).put(bits);
			bufferVersion[slot] = version;
		}
	}

	Overlap overlap(int minBlockX, int minBlockZ, int widthBlocks) {
		int chunks = widthBlocks >> 4;
		int x0 = (minBlockX >> 4) - originX, z0 = (minBlockZ >> 4) - originZ;
		int fromX = Math.max(x0, 0), toX = Math.min(x0 + chunks, SIZE);
		int fromZ = Math.max(z0, 0), toZ = Math.min(z0 + chunks, SIZE);
		if (fromX >= toX || fromZ >= toZ) return Overlap.NONE;

		long count = 0;
		for (int z = fromZ; z < toZ; z++) {
			for (int word = fromX >> 6; word <= (toX - 1) >> 6; word++) {
				long mask = -1L;
				if (word == fromX >> 6) mask &= -1L << (fromX & 63);
				if (word == (toX - 1) >> 6) mask &= -1L >>> (63 - ((toX - 1) & 63));
				count += Long.bitCount(bits[z * ROW_LONGS + word] & mask);
			}
		}

		if (count == 0) return Overlap.NONE;
		return count == (long) chunks * chunks ? Overlap.FULL : Overlap.PARTIAL;
	}

	int originX() {
		return originX;
	}

	int originZ() {
		return originZ;
	}

	long address(int slot) {
		return buffers[slot] == null ? 0 : buffers[slot].address;
	}

	public int coveredChunks() {
		return covered.size();
	}

	private static long column(int x, int z) {
		return x & 0xFFFFFFFFL | (long) z << 32;
	}

	@Override
	public void close() {
		for (Buf buffer : buffers) if (buffer != null) buffer.close();
	}
}
