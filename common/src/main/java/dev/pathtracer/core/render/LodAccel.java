package dev.pathtracer.core.render;

import dev.pathtracer.core.vk.Buf;
import dev.pathtracer.core.vk.FrameRing;
import dev.pathtracer.core.vk.Vk;
import dev.pathtracer.core.vk.VkCtx;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.KHRSynchronization2.*;
import static org.lwjgl.vulkan.VK13.*;

/**
 * Acceleration structures for distant terrain that another mod supplies. They are separate from the chunk sections in
 * {@link AccelManager}, which writes their instances into its TLAS.
 *
 * <p>LOD quads are axis-aligned and have one color, so shading needs only 8 bytes per quad. Vertex positions exist on
 * the GPU just for the BLAS build.
 */
public final class LodAccel implements AutoCloseable {
	/** Set in the packedUV field of a section entry. geometry.glsl has the same bit. */
	static final int LOD_ENTRY = 1 << 31;
	public static final int POSITION_BYTES = 48;
	public static final int INFO_BYTES = 8;
	private static final int MAX_QUADS_PER_FRAME = Integer.getInteger("luxelwave.lodQuadsPerFrame", 1 << 16);
	private static final int MAX_BUILDS_PER_FRAME = 128;
	private static final int MAX_COMPACTIONS_PER_FRAME = 256;
	private static final int BUILD_FLAGS = VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR
			| VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_COMPACTION_BIT_KHR;

	/** One vertex buffer's worth of quads. All methods belong to the render thread. */
	public final class Mesh {
		private final int mask;
		private long upload;
		private int uploadCapacity;
		private int quadCount;
		private int revision;
		private Buf info;
		private Buf blasBuffer;
		private long blas, blasAddress;
		private long compactedBytesSaved;
		private Section section;
		private boolean released;

		private Mesh(boolean translucent) {
			mask = translucent ? AccelManager.MASK_LOD_TRANSLUCENT : AccelManager.MASK_TERRAIN;
		}

		/**
		 * Takes ownership of memory from MemoryUtil that holds {@code capacity} quads of positions (four vec3 each),
		 * followed by the infos (two uints each).
		 */
		public void upload(long memory, int capacity, int quads) {
			if (released || closed) {
				MemoryUtil.nmemFree(memory);
				return;
			}
			freeUpload();
			freeGpu();
			if (quads == 0) {
				quadCount = 0;
				MemoryUtil.nmemFree(memory);
				return;
			}
			upload = memory;
			uploadCapacity = capacity;
			quadCount = quads;
			pendingQuads += quads;
			meshes.add(this);
			pending.add(this);
		}

		public int quadCount() {
			return quadCount;
		}

		/** The GPU data stays for as long as the section is still shown in place of one that is not built yet. */
		public void release() {
			released = true;
			freeUpload();
			if (section == null || !section.shown) free();
		}

		private boolean ready() {
			return quadCount == 0 || blas != 0;
		}

		private void freeUpload() {
			if (upload == 0) return;
			MemoryUtil.nmemFree(upload);
			upload = 0;
			pendingQuads -= quadCount;
		}

		private void freeGpu() {
			if (info == null) return;
			ring.retire(info);
			retireBlas(blas, blasBuffer);
			builtQuads -= quadCount;
			if (mask == AccelManager.MASK_LOD_TRANSLUCENT) translucentQuads -= quadCount;
			infoBytes -= info.size;
			blasBytes -= blasBuffer.size;
			savedBytes -= compactedBytesSaved;
			info = blasBuffer = null;
			blas = blasAddress = compactedBytesSaved = 0;
		}

		private void free() {
			freeUpload();
			freeGpu();
			meshes.remove(this);
		}
	}

	/** A square of terrain that is shown or hidden as a whole. */
	public static final class Section {
		private final int minX, minY, minZ, width;
		private final Mesh[] meshes;
		private boolean shown;
		private long activeFrame;
		private LodCoverage.Overlap overlap = LodCoverage.Overlap.NONE;

		public Section(int minX, int minY, int minZ, int width, List<Mesh> meshes) {
			this.minX = minX;
			this.minY = minY;
			this.minZ = minZ;
			this.width = width;
			this.meshes = meshes.toArray(Mesh[]::new);
			for (Mesh mesh : this.meshes) mesh.section = this;
		}

		private boolean ready() {
			for (Mesh mesh : meshes) if (!mesh.ready()) return false;
			return true;
		}

		private boolean overlaps(Section other) {
			return minX < other.minX + other.width && other.minX < minX + width
					&& minZ < other.minZ + other.width && other.minZ < minZ + width;
		}
	}

	private final VkCtx ctx;
	private final FrameRing ring;
	private final Buf indexBuffer;
	private final LodCoverage coverage;
	private final Set<Mesh> meshes = Collections.newSetFromMap(new IdentityHashMap<>());
	private final ArrayDeque<Mesh> pending = new ArrayDeque<>();
	private List<Section> submitted = List.of();
	private List<Section> shown = List.of();
	private final long[] compactQueries = new long[FrameRing.SLOTS];
	/** The handle tells whether the mesh still has the BLAS that was measured. */
	private record Built(Mesh mesh, long blas, long compactSize) {}

	private final List<List<Built>> queried = new ArrayList<>();
	private final ArrayDeque<Built> compactReady = new ArrayDeque<>();
	private final Buf[] staging = new Buf[FrameRing.SLOTS];
	private final Buf[] vertices = new Buf[FrameRing.SLOTS];
	private final Buf[] scratch = new Buf[FrameRing.SLOTS];
	private long frame;
	private int revision;
	private int instances;
	private long shownQuads, pendingQuads, builtQuads, translucentQuads, infoBytes, blasBytes, savedBytes;
	private boolean closed;

	LodAccel(VkCtx ctx, FrameRing ring, Buf indexBuffer, LodCoverage coverage) {
		this.ctx = ctx;
		this.ring = ring;
		this.indexBuffer = indexBuffer;
		this.coverage = coverage;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var info = VkQueryPoolCreateInfo.calloc(stack).sType$Default()
					.queryType(VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR).queryCount(MAX_BUILDS_PER_FRAME);
			LongBuffer pool = stack.mallocLong(1);
			for (int slot = 0; slot < FrameRing.SLOTS; slot++) {
				Vk.check(vkCreateQueryPool(ctx.device, info, null, pool), "vkCreateQueryPool(LOD compaction)");
				compactQueries[slot] = pool.get(0);
				queried.add(List.of());
			}
		}
	}

	/** Shadow and fog rays pass through translucent meshes. All other rays hit both kinds. */
	public Mesh createMesh(boolean translucent) {
		return new Mesh(translucent);
	}

	/** Sets what the coming frame shows. Without a call, that frame shows no LODs. */
	public void show(List<Section> sections) {
		submitted = sections;
	}

	void build(VkCommandBuffer cb, int slot, boolean visible) {
		frame++;
		compact(cb, slot);
		buildPending(cb, slot);
		selectShown(visible ? submitted : List.of());
		submitted = List.of();

		instances = 0;
		shownQuads = 0;
		for (Section section : shown) {
			section.overlap = coverage.overlap(section.minX, section.minZ, section.width);
			if (section.overlap == LodCoverage.Overlap.FULL) continue;
			for (Mesh mesh : section.meshes) {
				if (mesh.blas == 0) continue;
				instances++;
				shownQuads += mesh.quadCount;
			}
		}
	}

	/** Keeps showing the previous sections wherever a replacement is not built yet, so that no holes open. */
	private void selectShown(List<Section> active) {
		List<Section> waiting = new ArrayList<>();
		List<Section> next = new ArrayList<>(active.size());
		for (Section section : active) {
			section.activeFrame = frame;
			(section.ready() ? next : waiting).add(section);
		}

		List<Section> kept = new ArrayList<>();
		if (!waiting.isEmpty()) {
			for (Section old : shown) {
				if (old.activeFrame == frame) continue;
				for (Section section : waiting) {
					if (!section.overlaps(old)) continue;
					kept.add(old);
					break;
				}
			}
			if (!kept.isEmpty()) {
				next.removeIf(section -> {
					for (Section old : kept) if (old.overlaps(section)) return true;
					return false;
				});
				next.addAll(kept);
			}
		}

		List<Section> previous = shown;
		for (Section section : previous) section.shown = false;
		for (Section section : next) section.shown = true;
		shown = next;
		freeHidden(previous);
	}

	private static void freeHidden(List<Section> sections) {
		for (Section section : sections) {
			if (section.shown) continue;
			for (Mesh mesh : section.meshes) if (mesh.released) mesh.free();
		}
	}

	private void buildPending(VkCommandBuffer cb, int slot) {
		List<Mesh> batch = new ArrayList<>();
		int quads = 0;
		while (!pending.isEmpty() && batch.size() < MAX_BUILDS_PER_FRAME) {
			Mesh mesh = pending.peek();
			if (mesh.upload == 0) {
				pending.remove();
				continue;
			}
			if (!batch.isEmpty() && quads + mesh.quadCount > MAX_QUADS_PER_FRAME) break;
			pending.remove();
			batch.add(mesh);
			quads += mesh.quadCount;
		}
		if (batch.isEmpty()) return;

		long positionBytes = (long) quads * POSITION_BYTES;
		staging[slot] = grow(staging[slot], positionBytes + (long) quads * INFO_BYTES, 0);
		vertices[slot] = grow(vertices[slot], positionBytes,
				VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR);

		int n = batch.size();
		var infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(n);
		var geometries = VkAccelerationStructureGeometryKHR.calloc(n);
		var ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(n);
		PointerBuffer rangePointers = MemoryUtil.memAllocPointer(n);
		LongBuffer handles = MemoryUtil.memAllocLong(n);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			var region = VkBufferCopy.calloc(1, stack);
			long positionOffset = 0, infoOffset = positionBytes;
			for (Mesh mesh : batch) {
				long positions = (long) mesh.quadCount * POSITION_BYTES, info = (long) mesh.quadCount * INFO_BYTES;
				MemoryUtil.memCopy(mesh.upload, staging[slot].mapped + positionOffset, positions);
				MemoryUtil.memCopy(mesh.upload + (long) mesh.uploadCapacity * POSITION_BYTES, staging[slot].mapped + infoOffset, info);
				mesh.freeUpload();
				mesh.info = Buf.device(ctx, info, VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
				vkCmdCopyBuffer(cb, staging[slot].handle, mesh.info.handle, region.srcOffset(infoOffset).dstOffset(0).size(info));
				positionOffset += positions;
				infoOffset += info;
			}
			vkCmdCopyBuffer(cb, staging[slot].handle, vertices[slot].handle, region.srcOffset(0).dstOffset(0).size(positionBytes));
			Vk.barrier(cb, VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT,
					VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR | VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
					VK_ACCESS_2_SHADER_READ_BIT);

			var sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			LongBuffer handle = stack.mallocLong(1);
			long[] scratchOffsets = new long[n];
			long scratchBytes = 0;
			positionOffset = 0;
			for (int i = 0; i < n; i++) {
				Mesh mesh = batch.get(i);
				var geometry = geometries.get(i).sType$Default()
						.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR).flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
				geometry.geometry().triangles().sType$Default()
						.vertexFormat(VK_FORMAT_R32G32B32_SFLOAT).vertexStride(12)
						.maxVertex(mesh.quadCount * 4 - 1).indexType(VK_INDEX_TYPE_UINT32);
				geometry.geometry().triangles().vertexData().deviceAddress(vertices[slot].address + positionOffset);
				geometry.geometry().triangles().indexData().deviceAddress(indexBuffer.address);
				positionOffset += (long) mesh.quadCount * POSITION_BYTES;
				ranges.get(i).primitiveCount(mesh.quadCount * 2);
				rangePointers.put(i, ranges.address(i));

				var info = infos.get(i).sType$Default().type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
						.flags(BUILD_FLAGS).mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
						.geometryCount(1).pGeometries(VkAccelerationStructureGeometryKHR.create(geometries.address(i), 1));
				vkGetAccelerationStructureBuildSizesKHR(ctx.device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info,
						stack.ints(mesh.quadCount * 2), sizes);
				createBlas(stack, mesh, sizes.accelerationStructureSize(), handle);
				info.dstAccelerationStructure(mesh.blas);
				handles.put(i, mesh.blas);
				scratchOffsets[i] = scratchBytes;
				scratchBytes += Vk.alignUp(sizes.buildScratchSize(), ctx.asScratchAlignment);
				mesh.revision = revision = revision == Integer.MAX_VALUE ? 1 : revision + 1;
				builtQuads += mesh.quadCount;
				if (mesh.mask == AccelManager.MASK_LOD_TRANSLUCENT) translucentQuads += mesh.quadCount;
				infoBytes += mesh.info.size;
				blasBytes += mesh.blasBuffer.size;
			}

			scratch[slot] = grow(scratch[slot], scratchBytes + ctx.asScratchAlignment, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
			long base = Vk.alignUp(scratch[slot].address, ctx.asScratchAlignment);
			for (int i = 0; i < n; i++) infos.get(i).scratchData().deviceAddress(base + scratchOffsets[i]);
			vkCmdBuildAccelerationStructuresKHR(cb, infos, rangePointers);

			vkCmdResetQueryPool(cb, compactQueries[slot], 0, n);
			Vk.barrier(cb, VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_ACCESS_2_ACCELERATION_STRUCTURE_WRITE_BIT_KHR,
					VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_ACCESS_2_ACCELERATION_STRUCTURE_READ_BIT_KHR);
			vkCmdWriteAccelerationStructuresPropertiesKHR(cb, handles, VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR,
					compactQueries[slot], 0);
			queried.set(slot, batch.stream().map(mesh -> new Built(mesh, mesh.blas, 0)).toList());
		} finally {
			infos.free();
			geometries.free();
			ranges.free();
			MemoryUtil.memFree(rangePointers);
			MemoryUtil.memFree(handles);
		}
	}

	private void compact(VkCommandBuffer cb, int slot) {
		List<Built> batch = queried.set(slot, List.of());
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (!batch.isEmpty()) {
				LongBuffer sizes = stack.mallocLong(batch.size());
				Vk.check(vkGetQueryPoolResults(ctx.device, compactQueries[slot], 0, batch.size(), sizes,
						Long.BYTES, VK_QUERY_RESULT_64_BIT), "vkGetQueryPoolResults(LOD compaction)");
				for (int i = 0; i < batch.size(); i++) {
					Built built = batch.get(i);
					if (sizes.get(i) > 0) compactReady.add(new Built(built.mesh, built.blas, sizes.get(i)));
				}
			}

			var copy = VkCopyAccelerationStructureInfoKHR.calloc(stack).sType$Default()
					.mode(VK_COPY_ACCELERATION_STRUCTURE_MODE_COMPACT_KHR);
			LongBuffer handle = stack.mallocLong(1);
			for (int i = 0; i < MAX_COMPACTIONS_PER_FRAME && !compactReady.isEmpty(); i++) {
				Built built = compactReady.remove();
				Mesh mesh = built.mesh;
				long size = built.compactSize, oldBlas = built.blas;
				if (mesh.blas != oldBlas || size >= mesh.blasBuffer.size) continue;
				Buf oldBuffer = mesh.blasBuffer;
				createBlas(stack, mesh, size, handle);
				vkCmdCopyAccelerationStructureKHR(cb, copy.src(oldBlas).dst(mesh.blas));
				mesh.compactedBytesSaved = oldBuffer.size - size;
				savedBytes += mesh.compactedBytesSaved;
				blasBytes -= mesh.compactedBytesSaved;
				retireBlas(oldBlas, oldBuffer);
			}
		}
	}

	private void createBlas(MemoryStack stack, Mesh mesh, long bytes, LongBuffer handle) {
		Buf buffer = Buf.device(ctx, bytes, VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR);
		try (MemoryStack frame = stack.push()) {
			int result = vkCreateAccelerationStructureKHR(ctx.device, VkAccelerationStructureCreateInfoKHR.calloc(frame).sType$Default()
					.buffer(buffer.handle).size(bytes).type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR), null, handle);
			if (result != VK_SUCCESS) buffer.close();
			Vk.check(result, "vkCreateAccelerationStructureKHR(LOD BLAS)");
			mesh.blasBuffer = buffer;
			mesh.blas = handle.get(0);
			mesh.blasAddress = vkGetAccelerationStructureDeviceAddressKHR(ctx.device,
					VkAccelerationStructureDeviceAddressInfoKHR.calloc(frame).sType$Default().accelerationStructure(mesh.blas));
		}
	}

	/** The slot's previous frame has finished, so its old buffer can go right away. No usage means a staging buffer. */
	private Buf grow(Buf old, long bytes, int usage) {
		if (old != null && old.size >= bytes) return old;
		long size = Vk.alignUp(bytes, 1L << 20);
		if (old != null) old.close();
		return usage == 0 ? Buf.staging(ctx, size) : Buf.device(ctx, size, usage);
	}

	private void retireBlas(long blas, Buf buffer) {
		ring.retire(() -> vkDestroyAccelerationStructureKHR(ctx.device, blas, null));
		ring.retire(buffer);
	}

	/** Writes the TLAS instances and section table entries, starting at the given index. Returns the next free index. */
	int write(long instanceMemory, long tableMemory, int index, int anchorX, int anchorY, int anchorZ) {
		for (Section section : shown) {
			if (section.overlap == LodCoverage.Overlap.FULL) continue;
			int flags = VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR;
			// Only these need the coverage test in the shader. The rest stays opaque and fast to trace.
			if (section.overlap == LodCoverage.Overlap.PARTIAL) flags |= VK_GEOMETRY_INSTANCE_FORCE_NO_OPAQUE_BIT_KHR;
			for (Mesh mesh : section.meshes) {
				if (mesh.blas == 0) continue;
				long entry = tableMemory + (long) index * AccelManager.SECTION_ENTRY_BYTES;
				MemoryUtil.memPutLong(entry, mesh.info.address);
				MemoryUtil.memPutInt(entry + 8, mesh.quadCount);
				MemoryUtil.memPutInt(entry + 12, mesh.quadCount);
				MemoryUtil.memPutInt(entry + 16, mesh.quadCount);
				MemoryUtil.memPutInt(entry + 20, LOD_ENTRY | mesh.revision);

				long instance = instanceMemory + (long) index * 64;
				for (int k = 0; k < 12; k++) MemoryUtil.memPutFloat(instance + k * 4L, k == 0 || k == 5 || k == 10 ? 1 : 0);
				MemoryUtil.memPutFloat(instance + 12, section.minX - anchorX);
				MemoryUtil.memPutFloat(instance + 28, section.minY - anchorY);
				MemoryUtil.memPutFloat(instance + 44, section.minZ - anchorZ);
				MemoryUtil.memPutInt(instance + 48, (index & 0xFFFFFF) | mesh.mask << 24);
				MemoryUtil.memPutInt(instance + 52, flags << 24);
				MemoryUtil.memPutLong(instance + 56, mesh.blasAddress);
				index++;
			}
		}
		return index;
	}

	/** For a change of world. Meshes stay, since those of the new world may have arrived already. */
	void hideAll() {
		List<Section> previous = shown;
		shown = List.of();
		submitted = List.of();
		instances = 0;
		for (Section section : previous) section.shown = false;
		freeHidden(previous);
	}

	/** Frees everything. Returns whether there was anything to free. */
	public boolean releaseAll() {
		if (meshes.isEmpty()) return false;
		hideAll();
		for (Mesh mesh : List.copyOf(meshes)) {
			mesh.released = true;
			mesh.free();
		}
		pending.clear();
		return true;
	}

	public int instanceCount() {
		return instances;
	}

	public int meshCount() {
		return meshes.size();
	}

	public int sectionCount() {
		return shown.size();
	}

	public long shownQuads() {
		return shownQuads;
	}

	public long builtQuads() {
		return builtQuads;
	}

	/** The part of {@link #builtQuads} in translucent meshes. */
	public long translucentQuads() {
		return translucentQuads;
	}

	public long pendingQuads() {
		return pendingQuads;
	}

	/** Quad infos, BLASes, bytes saved by compaction, and the per-frame build buffers. */
	public long[] memoryBytes() {
		long build = 0;
		for (int slot = 0; slot < FrameRing.SLOTS; slot++) {
			if (vertices[slot] != null) build += vertices[slot].size;
			if (scratch[slot] != null) build += scratch[slot].size;
		}
		return new long[]{infoBytes, blasBytes, savedBytes, build};
	}

	@Override
	public void close() {
		releaseAll();
		closed = true;
		for (int slot = 0; slot < FrameRing.SLOTS; slot++) {
			vkDestroyQueryPool(ctx.device, compactQueries[slot], null);
			if (staging[slot] != null) staging[slot].close();
			if (vertices[slot] != null) vertices[slot].close();
			if (scratch[slot] != null) scratch[slot].close();
		}
	}
}
