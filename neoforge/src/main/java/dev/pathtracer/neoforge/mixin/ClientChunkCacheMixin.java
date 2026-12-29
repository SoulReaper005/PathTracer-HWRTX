package dev.pathtracer.neoforge.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.pathtracer.mc.PathTracer;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * NeoForge posts no unload event when a new chunk overwrites an old one (after a teleport) or when the render
 * distance shrinks. Without these, such chunks would stay in the acceleration structure. Fabric API reports both.
 */
@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCacheMixin {
	@Shadow @Final private ClientLevel level;

	@Inject(method = "replaceWithPacketData", at = @At(value = "NEW", target = "net/minecraft/world/level/chunk/LevelChunk"))
	private void pathtracer$unloadReplaced(int x, int z, ClientboundLevelChunkPacketData data,
											 CallbackInfoReturnable<LevelChunk> cir, @Local LevelChunk replaced) {
		if (replaced != null) PathTracer.get().onChunkUnload(level, replaced);
	}

	@ModifyExpressionValue(method = "updateViewRadius", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/multiplayer/ClientChunkCache$Storage;inRange(II)Z"))
	private boolean pathtracer$unloadOutOfRange(boolean kept, @Local LevelChunk chunk) {
		if (!kept) PathTracer.get().onChunkUnload(level, chunk);
		return kept;
	}
}
