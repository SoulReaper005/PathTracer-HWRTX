package dev.pathtracer.mc.entity;

import dev.pathtracer.mc.world.LightColors;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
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

/** Adds lights for glowing items in hands and on the ground, also for entities that are off screen. */
public final class ItemLights {
	private static final int MAX_LIGHTS = 16;
	private static final double DROP_DISTANCE = 64, MERGE_DISTANCE = 3;

	private record Holder(LivingEntity entity, double distance) {}

	/** Drops of the same kind close to the first one and not behind a wall from it, which share a light. */
	private static final class Pile {
		final ItemEntity first;
		final Vec3 origin;
		final BlockState state;
		final List<Vec3> drops = new ArrayList<>();
		Vec3 sum = Vec3.ZERO;

		Pile(ItemEntity first, Vec3 origin, BlockState state) {
			this.first = first;
			this.origin = origin;
			this.state = state;
		}

		void add(Vec3 drop) {
			drops.add(drop);
			sum = sum.add(drop);
		}

		Vec3 center() {
			return sum.scale(1.0 / drops.size());
		}
	}

	private ItemLights() {}

	/** @param firstPerson the entity whose eyes the camera is at, or null */
	public static void collect(ClientLevel level, Vec3 camera, Entity firstPerson, DeltaTracker time, EntityCapture capture) {
		List<Holder> holders = new ArrayList<>();
		List<Pile> piles = new ArrayList<>();

		for (Entity entity : level.entitiesForRendering()) {
			if (entity instanceof ItemEntity drop) addToPile(level, piles, drop, camera, partialTick(level, drop, time));
			if (!(entity instanceof LivingEntity living) || living.isSpectator()) continue;
			if (emission(living.getMainHandItem()) == 0 && emission(living.getOffhandItem()) == 0) continue;
			holders.add(new Holder(living, living == firstPerson ? -1 : living.distanceToSqr(camera)));
		}

		holders.sort(Comparator.comparingDouble(Holder::distance));
		int left = MAX_LIGHTS;

		for (Holder holder : holders) {
			LivingEntity entity = holder.entity;
			float partial = partialTick(level, entity, time);

			for (HumanoidArm arm : HumanoidArm.values()) {
				ItemStack stack = entity.getMainArm() == arm ? entity.getMainHandItem() : entity.getOffhandItem();
				if (emission(stack) == 0) continue;
				if (left-- == 0) return;
				addHeld(level, camera, entity, entity == firstPerson, arm == HumanoidArm.RIGHT ? 1 : -1, blockState(stack), partial, capture);
			}
		}

		piles.sort(Comparator.comparingDouble(pile -> pile.center().distanceToSqr(camera)));

		for (Pile pile : piles) {
			if (left-- == 0) return;
			Vec3 light = freePosition(level, pile.origin, pile.center().subtract(pile.origin), pile.first);
			double reach = 0;
			for (Vec3 drop : pile.drops) {
				Vec3 d = drop.subtract(light);
				reach = Math.max(reach, Math.max(Math.abs(d.x), Math.max(Math.abs(d.y), Math.abs(d.z))));
			}
			add(capture, camera, light, pile.state, reach + 0.5);
		}
	}

	private static float partialTick(ClientLevel level, Entity entity, DeltaTracker time) {
		return time.getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(entity));
	}

	private static void addToPile(ClientLevel level, List<Pile> piles, ItemEntity drop, Vec3 camera, float partialTick) {
		if (emission(drop.getItem()) == 0 || drop.distanceToSqr(camera) > DROP_DISTANCE * DROP_DISTANCE) return;
		BlockState state = blockState(drop.getItem());
		Vec3 position = drop.getPosition(partialTick).add(0, drop.getBbHeight(), 0);

		for (Pile pile : piles) {
			if (pile.state != state || pile.origin.distanceToSqr(position) > MERGE_DISTANCE * MERGE_DISTANCE) continue;
			if (findWall(level, pile.origin, position, drop).getType() != HitResult.Type.MISS) continue;
			pile.add(position);
			return;
		}

		Pile pile = new Pile(drop, position, state);
		pile.add(position);
		piles.add(pile);
	}

	private static void addHeld(ClientLevel level, Vec3 camera, LivingEntity entity, boolean firstPerson, int side, BlockState state,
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

		Vec3 light = freePosition(level, from, offset, entity);
		// Half the side of a cube around the light that holds the whole body with its arms.
		double reach = Math.max(Math.abs(light.x - feet.x), Math.abs(light.z - feet.z)) + width * 0.5 + 0.3;
		reach = Math.max(reach, Math.max(light.y - feet.y, feet.y + height - light.y) + 0.2);
		add(capture, camera, light, state, reach);
	}

	/** Moves by the offset, but stops before a wall, inside of which the light would be lost. */
	private static Vec3 freePosition(ClientLevel level, Vec3 from, Vec3 offset, Entity entity) {
		HitResult wall = findWall(level, from, from.add(offset), entity);
		if (wall.getType() == HitResult.Type.MISS) return from.add(offset);
		return from.add(offset.normalize().scale(Math.max(0, wall.getLocation().distanceTo(from) - 0.1)));
	}

	private static HitResult findWall(ClientLevel level, Vec3 from, Vec3 to, Entity entity) {
		return level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
	}

	private static void add(EntityCapture capture, Vec3 camera, Vec3 light, BlockState state, double shadowFree) {
		Vec3 p = light.subtract(camera);
		capture.addEmitter((float) p.x, (float) p.y, (float) p.z, state.getLightEmission(), LightColors.of(state), (float) shadowFree);
	}

	/** The light level that the item gives as a placed block, or 0. */
	public static int emission(ItemStack stack) {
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
