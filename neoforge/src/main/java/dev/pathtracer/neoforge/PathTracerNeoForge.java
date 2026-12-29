package dev.pathtracer.neoforge;

import dev.pathtracer.mc.PathTracer;
import dev.pathtracer.mc.PathTracerClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.lifecycle.ClientStoppingEvent;
import net.neoforged.neoforge.client.resources.VanillaClientListeners;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;

@Mod(value = PathTracerClient.MOD_ID, dist = Dist.CLIENT)
public final class PathTracerNeoForge {
	public PathTracerNeoForge(IEventBus modBus) {
		// The integrated server posts chunk events too, from its own thread.
		NeoForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
			if (event.getLevel() instanceof ClientLevel level && event.getChunk() instanceof LevelChunk chunk) {
				PathTracer.get().onChunkLoad(level, chunk);
			}
		});
		// Covers chunks the server unloads. ClientChunkCacheMixin covers those the client discards by itself.
		NeoForge.EVENT_BUS.addListener((ChunkEvent.Unload event) -> {
			if (event.getLevel() instanceof ClientLevel level && event.getChunk() instanceof LevelChunk chunk) {
				PathTracer.get().onChunkUnload(level, chunk);
			}
		});
		NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> PathTracer.get().warmStartupRenderer(Minecraft.getInstance()));
		NeoForge.EVENT_BUS.addListener((ClientStoppingEvent event) -> PathTracer.get().shutdown());
		modBus.addListener((AddClientReloadListenersEvent event) -> {
			var shaderReload = Identifier.fromNamespaceAndPath(PathTracerClient.MOD_ID, "render_resources");
			event.addListener(shaderReload, (state, prepare, barrier, apply) ->
					PathTracer.get().reloadRenderResources(state.resourceManager(), prepare, barrier, apply));
			event.addDependency(VanillaClientListeners.ATLASES, shaderReload);
		});

		PathTracerClient.LOGGER.info("[{}] client initialized (F7 toggle, F8 reload shader pack)", PathTracerClient.MOD_ID);
	}
}
