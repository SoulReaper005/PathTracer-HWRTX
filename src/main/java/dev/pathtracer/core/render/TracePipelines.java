package dev.pathtracer.core.render;

import dev.pathtracer.core.shader.PassWorkers;
import dev.pathtracer.core.vk.FrameRing;
import dev.pathtracer.core.vk.Vk;
import dev.pathtracer.core.vk.VkCtx;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.pathtracer.core.render.TraceLayout.PASS_COUNT;
import static org.lwjgl.vulkan.VK13.*;

final class TracePipelines implements AutoCloseable {
	private static final int LOCAL_SIZE = 8;
	private final VkCtx ctx;
	private final FrameRing ring;
	private final long layout;
	private final PipelineBinaries binaries;
	private long[] pipelines;
	private long[] prepared;
	private final AtomicInteger completedPasses = new AtomicInteger();

	TracePipelines(VkCtx ctx, FrameRing ring, long layout, Path cache) {
		binaries = new PipelineBinaries(ctx.device, cache.resolve("pipelines"));
		this.ctx = ctx;
		this.ring = ring;
		this.layout = layout;
	}

	boolean ready() {
		return pipelines != null;
	}

	float progress() {
		return (float) completedPasses.get() / PASS_COUNT;
	}

	void prepare(byte[][] modules) {
		completedPasses.set(0);
		long[] replacement = new long[PASS_COUNT];
		long start = System.nanoTime();
		var hits = new AtomicInteger();

		try {
			PassWorkers.run(pass -> {
				if (build(modules[pass], replacement, pass)) hits.incrementAndGet();
				completedPasses.incrementAndGet();
			});

			if (hits.get() < PASS_COUNT) binaries.trim();
		} catch (RuntimeException | Error failure) {
			destroy(replacement);
			throw failure;
		}

		prepared = replacement;
		System.getLogger("pathtracer").log(System.Logger.Level.INFO,
				"Compute pipelines ready in " + (System.nanoTime() - start) / 1_000_000 + " ms, restored " + hits.get() + "/" + PASS_COUNT);
	}

	void publish() {
		long[] old = pipelines;
		if (old != null) ring.retire(() -> destroy(old));
		pipelines = prepared;
		prepared = null;
	}

	private boolean build(byte[] bytes, long[] replacement, int pass) {
		var spirv = MemoryUtil.memAlloc(bytes.length);

		try (MemoryStack stack = MemoryStack.stackPush()) {
			var handle = stack.mallocLong(1);
			var shader = VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv.put(bytes).flip());
			Vk.check(vkCreateShaderModule(ctx.device, shader, null, handle), "shader module");
			long module = handle.get(0);

			try {
				var info = VkComputePipelineCreateInfo.calloc(1, stack).sType$Default().layout(layout);
				info.stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main"));
				return binaries.create(info, replacement, pass);
			} finally {
				vkDestroyShaderModule(ctx.device, module, null);
			}
		} finally {
			MemoryUtil.memFree(spirv);
		}
	}

	void dispatch(VkCommandBuffer cb, int pass, int w, int h) {
		vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipelines[pass]);
		vkCmdDispatch(cb, (w + LOCAL_SIZE - 1) / LOCAL_SIZE, (h + LOCAL_SIZE - 1) / LOCAL_SIZE, 1);
	}

	private void destroy(long[] handles) {
		for (long handle : handles) {
			if (handle != VK_NULL_HANDLE) vkDestroyPipeline(ctx.device, handle, null);
		}
	}

	@Override
	public void close() {
		if (prepared != null) destroy(prepared);
		if (pipelines != null) destroy(pipelines);
	}
}
