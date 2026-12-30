package dev.pathtracer.mc.compat.dh;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import com.seibel.distanthorizons.api.methods.events.DhApiEventRegister;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockStateWrapperCreatedEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Makes the material ILLUMINATED mean a full block that is a strong light source. Distant Horizons itself gives it to
 * every light source that no other material fits, so magma has it and glowstone, with "stone" in its name, does not.
 */
final class DhEmitters {
	/** The material holds no light level, so the shader takes 15 for all. Weaker blocks would look too bright. */
	private static final int MIN_EMISSION = 12;

	private DhEmitters() {}

	static void register() {
		DhApiEventRegister.on(DhApiBlockStateWrapperCreatedEvent.class, new DhApiBlockStateWrapperCreatedEvent() {
			@Override
			public void blockStateWrapperCreated(DhApiEventParam<EventParam> event) {
				var block = event.value.getBlockStateWrapper();
				if (!(block.getWrappedMcObject() instanceof BlockState state)) return;
				if (isEmitter(state)) {
					event.value.setBlockMaterial(EDhApiBlockMaterial.ILLUMINATED);
				} else if (block.getMaterialId() == EDhApiBlockMaterial.ILLUMINATED.index) {
					event.value.setBlockMaterial(EDhApiBlockMaterial.UNKNOWN);
				}
			}
		});
	}

	/** Distant Horizons draws smaller blocks such as lanterns as full cubes, which would give off far too much light. */
	private static boolean isEmitter(BlockState state) {
		return state.getLightEmission() >= MIN_EMISSION
				&& Block.isShapeFullBlock(state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
	}
}
