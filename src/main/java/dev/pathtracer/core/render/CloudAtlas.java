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
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.lwjgl.vulkan.VK13.*;

final class CloudAtlas implements AutoCloseable {
	private static final int MAP_BYTES = 8 + CloudPool.SIDE * CloudPool.SIDE * 4;
	private static final int TILE_BYTES = 128 * 72 * 128 / 2;
	private final CloudPool pool = new CloudPool();
	private final Buf[] maps = new Buf[FrameRing.SLOTS];
	private final Map<Integer, CompletableFuture<byte[]>> loads = new HashMap<>();
	private final boolean compressed;
	final VolumeTexture texture;

	CloudAtlas(VkCtx ctx, FrameRing ring) {
		compressed = supportsBc4(ctx);
		int format = compressed ? VK_FORMAT_BC4_UNORM_BLOCK : VK_FORMAT_R8_UNORM;
		int rows = compressed ? 18 : 72;
		int pitch = compressed ? 256 : 128;
		byte[] data = new byte[CloudPool.SLOTS * rows * pitch * 128];

		for (int slot = 0; slot < CloudPool.SLOTS; slot++) {
			byte[] tile = read(pool.shape(slot));

			for (int z = 0; z < 128; z++) {
				for (int y = 0; y < rows; y++) {
					int row = (z * 8 + slot / 8) * rows + y;
					System.arraycopy(tile, (z * rows + y) * pitch, data, (row * 8 + slot % 8) * pitch, pitch);
				}
			}
		}

		texture = new VolumeTexture(ctx, ring, data, 1024, 576, 128, format);

		PathTracerClient.LOGGER.info("Cloud pool: 64 slots, {} MiB payload, {}", data.length >> 20, compressed ? "BC4" : "R8");

		try {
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
					&& info.maxExtent().width() >= 1024 && info.maxExtent().height() >= 576 && info.maxExtent().depth() >= 128;
		}
	}

	private byte[] read(int id) {
		byte[] data = VolumeTexture.read("/assets/pathtracer/luts/clouds/" + id + ".bc4.gz", TILE_BYTES);
		if (compressed) return data;

		ByteBuffer blocks = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
		byte[] pixels = new byte[TILE_BYTES * 2];

		for (int i = 0; blocks.hasRemaining(); i++) {
			long word = blocks.getLong();
			int high = (int) word & 255;
			int low = (int) (word >>> 8) & 255;
			int start = i / 32 * 512 + i % 32 * 4;

			for (int j = 0; j < 16; j++) {
				int index = (int) (word >>> (16 + 3 * j)) & 7;
				int weight = index == 0 ? 0 : index == 1 ? 7 : index - 1;
				pixels[start + j / 4 * 128 + j % 4] = (byte) ((high * (7 - weight) + low * weight + 3) / 7);
			}
		}

		return pixels;
	}

	long prepare(VkCommandBuffer cb, int frame, FrameParams f, int ax, int az) {
		if (f.cloudMode == 0 || f.dimension != 0) return 0L;

		int x = (int) Math.floor((f.camX + f.cloudDrift) / CloudPool.CELL);
		int z = (int) Math.floor((f.camZ + 3.96) / CloudPool.CELL);
		int[] cells = pool.update(x, z);

		for (int slot = 0; slot < CloudPool.SLOTS; slot++) {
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
