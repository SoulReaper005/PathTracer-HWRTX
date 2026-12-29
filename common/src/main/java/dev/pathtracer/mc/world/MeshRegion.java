package dev.pathtracer.mc.world;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;

import java.util.ServiceLoader;

/** The copied, unshaded level that block and fluid models see while {@link SectionMesher} meshes a section. */
public class MeshRegion implements BlockAndTintGetter {
	private static final CardinalLighting FLAT = new CardinalLighting(1, 1, 1, 1, 1, 1);

	private final RenderSectionRegion region;

	public MeshRegion(RenderSectionRegion region) {
		this.region = region;
	}

	/**
	 * Lets a loader add its own model data to the region. Optional, registered in META-INF/services. Separate from
	 * {@link dev.pathtracer.mc.Platform}, which must not reference Minecraft classes.
	 */
	public interface Factory {
		Factory INSTANCE = ServiceLoader.load(Factory.class, Factory.class.getClassLoader()).findFirst()
				.orElse((level, sx, sy, sz, region) -> new MeshRegion(region));

		/** Called on the render thread. The region covers the given section and its neighbours. */
		MeshRegion create(ClientLevel level, int sx, int sy, int sz, RenderSectionRegion region);
	}

	@Override public CardinalLighting cardinalLighting() { return FLAT; }
	@Override public int getBlockTint(BlockPos pos, ColorResolver color) { return region.getBlockTint(pos, color); }
	@Override public LevelLightEngine getLightEngine() { return region.getLightEngine(); }
	@Override public @Nullable BlockEntity getBlockEntity(BlockPos pos) { return region.getBlockEntity(pos); }
	@Override public BlockState getBlockState(BlockPos pos) { return region.getBlockState(pos); }
	@Override public FluidState getFluidState(BlockPos pos) { return region.getFluidState(pos); }
	@Override public int getHeight() { return region.getHeight(); }
	@Override public int getMinY() { return region.getMinY(); }
}
