package dev.pathtracer.core.render;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import dev.pathtracer.core.vk.Vk;
import it.unimi.dsi.fastutil.longs.LongList;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.concurrent.locks.LockSupport;

import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.KHRSynchronization2.vkCmdPipelineBarrier2KHR;
import static org.lwjgl.vulkan.VK13.*;

public final class FrameGeneration implements AutoCloseable {
	private static volatile long presented;
	private static volatile long skipped;
	private static long previousSample;
	private static int generatedFps;
	private final VkDevice device;
	private final long[] acquire = new long[VulkanCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
	private int pending = -1;
	private long previous;
	private long period;

	public FrameGeneration(VkDevice device) {
		this.device = device;
	}

	public static long presented() {
		return presented;
	}

	public static void sampleFps() {
		long current = presented;
		generatedFps = (int) (current - previousSample);
		previousSample = current;
	}

	public static int generatedFps() {
		return generatedFps;
	}

	public static long skipped() {
		return skipped;
	}

	public boolean acquire(VulkanCommandEncoder encoder, long submit, long swapchain, long[] ready) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int slot = (int) (submit % acquire.length);
			if (acquire[slot] == 0L) {
				var ptr = stack.mallocLong(1);
				Vk.check(vkCreateSemaphore(device, VkSemaphoreCreateInfo.calloc(stack).sType$Default(), null, ptr), "generation semaphore");
				acquire[slot] = ptr.get(0);
			}

			var index = stack.mallocInt(1);
			int result = vkAcquireNextImageKHR(device, swapchain, 0L, acquire[slot], 0L, index);
			if (result != VK_SUCCESS && result != VK_SUBOPTIMAL_KHR) {
				if (result < 0 && result != VK_ERROR_OUT_OF_DATE_KHR) {
					Vk.check(result, "generation acquire");
				}

				skipped++;
				return false;
			}

			pending = index.get(0);
			encoder.waitSemaphore(acquire[slot], 0L, VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT);
			encoder.signalSemaphore(ready[pending], 0L, VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT);
			return true;
		}
	}

	public void blit(VkCommandBuffer cb, long source, LongList images, VkImageBlit.Buffer regions, int filter) {
		long image = images.getLong(pending);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var barrier = VkImageMemoryBarrier2.calloc(1, stack).sType$Default().image(image)
					.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
					.oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
					.dstStageMask(VK_PIPELINE_STAGE_2_BLIT_BIT).dstAccessMask(VK_ACCESS_2_TRANSFER_WRITE_BIT);
			barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
			var dependency = VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(barrier);
			vkCmdPipelineBarrier2KHR(cb, dependency);
			vkCmdBlitImage(cb, source, VK_IMAGE_LAYOUT_GENERAL, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions, filter);
			barrier.oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR)
					.srcStageMask(VK_PIPELINE_STAGE_2_BLIT_BIT).srcAccessMask(VK_ACCESS_2_TRANSFER_WRITE_BIT)
					.dstStageMask(VK_PIPELINE_STAGE_2_NONE).dstAccessMask(0L);
			vkCmdPipelineBarrier2KHR(cb, dependency);
		}
	}

	public int present(VkQueue queue, long swapchain, long[] ready) {
		if (pending < 0) {
			previous = 0L;
			period = 0L;
			return VK_SUCCESS;
		}

		int index = pending;
		pending = -1;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var info = VkPresentInfoKHR.calloc(stack).sType$Default().pWaitSemaphores(stack.longs(ready[index]))
					.swapchainCount(1).pSwapchains(stack.longs(swapchain)).pImageIndices(stack.ints(index));
			long start = System.nanoTime();
			int result = vkQueuePresentKHR(queue, info);
			if (result < 0) return result;
			presented++;

			long interval = start - previous;
			previous = start;
			if (interval > 0 && interval < 80_000_000L) {
				period = period == 0 ? interval : (period * 7 + interval) / 8;
				long delay = Math.min(period / 2, 12_000_000L) - (System.nanoTime() - start);
				if (delay > 0) LockSupport.parkNanos(delay);
			}

			return result;
		}
	}

	@Override
	public void close() {
		for (long semaphore : acquire) {
			if (semaphore != 0L) vkDestroySemaphore(device, semaphore, null);
		}
	}
}
