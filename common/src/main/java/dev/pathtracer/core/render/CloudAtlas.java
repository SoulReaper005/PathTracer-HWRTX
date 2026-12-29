package dev.pathtracer.core.render;

import dev.pathtracer.core.vk.Buf;
import dev.pathtracer.core.vk.FrameRing;
import dev.pathtracer.core.vk.VkCtx;
import dev.pathtracer.mc.PathTracerClient;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageFormatProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.IntStream;

import static org.lwjgl.vulkan.VK13.*;

final class CloudAtlas implements AutoCloseable {
	private static final int MAP_BYTES = 8 + CloudPool.SIDE * CloudPool.SIDE * 4;
	private final CloudPool pool = new CloudPool();
	private final CloudTiles tiles = new CloudTiles();
	private final Buf[] maps = new Buf[FrameRing.SLOTS];
	private final Map<Integer, CompletableFuture<CloudTiles.Tile>> loads = new HashMap<>();
	private int refreshSlot = CloudPool.SLOTS;
	private final boolean compressed;
	final VolumeTexture near;
	final VolumeTexture distant;

	CloudAtlas(VkCtx ctx, FrameRing ring) {
		compressed = supportsBc4(ctx, CloudTiles.NEAR);
		near = createPool(ctx, ring, CloudTiles.NEAR);

		try {
			distant = createPool(ctx, ring, CloudTiles.DISTANT);
		} catch (RuntimeException | Error failure) {
			near.close();
			throw failure;
		}

		try {
			long started = System.nanoTime();
			ByteBuffer nearData = near.stagingBuffer(poolBytes(CloudTiles.NEAR));
			ByteBuffer distantData = distant.stagingBuffer(poolBytes(CloudTiles.DISTANT));
			// Each slot writes its own rows, so the tiles can be decoded and copied in parallel.
			IntStream.range(0, CloudPool.SLOTS).parallel().forEach(slot -> {
				var tile = read(pool.shape(slot));
				copyTile(nearData, CloudTiles.NEAR, slot, tile.near());
				copyTile(distantData, CloudTiles.DISTANT, slot, tile.distant());
			});
			PathTracerClient.LOGGER.info("Cloud pool: 64 slots, {} MiB of VRAM, {}, loaded in {} ms",
					(near.allocatedBytes() + distant.allocatedBytes()) >> 20, compressed ? "BC4" : "R8",
					(System.nanoTime() - started) / 1_000_000);

			for (int i = 0; i < maps.length; i++) {
				maps[i] = Buf.dynamic(ctx, MAP_BYTES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
			}
		} catch (RuntimeException | Error failure) {
			close();
			throw failure;
		}
	}

	private VolumeTexture createPool(VkCtx ctx, FrameRing ring, CloudTiles.Dims dims) {
		return new VolumeTexture(ctx, ring, poolBytes(dims), dims.size() * 8, dims.height() * 8, dims.size(),
				compressed ? VK_FORMAT_BC4_UNORM_BLOCK : VK_FORMAT_R8_UNORM);
	}

	private int poolBytes(CloudTiles.Dims dims) {
		return CloudPool.SLOTS * dims.blockBytes() * (compressed ? 1 : 2);
	}

	private void copyTile(ByteBuffer data, CloudTiles.Dims dims, int slot, byte[] tile) {
		int rows = compressed ? dims.height() / 4 : dims.height();
		int pitch = compressed ? dims.size() * 2 : dims.size();

		for (int z = 0; z < dims.size(); z++) {
			for (int y = 0; y < rows; y++) {
				int row = (z * 8 + slot / 8) * rows + y;
				data.put((row * 8 + slot % 8) * pitch, tile, (z * rows + y) * pitch, pitch);
			}
		}
	}

	private static boolean supportsBc4(VkCtx ctx, CloudTiles.Dims dims) {
		if (Boolean.getBoolean("luxelwave.disableCloudBC4")) return false;

		try (MemoryStack stack = MemoryStack.stackPush()) {
			var features = VkPhysicalDeviceFeatures.malloc(stack);
			vkGetPhysicalDeviceFeatures(ctx.physicalDevice, features);
			if (!features.textureCompressionBC()) return false;

			var props = VkFormatProperties.malloc(stack);
			vkGetPhysicalDeviceFormatProperties(ctx.physicalDevice, VK_FORMAT_BC4_UNORM_BLOCK, props);
			if ((props.optimalTilingFeatures() & VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) == 0) return false;

			var info = VkImageFormatProperties.malloc(stack);
			return vkGetPhysicalDeviceImageFormatProperties(ctx.physicalDevice, VK_FORMAT_BC4_UNORM_BLOCK, VK_IMAGE_TYPE_3D,
					VK_IMAGE_TILING_OPTIMAL, VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, 0, info) == VK_SUCCESS
					&& info.maxExtent().width() >= dims.size() * 8 && info.maxExtent().height() >= dims.height() * 8 && info.maxExtent().depth() >= dims.size();
		}
	}

	void reload() {
		loads.clear();
		refreshSlot = 0;
	}

	private void refreshTiles(VkCommandBuffer cb) {
		while (loads.size() < 4 && refreshSlot + loads.size() < CloudPool.SLOTS) {
			int slot = refreshSlot + loads.size();
			int id = pool.shape(slot);
			loads.put(slot, CompletableFuture.supplyAsync(() -> read(id)));
		}

		var load = loads.get(refreshSlot);
		if (!load.isDone()) return;

		try {
			replace(cb, refreshSlot, load.join());
		} catch (CompletionException e) {
			PathTracerClient.LOGGER.warn("Could not reload cloud slot {}", refreshSlot, e);
		}

		loads.remove(refreshSlot++);
	}

	private void replace(VkCommandBuffer cb, int slot, CloudTiles.Tile tile) {
		near.replaceTile(cb, slot, CloudTiles.NEAR.size(), CloudTiles.NEAR.height(), tile.near());
		distant.replaceTile(cb, slot, CloudTiles.DISTANT.size(), CloudTiles.DISTANT.height(), tile.distant());
	}

	private CloudTiles.Tile read(int id) {
		var tile = tiles.read(id);
		if (compressed) return tile;

		return new CloudTiles.Tile(CloudTiles.decodeBc4(tile.near(), CloudTiles.NEAR.size()),
				CloudTiles.decodeBc4(tile.distant(), CloudTiles.DISTANT.size()));
	}

	boolean needsUpload() {
		return near.needsUpload() || distant.needsUpload();
	}

	void upload(VkCommandBuffer cb) {
		near.upload(cb);
		distant.upload(cb);
	}

	long prepare(VkCommandBuffer cb, int frame, FrameParams f, int ax, int az) {
		if (f.cloudMode == 0 || f.dimension != 0) return 0L;

		int x = (int) Math.floor((f.camX + f.cloudDrift) / CloudPool.CELL);
		int z = (int) Math.floor((f.camZ + 3.96) / CloudPool.CELL);
		int[] cells = pool.update(x, z);

		if (refreshSlot < CloudPool.SLOTS) {
			refreshTiles(cb);
		}

		for (int slot = 0; refreshSlot == CloudPool.SLOTS && slot < CloudPool.SLOTS; slot++) {
			int id = pool.pending(slot);
			if (id < 0) continue;

			var load = loads.get(slot);

			if (load == null) {
				loads.put(slot, CompletableFuture.supplyAsync(() -> read(id)));
			} else if (load.isDone()) {
				replace(cb, slot, load.join());
				pool.uploaded(slot);
				PathTracerClient.LOGGER.debug("Cloud slot {} loaded shape {}", slot, id);
				loads.remove(slot);
				break;
			}
		}

		Buf map = maps[frame];
		var buffer = MemoryUtil.memByteBuffer(map.mapped, MAP_BYTES);
		buffer.putFloat((float) (ax + f.cloudDrift - x * CloudPool.CELL));
		buffer.putFloat((float) (az + 3.96 - z * CloudPool.CELL));
		buffer.asIntBuffer().put(cells);
		return map.address;
	}

	@Override
	public void close() {
		for (Buf map : maps) {
			if (map != null) map.close();
		}

		near.close();
		distant.close();
	}
}
