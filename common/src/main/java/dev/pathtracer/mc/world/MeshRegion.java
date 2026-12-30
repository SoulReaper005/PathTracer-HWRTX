package dev.pathtracer.mc.world;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Blocks;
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
	private int minX, minZ;
	/** One bit for each of the 3 by 3 chunks around the section that is not loaded. */
	private int missingChunks;

	public MeshRegion(RenderSectionRegion region) {
		this.region = region;
	}

	/** Call before meshing. */
	final void setMissingChunks(int sx, int sz, int missingChunks) {
		minX = sx << 4;
		minZ = sz << 4;
		this.missingChunks = missingChunks;
	}

	static int chunkBit(int dx, int dz) {
		return 1 << (dz + 1) * 3 + dx + 1;
	}

	/**
	 * Water and lava continue into chunks that are not loaded. Next to air their surface would slope down, which opens
	 * a gap to distant terrain. The section is meshed again when the chunk arrives.
	 */
	private BlockPos extendFluid(BlockPos pos) {
		if (missingChunks == 0 || (missingChunks & chunkBit(pos.getX() - minX >> 4, pos.getZ() - minZ >> 4)) == 0) return pos;
		BlockPos inside = new BlockPos(Math.clamp(pos.getX(), minX, minX + 15), pos.getY(), Math.clamp(pos.getZ(), minZ, minZ + 15));
		BlockState state = region.getBlockState(inside);
		return state.is(Blocks.WATER) || state.is(Blocks.LAVA) ? inside : pos;
	}

	/**
	 * Chunks that are not loaded count as plains, and biome blending would mix their tint into the edge. Moves the
	 * position far enough into the section that the blend stays within loaded chunks.
	 */
	private BlockPos insideLoaded(BlockPos pos) {
		if (missingChunks == 0) return pos;
		// Vanilla looks up the biome of a block up to 2 blocks away from it.
		int margin = Minecraft.getInstance().options.biomeBlendRadius().get() + 2;
		int x = pos.getX(), z = pos.getZ();
		for (int dz = -1; dz <= 1; dz++) {
			boolean nearZ = dz == 0 || (dz < 0 ? pos.getZ() < minZ + margin : pos.getZ() > minZ + 15 - margin);
			for (int dx = -1; dx <= 1; dx++) {
				if (!nearZ || (missingChunks & chunkBit(dx, dz)) == 0) continue;
				if (dx < 0) x = Math.max(x, minX + margin);
				else if (dx > 0) x = Math.min(x, minX + 15 - margin);
				else if (dz < 0) z = Math.max(z, minZ + margin);
				else if (dz > 0) z = Math.min(z, minZ + 15 - margin);
			}
		}
		return x == pos.getX() && z == pos.getZ() ? pos : new BlockPos(x, pos.getY(), z);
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
	@Override public int getBlockTint(BlockPos pos, ColorResolver color) { return region.getBlockTint(insideLoaded(pos), color); }
	@Override public LevelLightEngine getLightEngine() { return region.getLightEngine(); }
	@Override public @Nullable BlockEntity getBlockEntity(BlockPos pos) { return region.getBlockEntity(pos); }
	@Override public BlockState getBlockState(BlockPos pos) { return region.getBlockState(extendFluid(pos)); }
	@Override public FluidState getFluidState(BlockPos pos) { return region.getFluidState(extendFluid(pos)); }
	@Override public int getHeight() { return region.getHeight(); }
	@Override public int getMinY() { return region.getMinY(); }
}
