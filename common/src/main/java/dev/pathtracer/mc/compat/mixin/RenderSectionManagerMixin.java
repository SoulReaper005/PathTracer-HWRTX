package dev.pathtracer.mc.compat.mixin;

import dev.pathtracer.mc.PathTracer;
import dev.pathtracer.mc.compat.GeometrySkippingTask;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.caffeinemc.mods.sodium.api.texture.SpriteUtil;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import net.caffeinemc.mods.sodium.client.render.viewport.Viewport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.SectionPos;
import net.minecraft.data.AtlasIds;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/** Leaves raster geometry out of Sodium's chunk builds while path tracing, and rebuilds those sections afterwards. */
@Mixin(value = RenderSectionManager.class, remap = false)
public abstract class RenderSectionManagerMixin {
	/** Sections whose newest build has no raster geometry. */
	@Unique
	private LongOpenHashSet pathtracer$withoutGeometry;
	@Unique
	private List<TextureAtlasSprite> pathtracer$atlasSprites;
	@Unique
	private List<TextureAtlasSprite> pathtracer$animatedSprites;

	@Shadow
	public abstract void scheduleRebuild(int x, int y, int z, boolean playerChanged);

	@Shadow
	private RenderSection getRenderSection(int x, int y, int z) {
		throw new AssertionError();
	}

	/** Field initializers in this mixin do not reach Sodium's constructor. */
	@Inject(method = "<init>", at = @At("RETURN"))
	private void pathtracer$init(CallbackInfo ci) {
		pathtracer$withoutGeometry = new LongOpenHashSet();
	}

	@Inject(method = "createRebuildTask", at = @At("RETURN"))
	private void pathtracer$chooseGeometry(RenderSection section, int frame, boolean blocking, long time,
			CallbackInfoReturnable<ChunkBuilderMeshingTask> cir) {
		long key = SectionPos.asLong(section.getChunkX(), section.getChunkY(), section.getChunkZ());
		if (cir.getReturnValue() != null && PathTracer.get().isActive()) {
			((GeometrySkippingTask) cir.getReturnValue()).pathtracer$skipGeometry();
			pathtracer$withoutGeometry.add(key);
		} else {
			pathtracer$withoutGeometry.remove(key);
		}
	}

	/** Checked every frame so that any way of leaving path tracing restores the terrain, not only F7. */
	@Inject(method = "updateChunks", at = @At("HEAD"))
	private void pathtracer$restoreGeometry(Viewport viewport, boolean immediate, CallbackInfo ci) {
		if (pathtracer$withoutGeometry.isEmpty() || PathTracer.get().isActive()) return;

		var keys = pathtracer$withoutGeometry.iterator();
		while (keys.hasNext()) {
			long key = keys.nextLong();
			int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
			RenderSection section = getRenderSection(x, y, z);
			// Sodium ignores rebuild requests until the first build lands, so keep those for a later frame.
			if (section != null && !section.isBuilt()) continue;
			if (section != null) scheduleRebuild(x, y, z, false);
			keys.remove();
		}
	}

	@Inject(method = "onSectionRemoved", at = @At("HEAD"))
	private void pathtracer$forgetSection(int x, int y, int z, CallbackInfo ci) {
		pathtracer$withoutGeometry.remove(SectionPos.asLong(x, y, z));
	}

	/** Sodium animates only the textures found in visible geometry; without geometry, water and lava would freeze. */
	@Inject(method = "tickVisibleRenders", at = @At("HEAD"))
	private void pathtracer$animateTextures(CallbackInfo ci) {
		if (!PathTracer.get().isActive()) return;

		var atlas = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
		List<TextureAtlasSprite> sprites = ((TextureAtlasAccessor) atlas).pathtracer$sprites();
		if (sprites != pathtracer$atlasSprites) {
			pathtracer$atlasSprites = sprites;
			pathtracer$animatedSprites = sprites.stream().filter(SpriteUtil.INSTANCE::hasAnimation).toList();
		}
		for (TextureAtlasSprite sprite : pathtracer$animatedSprites) SpriteUtil.INSTANCE.markSpriteActive(sprite);
	}
}
