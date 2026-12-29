package dev.pathtracer.mc.compat.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import dev.pathtracer.mc.compat.GeometrySkippingTask;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.FluidRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionInfo;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.TranslucentGeometryCollector;
import net.caffeinemc.mods.sodium.client.services.PlatformLevelRenderHooks;
import net.caffeinemc.mods.sodium.client.util.task.CancellationToken;
import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.function.Function;

/**
 * The scan still has to run while path tracing: it finds block entities, computes occlusion and marks the section
 * as built, which the traced frame and the loading screen depend on. Only the raster geometry is left out.
 */
@Mixin(value = ChunkBuilderMeshingTask.class, remap = false)
public class ChunkBuilderMeshingTaskMixin implements GeometrySkippingTask {
	@Unique
	private static final String EXECUTE = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;"
			+ "Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)"
			+ "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;";

	@Unique
	private boolean pathtracer$skip;
	@Unique
	private boolean pathtracer$skippedAny;

	@Override
	public void pathtracer$skipGeometry() {
		pathtracer$skip = true;
	}

	@WrapWithCondition(method = EXECUTE, at = @At(value = "INVOKE",
			target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderer;renderModel(Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)V"))
	private boolean pathtracer$model(BlockRenderer renderer, BlockStateModel model, BlockState state, BlockPos pos, BlockPos origin) {
		return pathtracer$keep();
	}

	@WrapWithCondition(method = EXECUTE, at = @At(value = "INVOKE",
			target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/pipeline/FluidRenderer;render(Lnet/caffeinemc/mods/sodium/client/world/LevelSlice;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;Lnet/caffeinemc/mods/sodium/client/render/chunk/translucent_sorting/TranslucentGeometryCollector;Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildBuffers;)V"))
	private boolean pathtracer$fluid(FluidRenderer renderer, LevelSlice level, BlockState state, FluidState fluid, BlockPos pos,
			BlockPos origin, TranslucentGeometryCollector collector, ChunkBuildBuffers buffers) {
		return pathtracer$keep();
	}

	@WrapWithCondition(method = EXECUTE, at = @At(value = "INVOKE",
			target = "Lnet/caffeinemc/mods/sodium/client/services/PlatformLevelRenderHooks;runChunkMeshAppenders(Ljava/util/List;Ljava/util/function/Function;Lnet/caffeinemc/mods/sodium/client/world/LevelSlice;Lnet/minecraft/core/BlockPos;)V"))
	private boolean pathtracer$appenders(PlatformLevelRenderHooks hooks, List<?> renderers, Function<?, ?> buffers,
			LevelSlice level, BlockPos origin) {
		return !pathtracer$skip;
	}

	/** Sodium culls entities by whether their section holds geometry, so the section must still be flagged as having some. */
	@Inject(method = EXECUTE, at = @At(value = "INVOKE",
			target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/data/BuiltSectionInfo$Builder;setOcclusionData([Lnet/minecraft/client/renderer/chunk/VisibilitySet;)V"))
	private void pathtracer$flagGeometry(ChunkBuildContext context, CancellationToken token,
			CallbackInfoReturnable<ChunkBuildOutput> cir, @Local BuiltSectionInfo.Builder info) {
		if (pathtracer$skippedAny) info.addRenderPass(DefaultTerrainRenderPasses.SOLID);
	}

	@Unique
	private boolean pathtracer$keep() {
		if (pathtracer$skip) pathtracer$skippedAny = true;
		return !pathtracer$skip;
	}
}
