package dev.pathtracer.core.render;

import dev.pathtracer.core.shader.PassWorkers;
import dev.pathtracer.core.shader.ShaderCompiler;
import dev.pathtracer.core.vk.FrameRing;
import dev.pathtracer.core.vk.Vk;
import dev.pathtracer.core.vk.VkCtx;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.pathtracer.core.render.TraceLayout.PASS_COUNT;
import static org.lwjgl.vulkan.VK13.*;

final class TracePipelines implements AutoCloseable {
	private static final int LOCAL_SIZE = 8;
	private static boolean compilerWarm;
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
			warmCompiler(ctx, layout);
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

	/**
	 * Compiles one trivial shader on its own before the first parallel batch in this process.
	 * If the NVIDIA driver (seen on 621.01) runs its first real compiles in parallel, it can turn the same SPIR-V into
	 * different code, and a bad TRACE_PRIMARY misses all terrain until its cached binary is dropped.
	 * The shader must be new on every launch and must not go through PipelineBinaries, since a cache hit skips the compiler.
	 */
	private static synchronized void warmCompiler(VkCtx ctx, long layout) {
		if (compilerWarm) return;
		long start = System.nanoTime();
		String source = "#version 460\nlayout(local_size_x = 1) in;\nvoid main() {}\n// " + UUID.randomUUID() + "\n";
		ByteBuffer code = ShaderCompiler.compileCompute(source, "warmup.comp", name -> null, Map.of());

		try (MemoryStack stack = MemoryStack.stackPush()) {
			var handle = stack.mallocLong(1);
			var shader = VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code);
			Vk.check(vkCreateShaderModule(ctx.device, shader, null, handle), "warm-up shader module");
			long module = handle.get(0);

			try {
				var info = VkComputePipelineCreateInfo.calloc(1, stack).sType$Default().layout(layout);
				info.stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main"));
				Vk.check(vkCreateComputePipelines(ctx.device, VK_NULL_HANDLE, info, null, handle), "warm-up pipeline");
				vkDestroyPipeline(ctx.device, handle.get(0), null);
			} finally {
				vkDestroyShaderModule(ctx.device, module, null);
			}
		} finally {
			MemoryUtil.memFree(code);
		}

		compilerWarm = true;
		System.getLogger("pathtracer").log(System.Logger.Level.INFO,
				"Shader compiler warmed up in " + (System.nanoTime() - start) / 1_000_000 + " ms");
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
