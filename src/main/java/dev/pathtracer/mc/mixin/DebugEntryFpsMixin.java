package dev.pathtracer.mc.mixin;

import dev.pathtracer.core.render.FrameGeneration;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.debug.DebugEntryFps;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(DebugEntryFps.class)
public abstract class DebugEntryFpsMixin {
	@ModifyArg(method = "display", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/gui/components/debug/DebugScreenDisplayer;addPriorityLine(Ljava/lang/String;)V"))
	private String pathtracer$showGeneratedFrames(String line) {
		int generated = FrameGeneration.generatedFps();
		if (generated == 0) return line;

		int total = Minecraft.getInstance().getFps() + generated;
		return total + " fps (+" + generated + " FG) | " + line;
	}
}
