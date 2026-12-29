package dev.pathtracer.mc.compat.mixin;

import dev.pathtracer.mc.PathTracer;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = SodiumWorldRenderer.class, remap = false)
public class SodiumWorldRendererMixin {
	@Inject(method = "scheduleRebuildForChunk(IIIZ)V", at = @At("HEAD"))
	private void pathtracer$sectionDirty(int x, int y, int z, boolean playerChanged, CallbackInfo ci) {
		PathTracer.get().world().markDirty(x, y, z, playerChanged);
	}
}
