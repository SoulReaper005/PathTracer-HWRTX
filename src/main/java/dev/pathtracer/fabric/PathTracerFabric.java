package dev.pathtracer.fabric;

import dev.pathtracer.mc.PathTracer;
import dev.pathtracer.mc.PathTracerClient;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.fabricmc.fabric.api.resource.v1.reloader.ResourceReloaderKeys;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;

public final class PathTracerFabric implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> PathTracer.get().onChunkLoad(level, chunk));
		ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> PathTracer.get().onChunkUnload(level, chunk));
		var resources = ResourceLoader.get(PackType.CLIENT_RESOURCES);
		var shaderReload = Identifier.fromNamespaceAndPath(PathTracerClient.MOD_ID, "render_resources");
		resources.registerReloadListener(shaderReload, (state, prepare, barrier, apply) ->
				PathTracer.get().reloadRenderResources(state.resourceManager(), prepare, barrier, apply));
		resources.addListenerOrdering(ResourceReloaderKeys.Client.ATLAS, shaderReload);
		ClientTickEvents.END_CLIENT_TICK.register(client -> PathTracer.get().warmStartupRenderer(client));
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> PathTracer.get().shutdown());

		PathTracerClient.LOGGER.info("[{}] client initialized (F7 toggle, F8 reload shader pack)", PathTracerClient.MOD_ID);
	}
}
