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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.zip.GZIPInputStream;

import static org.lwjgl.vulkan.VK13.*;

final class CloudAtlas implements AutoCloseable {
	private static final int MAP_BYTES = 8 + CloudPool.SIDE * CloudPool.SIDE * 4;
	static final int SIZE = 384;
	static final int HEIGHT = 216;
	private static final int TILE_BYTES = SIZE * HEIGHT * SIZE / 2;
	private final CloudPool pool = new CloudPool();
	private final Buf[] maps = new Buf[FrameRing.SLOTS];
	private final Map<Integer, CompletableFuture<byte[]>> loads = new HashMap<>();
	private final Path directory = Path.of(System.getProperty("pathtracer.cloudShapes", "cloud-shapes"));
	private int refreshSlot = CloudPool.SLOTS;
	private final boolean compressed;
	final VolumeTexture texture;

	CloudAtlas(VkCtx ctx, FrameRing ring) {
		compressed = supportsBc4(ctx);
		int format = compressed ? VK_FORMAT_BC4_UNORM_BLOCK : VK_FORMAT_R8_UNORM;
		int rows = compressed ? HEIGHT / 4 : HEIGHT;
		int pitch = compressed ? SIZE * 2 : SIZE;
		int bytes = CloudPool.SLOTS * rows * pitch * SIZE;
		texture = new VolumeTexture(ctx, ring, bytes, SIZE * 8, HEIGHT * 8, SIZE, format);

		try {
			ByteBuffer data = texture.stagingBuffer(bytes);

			for (int slot = 0; slot < CloudPool.SLOTS; slot++) {
				byte[] tile = read(pool.shape(slot));

				for (int z = 0; z < SIZE; z++) {
					for (int y = 0; y < rows; y++) {
						int row = (z * 8 + slot / 8) * rows + y;
						data.put((row * 8 + slot % 8) * pitch, tile, (z * rows + y) * pitch, pitch);
					}
				}
			}

			PathTracerClient.LOGGER.info("Cloud pool: 64 slots, {} MiB payload, {}", bytes >> 20, compressed ? "BC4" : "R8");

			for (int i = 0; i < maps.length; i++) {
				maps[i] = Buf.dynamic(ctx, MAP_BYTES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
			}
		} catch (RuntimeException | Error failure) {
			close();
			throw failure;
		}
	}

	private static boolean supportsBc4(VkCtx ctx) {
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
					&& info.maxExtent().width() >= SIZE * 8 && info.maxExtent().height() >= HEIGHT * 8 && info.maxExtent().depth() >= SIZE;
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
			texture.replaceCloud(cb, refreshSlot, load.join());
		} catch (CompletionException e) {
			PathTracerClient.LOGGER.warn("Could not reload cloud slot {}", refreshSlot, e);
		}

		loads.remove(refreshSlot++);
	}

	private byte[] readTile(int id) {
		Path file = directory.resolve(id + ".bc4.gz");

		if (Files.isRegularFile(file)) {
			try (var gzip = new GZIPInputStream(Files.newInputStream(file))) {
				byte[] data = gzip.readNBytes(TILE_BYTES + 1);
				if (data.length != TILE_BYTES) throw new IOException("Invalid cloud tile size");

				return data;
			} catch (IOException e) {
				PathTracerClient.LOGGER.warn("Cannot load {}, using bundled cloud", file, e);
			}
		}

		return VolumeTexture.read("/assets/pathtracer/luts/clouds/" + id + ".bc4.gz", TILE_BYTES);
	}

	private byte[] read(int id) {
		byte[] data = readTile(id);
		if (compressed) return data;

		ByteBuffer blocks = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
		byte[] pixels = new byte[TILE_BYTES * 2];

		for (int i = 0; blocks.hasRemaining(); i++) {
			long word = blocks.getLong();
			int high = (int) word & 255;
			int low = (int) (word >>> 8) & 255;
			int start = i / (SIZE / 4) * SIZE * 4 + i % (SIZE / 4) * 4;

			for (int j = 0; j < 16; j++) {
				int index = (int) (word >>> (16 + 3 * j)) & 7;
				int weight = index == 0 ? 0 : index == 1 ? 7 : index - 1;
				pixels[start + j / 4 * SIZE + j % 4] = (byte) ((high * (7 - weight) + low * weight + 3) / 7);
			}
		}

		return pixels;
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
				texture.replaceCloud(cb, slot, load.join());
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

		texture.close();
	}
}
