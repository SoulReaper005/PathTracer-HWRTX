package dev.pathtracer.mc.mixin;

import dev.pathtracer.mc.PathTracer;
import dev.pathtracer.mc.entity.ItemLights;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.util.LightCoordsUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(FirstPersonHandsAndItemsRenderer.class)
public class FirstPersonHandsAndItemsRendererMixin {
	/** Minecraft draws the hands itself, with the light of the world only. */
	@ModifyVariable(method = "submitArmWithItem", at = @At("HEAD"), argsOnly = true)
	private int pathtracer$lightHands(int lightCoords, PlayerRenderState player, FirstPersonHandsAndItemsRenderState hands) {
		if (!PathTracer.get().isActive()) return lightCoords;
		int level = Math.max(ItemLights.emission(hands.mainHandItem), ItemLights.emission(hands.offHandItem));
		return LightCoordsUtil.withBlock(lightCoords, Math.max(LightCoordsUtil.block(lightCoords), level));
	}
}
