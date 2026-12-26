package dev.pathtracer.mc.mixin;

import dev.pathtracer.core.render.FrameGeneration;
import net.minecraft.client.Minecraft;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftFpsMixin {
	@Inject(method = "renderFrame", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Minecraft;fps:I",
			opcode = Opcodes.PUTSTATIC))
	private void pathtracer$sampleGeneratedFrames(boolean advanceGameTime, CallbackInfo ci) {
		FrameGeneration.sampleFps();
	}
}
