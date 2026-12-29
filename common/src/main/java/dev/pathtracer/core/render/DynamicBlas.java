package dev.pathtracer.core.render;

import dev.pathtracer.core.vk.Buf;
import dev.pathtracer.core.vk.FrameRing;
import dev.pathtracer.core.vk.Vk;
import dev.pathtracer.core.vk.VkCtx;
import dev.pathtracer.core.world.SectionMeshData;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK12.*;

public final class DynamicBlas implements AutoCloseable {
	private final VkCtx ctx;
	private final FrameRing ring;
	private final Buf indexBuffer;
	private final int maxQuads;

	private final Buf[] data = new Buf[FrameRing.SLOTS];
	private final Buf[] blasBuf = new Buf[FrameRing.SLOTS];
	private final Buf[] scratch = new Buf[FrameRing.SLOTS];
	private final long[] blas = new long[FrameRing.SLOTS];
	private final long[] blasAddress = new long[FrameRing.SLOTS];
	private final int[] capacity = new int[FrameRing.SLOTS];

	public int quadCount;
	public long dataAddress;
	public long address;

	public DynamicBlas(VkCtx ctx, FrameRing ring, Buf sharedIndexBuffer, int maxQuads) {
		this.ctx = ctx;
		this.ring = ring;
		this.indexBuffer = sharedIndexBuffer;
		this.maxQuads = maxQuads;
	}

	public void prepareCapacity(int quads) {
		for (int slot = 0; slot < FrameRing.SLOTS; slot++) ensure(slot, Math.min(quads, maxQuads));
	}

	public long map(int slot, int quads) {
		quads = Math.min(quads, maxQuads);
		ensure(slot, quads);
		return data[slot].mapped;
	}

	public void setQuadCount(int slot, int quads) {
		quadCount = Math.min(quads, maxQuads);
		if (quadCount == 0) return;

		dataAddress = data[slot].address;
		address = blasAddress[slot];
	}

	public static void buildLayers(VkCommandBuffer cb, int slot, DynamicBlas[] layers) {
		int count = 0;

		for (DynamicBlas layer : layers) {
			if (layer.quadCount > 0) count++;
		}

		if (count == 0) return;

		try (MemoryStack stack = MemoryStack.stackPush()) {
			var infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(count, stack);
			var ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(count, stack);
			var pointers = stack.mallocPointer(count);
			int i = 0;

			for (DynamicBlas layer : layers) {
				if (layer.quadCount == 0) continue;

				layer.describeBuild(stack, slot, infos.get(i));
				ranges.get(i).primitiveCount(layer.quadCount * 2);
				pointers.put(i, ranges.address(i));
				i++;
			}

			vkCmdBuildAccelerationStructuresKHR(cb, infos, pointers);
		}
	}

	private void describeBuild(MemoryStack stack, int slot, VkAccelerationStructureBuildGeometryInfoKHR info) {
		var geo = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
				.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
				.flags(VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
		geo.geometry().triangles().sType$Default()
				.vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
				.vertexStride(12)
				.maxVertex(quadCount * 4 - 1)
				.indexType(VK_INDEX_TYPE_UINT32);
		geo.geometry().triangles().vertexData().deviceAddress(dataAddress);
		geo.geometry().triangles().indexData().deviceAddress(indexBuffer.address);
		info.sType$Default()
				.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
				.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR)
				.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
				.dstAccelerationStructure(blas[slot])
				.geometryCount(1)
				.pGeometries(geo);
		info.scratchData().deviceAddress(Vk.alignUp(scratch[slot].address, ctx.asScratchAlignment));
	}

	private void ensure(int slot, int quads) {
		if (capacity[slot] >= quads && blas[slot] != 0) return;
		int cap = Math.min(maxQuads, Math.max(256, Integer.highestOneBit(Math.max(quads - 1, 1)) << 1));
		final long old = blas[slot];
		if (old != 0) ring.retire(() -> vkDestroyAccelerationStructureKHR(ctx.device, old, null));
		ring.retire(data[slot]);
		ring.retire(blasBuf[slot]);
		ring.retire(scratch[slot]);
		data[slot] = Buf.dynamic(ctx, (long) cap * (2 * SectionMeshData.POS_BYTES + SectionMeshData.FLOAT_UV_BYTES + SectionMeshData.INFO_BYTES),
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureGeometryKHR.Buffer geo = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
					.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR);
			geo.geometry().triangles().sType$Default()
					.vertexFormat(VK_FORMAT_R32G32B32_SFLOAT).vertexStride(12).maxVertex(cap * 4 - 1).indexType(VK_INDEX_TYPE_UINT32);
			VkAccelerationStructureBuildGeometryInfoKHR info = VkAccelerationStructureBuildGeometryInfoKHR.calloc(stack).sType$Default()
					.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
					.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR)
					.geometryCount(1)
					.pGeometries(geo);
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(ctx.device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, stack.ints(cap * 2), sizes);
			blasBuf[slot] = Buf.device(ctx, sizes.accelerationStructureSize(), VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR);
			scratch[slot] = Buf.device(ctx, sizes.buildScratchSize() + ctx.asScratchAlignment, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
			LongBuffer p = stack.mallocLong(1);
			Vk.check(vkCreateAccelerationStructureKHR(ctx.device, VkAccelerationStructureCreateInfoKHR.calloc(stack).sType$Default()
					.buffer(blasBuf[slot].handle).size(sizes.accelerationStructureSize())
					.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR), null, p), "vkCreateAccelerationStructureKHR(dynamic)");
			blas[slot] = p.get(0);
			blasAddress[slot] = vkGetAccelerationStructureDeviceAddressKHR(ctx.device,
					VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack).sType$Default().accelerationStructure(blas[slot]));
		}
		capacity[slot] = cap;
	}

	public long memoryBytes() {
		long total = 0;
		for (int s = 0; s < FrameRing.SLOTS; s++) {
			if (data[s] != null) total += data[s].size;
			if (blasBuf[s] != null) total += blasBuf[s].size;
			if (scratch[s] != null) total += scratch[s].size;
		}
		return total;
	}

	@Override
	public void close() {
		for (int s = 0; s < FrameRing.SLOTS; s++) {
			if (blas[s] != 0) vkDestroyAccelerationStructureKHR(ctx.device, blas[s], null);
			if (data[s] != null) data[s].close();
			if (blasBuf[s] != null) blasBuf[s].close();
			if (scratch[s] != null) scratch[s].close();
		}
	}
}
