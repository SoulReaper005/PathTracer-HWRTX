package dev.pathtracer.neoforge;

import dev.pathtracer.mc.world.MeshRegion;
import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.neoforged.neoforge.model.data.ModelData;

/** Gives modded block models the {@link ModelData} of their block entities, as NeoForge's own section meshing does. */
public final class ModelDataRegion extends MeshRegion {
	private final Long2ObjectFunction<ModelData> modelData;

	private ModelDataRegion(RenderSectionRegion region, Long2ObjectFunction<ModelData> modelData) {
		super(region);
		this.modelData = modelData;
	}

	@Override
	public ModelData getModelData(BlockPos pos) {
		return modelData.get(pos.asLong());
	}

	public static final class Factory implements MeshRegion.Factory {
		@Override
		public MeshRegion create(ClientLevel level, int sx, int sy, int sz, RenderSectionRegion region) {
			// Copied here because the manager may only be used on the render thread, and meshing runs on workers.
			var modelData = level.getModelDataManager().snapshotSectionRegion(sx - 1, sy - 1, sz - 1, sx + 1, sy + 1, sz + 1);
			return new ModelDataRegion(region, modelData);
		}
	}
}
