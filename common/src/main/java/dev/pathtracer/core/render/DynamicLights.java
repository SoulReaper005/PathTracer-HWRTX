package dev.pathtracer.core.render;

import dev.pathtracer.core.vk.Buf;
import dev.pathtracer.core.vk.FrameRing;
import dev.pathtracer.core.vk.VkCtx;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import org.lwjgl.system.MemoryUtil;

import static org.lwjgl.vulkan.VK13.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

public final class DynamicLights implements AutoCloseable {
	private static final int ENTITY_BUCKETS = 512;
	private static final int NODE_WORDS = 2;
	public static final int EMITTER_FLOATS = 8;
	private final VkCtx ctx;
	private final FrameRing ring;
	private final Buf[] buffers = new Buf[FrameRing.SLOTS];

	DynamicLights(VkCtx ctx, FrameRing ring) {
		this.ctx = ctx;
		this.ring = ring;
	}

	void prepare() {
		for (int slot = 0; slot < buffers.length; slot++) {
			buffers[slot] = Buf.dynamic(ctx, 4096, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
		}
	}

	void upload(int slot, FrameUniforms u, FrameParams f, int ax, int ay, int az, FloatArrayList emitters) {
		int count = emitters.size() / EMITTER_FLOATS;
		float ox = (float) (f.camX - ax), oy = (float) (f.camY - ay), oz = (float) (f.camZ - az);
		long words = ENTITY_BUCKETS;
		for (int i = 0; i < count; i++) {
			int src = i * EMITTER_FLOATS;
			float reach = emitters.getFloat(src + 3) + 1;
			words += (long) NODE_WORDS * cells(emitters.getFloat(src) + ox, reach) * cells(emitters.getFloat(src + 1) + oy, reach)
					* cells(emitters.getFloat(src + 2) + oz, reach);
		}
		long bytes = (long) count * LightGrid.LIGHT_BYTES + words * Integer.BYTES;

		if (buffers[slot].size < bytes) {
			long capacity = Long.highestOneBit(bytes - 1) << 1;
			Buf next = Buf.dynamic(ctx, capacity, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
			ring.retire(buffers[slot]);
			buffers[slot] = next;
		}

		long dst = buffers[slot].mapped;
		long buckets = dst + (long) count * LightGrid.LIGHT_BYTES;
		if (count > 0) MemoryUtil.memSet(buckets, 0, ENTITY_BUCKETS * Integer.BYTES);
		int entry = ENTITY_BUCKETS;

		for (int i = 0; i < count; i++, dst += LightGrid.LIGHT_BYTES) {
			int src = i * EMITTER_FLOATS;
			float x = emitters.getFloat(src) + ox;
			float y = emitters.getFloat(src + 1) + oy;
			float z = emitters.getFloat(src + 2) + oz;
			float level = emitters.getFloat(src + 3);
			putVec4(dst, x, y, z, level);
			putVec4(dst + 16, emitters.getFloat(src + 4), emitters.getFloat(src + 5), emitters.getFloat(src + 6), emitters.getFloat(src + 7));
			entry = indexEmitter(buckets, entry, i, x, y, z, level + 1);
		}

		u.dynamicLightsAddr(buffers[slot].address);
		u.dynamicLightCount(count);
	}

	private static int cell(float v) {
		return (int) Math.floor(v / 16.0);
	}

	private static int cells(float center, float reach) {
		return cell(center + reach) - cell(center - reach) + 1;
	}

	/** Adds the light to each grid cell that it can reach and returns the next free entry. */
	private static int indexEmitter(long buckets, int entry, int index, float x, float y, float z, float reach) {
		for (int cz = cell(z - reach); cz <= cell(z + reach); cz++) {
			for (int cy = cell(y - reach); cy <= cell(y + reach); cy++) {
				for (int cx = cell(x - reach); cx <= cell(x + reach); cx++) {
					int bucket = (cx & 7) | ((cy & 7) << 3) | ((cz & 7) << 6);
					long head = buckets + (long) bucket * Integer.BYTES;
					long node = buckets + (long) entry * Integer.BYTES;
					MemoryUtil.memPutInt(node, index);
					MemoryUtil.memPutInt(node + Integer.BYTES, MemoryUtil.memGetInt(head));
					MemoryUtil.memPutInt(head, entry);
					entry += NODE_WORDS;
				}
			}
		}
		return entry;
	}

	private static void putVec4(long p, float x, float y, float z, float w) {
		MemoryUtil.memPutFloat(p, x);
		MemoryUtil.memPutFloat(p + 4, y);
		MemoryUtil.memPutFloat(p + 8, z);
		MemoryUtil.memPutFloat(p + 12, w);
	}

	@Override
	public void close() {
		for (Buf buffer : buffers) {
			if (buffer != null) buffer.close();
		}
	}
}
