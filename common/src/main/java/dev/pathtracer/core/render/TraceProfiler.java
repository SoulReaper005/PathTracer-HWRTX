package dev.pathtracer.core.render;

import com.google.gson.JsonObject;
import dev.pathtracer.core.vk.Buf;
import dev.pathtracer.core.vk.FrameRing;
import dev.pathtracer.core.vk.GpuTimers;
import dev.pathtracer.core.vk.Vk;
import dev.pathtracer.core.vk.VkCtx;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.Arrays;
import java.util.Locale;

import static org.lwjgl.util.vma.Vma.vmaInvalidateAllocation;
import static org.lwjgl.vulkan.VK13.*;

final class TraceProfiler implements AutoCloseable {
	enum Pass {
		FOG, CLOUDS, PRIMARY, REFLECT_CLOUDS, DIFFUSE_OR_RR_INPUTS, SPECULAR_OR_RR_EVALUATE, SPATIAL_FILTER, RESOLVE, CACHE_UPDATE, COPY
	}

	enum CachePass {
		TRAIN, MERGE, INPUT, MISSES
	}

	private static final Pass[] PASSES = Pass.values();
	private static final CachePass[] CACHE_PASSES = CachePass.values();
	private final VkCtx ctx;
	private final GpuTimers passTimers;
	private final GpuTimers cacheTimers;
	private final Buf[] queueCounts = new Buf[FrameRing.SLOTS];
	private final int[] queueSizes = new int[FrameRing.SLOTS];
	private Buf drainTarget;
	private double queueFraction = -1;

	TraceProfiler(VkCtx ctx) {
		this.ctx = ctx;

		if (!Boolean.getBoolean("pathtracer.profilePasses")) {
			passTimers = null;
			cacheTimers = null;
			return;
		}

		passTimers = new GpuTimers(ctx, PASSES.length + 1);

		try {
			cacheTimers = new GpuTimers(ctx, CACHE_PASSES.length + 1);
		} catch (RuntimeException | Error failure) {
			passTimers.close();
			throw failure;
		}
	}

	boolean enabled() {
		return passTimers != null;
	}

	double queueFraction() {
		return queueFraction;
	}

	void addTimings(JsonObject timings) {
		if (!enabled()) return;

		for (Pass pass : PASSES) {
			double ms = passTimers.ms(pass.ordinal());

			if (pass == Pass.PRIMARY) {
				timings.addProperty("primary_only", ms);
				ms += passTimers.ms(Pass.FOG.ordinal());
			}

			timings.addProperty(pass.name().toLowerCase(Locale.ROOT), ms);
		}

		if (queueFraction < 0) return;

		for (CachePass pass : CACHE_PASSES) {
			timings.addProperty("rr_" + pass.name().toLowerCase(Locale.ROOT), cacheTimers.ms(pass.ordinal()));
		}
	}

	void beginFrame(VkCommandBuffer cb, int slot) {
		if (!enabled()) return;

		passTimers.beginSlot(cb, slot);
		mark(cb, slot, passTimers, 0);
	}

	void endPass(VkCommandBuffer cb, int slot, Pass pass) {
		if (enabled()) mark(cb, slot, passTimers, pass.ordinal() + 1);
	}

	void skipIndirect(VkCommandBuffer cb, int slot) {
		if (!enabled()) return;

		for (int i = Pass.DIFFUSE_OR_RR_INPUTS.ordinal(); i < Pass.COPY.ordinal(); i++) {
			endPass(cb, slot, PASSES[i]);
		}
	}

	void beginCache(VkCommandBuffer cb, int slot) {
		if (!enabled()) return;

		cacheTimers.beginSlot(cb, slot);
		mark(cb, slot, cacheTimers, 0);
	}

	void endCachePass(VkCommandBuffer cb, int slot, CachePass pass) {
		if (enabled()) mark(cb, slot, cacheTimers, pass.ordinal() + 1);
	}

	/**
	 * A timestamp behind a barrier can be written before the dispatches in front of the barrier are done,
	 * and their time then counts for the next pass. A small fill between two barriers does wait for them.
	 */
	private void mark(VkCommandBuffer cb, int slot, GpuTimers timers, int index) {
		if (drainTarget == null) drainTarget = Buf.device(ctx, Integer.BYTES, VK_BUFFER_USAGE_TRANSFER_DST_BIT);

		Vk.fullBarrier(cb);
		vkCmdFillBuffer(cb, drainTarget.handle, 0, Integer.BYTES, 0);
		Vk.fullBarrier(cb);
		timers.mark(cb, slot, index);
	}

	void finishFrame(VkCommandBuffer cb, MemoryStack stack, int slot, long queue, int pixels) {
		if (!enabled()) return;

		endPass(cb, slot, Pass.COPY);

		if (queue == VK_NULL_HANDLE) {
			queueFraction = -1;
			Arrays.fill(queueSizes, 0);
			return;
		}

		sampleQueue(cb, stack, slot, queue, pixels);
	}

	private void sampleQueue(VkCommandBuffer cb, MemoryStack stack, int slot, long queue, int pixels) {
		if (queueCounts[slot] == null) {
			queueCounts[slot] = Buf.readback(ctx, Integer.BYTES);
		}

		Buf count = queueCounts[slot];

		if (queueSizes[slot] > 0) {
			vmaInvalidateAllocation(ctx.vma, count.allocation, 0, VK_WHOLE_SIZE);
			queueFraction = (double) MemoryUtil.memGetInt(count.mapped) / queueSizes[slot];
		}

		queueSizes[slot] = pixels;
		Vk.barrier(cb, VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_WRITE_BIT,
				VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_READ_BIT);
		VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack).size(Integer.BYTES);
		vkCmdCopyBuffer(cb, queue, count.handle, region);
		Vk.barrier(cb, VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT,
				VK_PIPELINE_STAGE_2_HOST_BIT, VK_ACCESS_2_HOST_READ_BIT);
	}

	@Override
	public void close() {
		if (!enabled()) return;

		passTimers.close();
		cacheTimers.close();
		if (drainTarget != null) drainTarget.close();

		for (Buf count : queueCounts) {
			if (count != null) count.close();
		}
	}
}
