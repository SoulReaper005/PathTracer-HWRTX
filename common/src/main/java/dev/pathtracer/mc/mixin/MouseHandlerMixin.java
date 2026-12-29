package dev.pathtracer.mc.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * For automated tests: -Dpathtracer.noGrab=true leaves the cursor to the desktop.
 * Minecraft only turns the camera while the mouse is grabbed, so this also disables mouse look.
 */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {
	@Unique private static final boolean pathtracer$noGrab = Boolean.getBoolean("pathtracer.noGrab");

	@Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
	private void pathtracer$keepCursorFree(CallbackInfo ci) {
		if (pathtracer$noGrab) ci.cancel();
	}
}
