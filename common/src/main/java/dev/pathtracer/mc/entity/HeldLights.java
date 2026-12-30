package dev.pathtracer.mc.entity;

import dev.pathtracer.mc.world.LightColors;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.CopperBulbBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Adds a light for each glowing item in a hand, also for entities that are off screen. */
public final class HeldLights {
	private static final int MAX_LIGHTS = 16;

	private record Holder(LivingEntity entity, double distance) {}

	private HeldLights() {}

	/** @param firstPerson the entity whose eyes the camera is at, or null */
	public static void collect(ClientLevel level, Vec3 camera, Entity firstPerson, DeltaTracker time, EntityCapture capture) {
		List<Holder> holders = new ArrayList<>();

		for (Entity entity : level.entitiesForRendering()) {
			if (!(entity instanceof LivingEntity living) || living.isSpectator()) continue;
			if (emission(living.getMainHandItem()) == 0 && emission(living.getOffhandItem()) == 0) continue;
			holders.add(new Holder(living, living == firstPerson ? -1 : living.distanceToSqr(camera)));
		}

		holders.sort(Comparator.comparingDouble(Holder::distance));
		int left = MAX_LIGHTS;

		for (Holder holder : holders) {
			LivingEntity entity = holder.entity;
			float partial = time.getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(entity));

			for (HumanoidArm arm : HumanoidArm.values()) {
				ItemStack stack = entity.getMainArm() == arm ? entity.getMainHandItem() : entity.getOffhandItem();
				if (emission(stack) == 0) continue;
				if (left-- == 0) return;
				add(level, camera, entity, entity == firstPerson, arm == HumanoidArm.RIGHT ? 1 : -1, blockState(stack), partial, capture);
			}
		}
	}

	private static void add(ClientLevel level, Vec3 camera, LivingEntity entity, boolean firstPerson, int side, BlockState state,
			float partialTick, EntityCapture capture) {
		Vec3 feet = entity.getPosition(partialTick);
		float width = entity.getBbWidth(), height = entity.getBbHeight();
		Vec3 from, offset;

		if (firstPerson) {
			from = camera;
			offset = new Vec3(-0.35 * side, -0.25, 0.4).xRot(-entity.getViewXRot(partialTick) * Mth.DEG_TO_RAD)
					.yRot(-entity.getViewYRot(partialTick) * Mth.DEG_TO_RAD);
		} else {
			from = feet.add(0, height * 0.5, 0);
			offset = new Vec3(-0.6 * width * side, 0, 0.75 * width)
					.yRot(-entity.getPreciseBodyRotation(partialTick) * Mth.DEG_TO_RAD);
		}

		// The hand can reach into a wall, where the light would be lost.
		HitResult wall = level.clip(new ClipContext(from, from.add(offset), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
		Vec3 light = from.add(offset);
		if (wall.getType() != HitResult.Type.MISS) {
			double free = Math.max(0, wall.getLocation().distanceTo(from) - 0.1);
			light = from.add(offset.normalize().scale(free));
		}

		// Half the side of a cube around the light that holds the whole body with its arms.
		double reach = Math.max(Math.abs(light.x - feet.x), Math.abs(light.z - feet.z)) + width * 0.5 + 0.3;
		reach = Math.max(reach, Math.max(light.y - feet.y, feet.y + height - light.y) + 0.2);
		Vec3 p = light.subtract(camera);
		capture.addEmitter((float) p.x, (float) p.y, (float) p.z, state.getLightEmission(), LightColors.of(state), (float) reach);
	}

	private static int emission(ItemStack stack) {
		return stack.isEmpty() ? 0 : blockState(stack).getLightEmission();
	}

	private static BlockState blockState(ItemStack stack) {
		if (stack.getItem() instanceof BucketItem bucket) return bucket.getContent().defaultFluidState().createLegacyBlock();
		if (!(stack.getItem() instanceof BlockItem item)) return Blocks.AIR.defaultBlockState();
		BlockState state = item.getBlock().defaultBlockState();
		// By default these are unlit or have no berries.
		if (state.getBlock() instanceof CopperBulbBlock) state = state.setValue(CopperBulbBlock.LIT, true);
		if (state.hasProperty(CaveVines.BERRIES)) state = state.setValue(CaveVines.BERRIES, true);
		return stack.getOrDefault(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY).apply(state);
	}
}
