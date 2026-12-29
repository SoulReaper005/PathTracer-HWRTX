package dev.pathtracer.core.render;

import dev.pathtracer.core.vk.Buf;
import dev.pathtracer.core.vk.FrameRing;
import dev.pathtracer.core.vk.VkCtx;
import dev.pathtracer.core.vk.Vk;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.lwjgl.vulkan.VK13.*;

public final class LightGrid implements AutoCloseable {
	public static final int LIGHT_BYTES = 32;
	private static final int CELL_LIGHT_BYTES = 8;

	public static final int MAX_PER_CELL = 64;
	/** Set above the color of lava fluid, so that {@link #update} can leave it to diffuse GI. */
	public static final int LAVA_FLUID = 1 << 24;
	private static final long MIN_REBUILD_NANOS = 250_000_000L;
	private static final long LOCAL_REBUILD_NANOS = 25_000_000L;
	private static final int UPLOAD_BYTES_PER_FRAME = 2 << 20;
	private static final int PATCH_BYTES = 256 << 10;
	private static final int COPY_CHUNK_BYTES = 256 << 10;
	private static final long UPLOAD_BUDGET_NANOS = 700_000L;

	private static final class Grid {
		final int originX, originY, originZ, dimX, dimY, dimZ, lightCount, anchorX, anchorY, anchorZ, worldEpoch, lightRevision;
		ByteBuffer lights, cells;

		Grid(int originX, int originY, int originZ, int dimX, int dimY, int dimZ, int lightCount,
				int anchorX, int anchorY, int anchorZ, int worldEpoch, int lightRevision,
				ByteBuffer lights, ByteBuffer cells) {
			this.originX = originX;
			this.originY = originY;
			this.originZ = originZ;
			this.dimX = dimX;
			this.dimY = dimY;
			this.dimZ = dimZ;
			this.lightCount = lightCount;
			this.anchorX = anchorX;
			this.anchorY = anchorY;
			this.anchorZ = anchorZ;
			this.worldEpoch = worldEpoch;
			this.lightRevision = lightRevision;
			this.lights = lights;
			this.cells = cells;
		}

		void free() {
			if (lights != null) MemoryUtil.memFree(lights);
			if (cells != null) MemoryUtil.memFree(cells);
			lights = cells = null;
		}
	}

	private final VkCtx ctx;
	private final FrameRing ring;
	private final Long2ObjectOpenHashMap<int[]> bySection = new Long2ObjectOpenHashMap<>();
	private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "pathtracer-lightgrid");
		t.setDaemon(true);
		return t;
	});

	private boolean dirty = true;
	private boolean localDirty;
	private int localRevision;
	private int publishedRevision;
	private int patchesSinceUpload;
	private int patchX, patchY, patchZ, patchRadius;
	private long patchOffset;
	private boolean skipLava;
	private int builtCamX = Integer.MIN_VALUE, builtCamY, builtCamZ, builtRadius, builtAnchorX, builtAnchorY, builtAnchorZ;

	private final java.util.concurrent.atomic.AtomicReference<Grid> ready = new java.util.concurrent.atomic.AtomicReference<>();
	private volatile boolean building;
	private long lastStart;
	private volatile int worldEpoch;
	private int lightRevision;

	private Grid current;
	private Buf gridBuffer, spareBuffer;
	private long spareLastFrame;
	private long cellsOffset;
	private Grid uploading;
	private long uploadCells;
	private int uploadPart, uploadOffset;

	public LightGrid(VkCtx ctx, FrameRing ring) {
		this.ctx = ctx;
		this.ring = ring;
	}

	public void setSectionLights(long sectionKey, int[] lights, boolean nearby) {
		int[] old = lights.length == 0 ? bySection.remove(sectionKey) : bySection.put(sectionKey, lights);
		if ((old != null || lights.length != 0) && !java.util.Arrays.equals(old, lights)) {
			dirty = true;
			lightRevision++;

			if (nearby && current != null) {
				if (patchRadius == 0 && publishedRevision < localRevision) {
					patchRadius = -1;
				}

				includePatch(lights.length == 0 ? old : lights);
				localDirty = true;
				localRevision = lightRevision;
			}
		}
	}

	private void includePatch(int[] lights) {
		if (patchRadius < 0) return;

		int x = lights[0] >> 4;
		int y = lights[1] >> 4;
		int z = lights[2] >> 4;
		if (patchRadius == 0) {
			patchX = x;
			patchY = y;
			patchZ = z;
			patchRadius = 1;
			return;
		}

		int distance = Math.max(Math.abs(x - patchX), Math.max(Math.abs(y - patchY), Math.abs(z - patchZ)));
		patchRadius = distance > 1 ? -1 : Math.max(patchRadius, distance + 1);
	}

	public void clear() {
		patchRadius = 0;
		publishedRevision = 0;
		worldEpoch++;
		lightRevision++;
		bySection.clear();
		localDirty = false;
		localRevision = lightRevision;
		dirty = true;
		current = null;
		Grid old = ready.getAndSet(null);
		if (old != null) old.free();
		cancelUpload();
	}

	/**
	 * With skipLava, lava fluid gets no grid lights and diffuse GI has to deliver its light. A lava lake has far more
	 * blocks than a cell can hold. Neighboring cells then keep different ones, which shows as an edge between them.
	 */
	public void update(int camSX, int camSY, int camSZ, int radius, int minSectionY, int maxSectionY, int anchorX, int anchorY, int anchorZ,
			boolean skipLava) {
		boolean moved = camSX != builtCamX || camSY != builtCamY || camSZ != builtCamZ || radius != builtRadius
				|| anchorX != builtAnchorX || anchorY != builtAnchorY || anchorZ != builtAnchorZ || skipLava != this.skipLava;
		if (!moved && !dirty) return;
		long now = System.nanoTime();
		long interval = localDirty ? LOCAL_REBUILD_NANOS : MIN_REBUILD_NANOS;
		if (building || now - lastStart < interval) return;

		localDirty = false;
		building = true;
		lastStart = now;
		dirty = false;
		builtCamX = camSX;
		builtCamY = camSY;
		builtCamZ = camSZ;
		builtRadius = radius;
		builtAnchorX = anchorX;
		builtAnchorY = anchorY;
		builtAnchorZ = anchorZ;
		this.skipLava = skipLava;

		List<int[]> snapshot = new ArrayList<>(bySection.values());
		int epoch = worldEpoch;
		int revision = lightRevision;
		worker.execute(() -> {
			try {
				Grid g = build(snapshot, camSX, camSZ, radius, minSectionY, maxSectionY, anchorX, anchorY, anchorZ, epoch, revision, skipLava);
				Grid superseded = ready.getAndSet(g);
				if (superseded != null) superseded.free();
				if (epoch != worldEpoch && ready.compareAndSet(g, null)) g.free();
			} catch (Throwable t) {
				org.slf4j.LoggerFactory.getLogger("pathtracer").error("[pathtracer] light grid build failed", t);
			} finally {
				building = false;
			}
		});
	}

	private static Grid build(List<int[]> sections, int camSX, int camSZ, int radius, int minSectionY, int maxSectionY,
			int anchorX, int anchorY, int anchorZ, int epoch, int revision, boolean skipLava) {
		int originX = camSX - radius, originZ = camSZ - radius, originY = minSectionY;
		int dimX = radius * 2 + 1, dimZ = dimX, dimY = Math.max(1, maxSectionY - minSectionY + 1);
		int cellCount = dimX * dimY * dimZ;

		int n = 0;
		long[][] candidates = new long[cellCount][];
		int[] counts = new int[cellCount];
		for (int[] section : sections) {
			n += section.length / 5;
			for (int i = 0; i < section.length; i += 5) {
				if (skipLava && (section[i + 4] & LAVA_FLUID) != 0) continue;
				int x = section[i] - originX * 16;
				int y = section[i + 1] - originY * 16;
				int z = section[i + 2] - originZ * 16;
				int level = section[i + 3];
				int color = section[i + 4] & 0xFFFFFF;
				int radiusBlocks = level + 1;
				int range = 2 * radiusBlocks;
				for (int cz = Math.max(0, (z - radiusBlocks) >> 4); cz <= Math.min(dimZ - 1, (z + radiusBlocks) >> 4); cz++) {
					int dz = z - cz * 16;
					int z2 = gapSquared(dz);
					for (int cy = Math.max(0, (y - radiusBlocks) >> 4); cy <= Math.min(dimY - 1, (y + radiusBlocks) >> 4); cy++) {
						int dy = y - cy * 16;
						int yz2 = z2 + gapSquared(dy);
						if (yz2 >= range * range) continue;

						for (int cx = Math.max(0, (x - radiusBlocks) >> 4); cx <= Math.min(dimX - 1, (x + radiusBlocks) >> 4); cx++) {
							int dx = x - cx * 16;
							int distance2 = yz2 + gapSquared(dx);
							if (distance2 >= range * range) continue;

							int cell = (cz * dimY + cy) * dimX + cx;
							int packed = (dx + 16) | ((dy + 16) << 6) | ((dz + 16) << 12) | (level << 18);
							int priority = distance2 * 4 / Math.max(level, 1);
							if (color == 0xFF6A1A) priority += 128;

							int hash = (section[i] * 73856093 ^ section[i + 1] * 19349663 ^ section[i + 2] * 83492791) * 0x9e3779b9;
							long key = ((long) priority << 54) | ((long) (hash >>> 24) << 46)
									| ((long) packed << 24) | (color & 0xffffffL);
							if (candidates[cell] == null) candidates[cell] = new long[MAX_PER_CELL];
							counts[cell] = retainLight(candidates[cell], counts[cell], key);
						}
					}
				}
			}
		}

		int total = 0;
		for (int count : counts) total += count;
		ByteBuffer lightBytes = MemoryUtil.memAlloc(Math.max(total, 1) * CELL_LIGHT_BYTES);
		ByteBuffer cellBytes = MemoryUtil.memAlloc(cellCount * 16);
		int offset = 0;
		for (int c = 0; c < cellCount; c++) {
			int count = counts[c];
			int signature = count;
			if (count > 0) java.util.Arrays.sort(candidates[c], 0, count);
			for (int i = 0; i < count; i++) {
				long key = candidates[c][i];
				int packed = (int) (key >>> 24) & 0x3fffff;
				int color = (int) key & 0xffffff;
				int address = (offset + i) * CELL_LIGHT_BYTES;
				lightBytes.putInt(address, packed);
				lightBytes.putInt(address + 4, color);
				signature = 31 * (31 * signature + packed) + color;
			}

			cellBytes.putInt(c * 16, offset);
			cellBytes.putInt(c * 16 + 4, count);
			cellBytes.putInt(c * 16 + 8, signature);
			cellBytes.putInt(c * 16 + 12, 0);
			offset += count;
		}

		return new Grid(originX, originY, originZ, dimX, dimY, dimZ, n, anchorX, anchorY, anchorZ, epoch, revision, lightBytes, cellBytes);
	}

	private static int gapSquared(int coordinate) {
		int gap = Math.max(0, Math.abs(2 * coordinate - 15) - 16);
		return gap * gap;
	}

	private static int retainLight(long[] heap, int count, long key) {
		if (count < heap.length) {
			int index = count;
			while (index > 0 && heap[(index - 1) / 2] < key) {
				heap[index] = heap[(index - 1) / 2];
				index = (index - 1) / 2;
			}

			heap[index] = key;
			return count + 1;
		}

		if (key >= heap[0]) return count;

		int index = 0;
		while (index * 2 + 1 < count) {
			int child = index * 2 + 1;
			if (child + 1 < count && heap[child + 1] > heap[child]) child++;
			if (heap[child] <= key) break;
			heap[index] = heap[child];
			index = child;
		}

		heap[index] = key;
		return count;
	}

	private void patchNearby(VkCommandBuffer cb, int radius) {
		if (patchesSinceUpload >= 16) return;

		int reach = radius + 1;
		List<int[]> sections = new ArrayList<>();
		int entries = 0;
		for (int[] section : bySection.values()) {
			if (Math.abs((section[0] >> 4) - patchX) > reach || Math.abs((section[1] >> 4) - patchY) > reach
					|| Math.abs((section[2] >> 4) - patchZ) > reach) continue;

			entries += section.length / 5;
			if (entries > 4096) return;
			sections.add(section);
		}

		Grid patch = build(sections, patchX, patchZ, radius, patchY - radius, patchY + radius,
				current.anchorX, current.anchorY, current.anchorZ, worldEpoch, localRevision, skipLava);
		try {
			if (patchOffset + patch.lights.remaining() > gridBuffer.size) return;

			int x = patch.originX - current.originX;
			int y = patch.originY - current.originY;
			int z = patch.originZ - current.originZ;
			int left = Math.max(0, -x);
			int right = Math.min(patch.dimX, current.dimX - x);
			if (left >= right) return;

			int base = (int) (patchOffset / CELL_LIGHT_BYTES);
			for (int i = 0; i < patch.cells.capacity(); i += 16) {
				patch.cells.putInt(i, patch.cells.getInt(i) + base);
			}

			Vk.barrier(cb, VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_READ_BIT,
					VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT);
			vkCmdUpdateBuffer(cb, gridBuffer.handle, patchOffset, patch.lights);
			patchOffset += patch.lights.remaining();

			for (int dz = Math.max(0, -z); dz < Math.min(patch.dimZ, current.dimZ - z); dz++) {
				for (int dy = Math.max(0, -y); dy < Math.min(patch.dimY, current.dimY - y); dy++) {
					int source = (dz * patch.dimY + dy) * patch.dimX + left;
					int target = ((z + dz) * current.dimY + y + dy) * current.dimX + x + left;
					ByteBuffer row = patch.cells.slice(source * 16, (right - left) * 16);
					vkCmdUpdateBuffer(cb, gridBuffer.handle, cellsOffset + target * 16L, row);
				}
			}

			Vk.barrier(cb, VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT,
					VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK_ACCESS_2_SHADER_READ_BIT);
			publishedRevision = localRevision;
			patchesSinceUpload++;
		} finally {
			patch.free();
		}
	}

	public void upload(VkCommandBuffer cb, int ax, int ay, int az) {
		if (current != null && !matches(current, ax, ay, az)) current = null;
		if (uploading != null && (!matches(uploading, ax, ay, az) || uploading.lightRevision < publishedRevision)) {
			cancelUpload();
		}

		Grid pending = ready.get();
		if (uploading != null && pending != null && matches(pending, ax, ay, az)
				&& uploading.lightRevision < localRevision && pending.lightRevision >= localRevision) {
			cancelUpload();
		}

		if (uploading == null && ready.get() != null && (spareBuffer == null || ring.completed() >= spareLastFrame)) {
			Grid g = ready.getAndSet(null);
			if (g != null) {
				if (matches(g, ax, ay, az) && g.lightRevision >= publishedRevision) {
					uploading = g;
					uploadPart = uploadOffset = 0;
					uploadCells = Vk.alignUp(g.lights.remaining(), 16);
				} else {
					g.free();
				}
			}
		}

		if (uploading != null) {
			long started = System.nanoTime();
			long bytes = uploadCells + uploading.cells.remaining() + PATCH_BYTES;
			if (spareBuffer == null || spareBuffer.size < bytes) {
				long capacity = spareBuffer == null ? bytes : Math.max(bytes, spareBuffer.size + (spareBuffer.size >> 1));
				Buf grown = Buf.dynamic(ctx, Vk.alignUp(capacity, 1L << 20),
						VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
				if (spareBuffer != null) spareBuffer.close();
				spareBuffer = grown;
			}
			boolean local = current != null && current.lightRevision < localRevision;
			int budget = local ? 4 * UPLOAD_BYTES_PER_FRAME : UPLOAD_BYTES_PER_FRAME;
			long deadline = started + (local ? 2 * UPLOAD_BUDGET_NANOS : UPLOAD_BUDGET_NANOS);

			while (uploadPart < 2 && budget > 0 && System.nanoTime() < deadline) {
				ByteBuffer data = uploadPart == 0 ? uploading.lights : uploading.cells;
				long offset = uploadPart == 0 ? 0 : uploadCells;
				int size = Math.min(Math.min(budget, COPY_CHUNK_BYTES), data.remaining() - uploadOffset);
				if (size > 0) {
					MemoryUtil.memCopy(MemoryUtil.memAddress(data) + uploadOffset, spareBuffer.mapped + offset + uploadOffset, size);
				}
				budget -= size;
				uploadOffset += size;
				if (uploadOffset == data.remaining()) {
					uploadPart++;
					uploadOffset = 0;
				}
			}
			if (uploadPart == 2) {
				Buf previous = gridBuffer;
				gridBuffer = spareBuffer;
				spareBuffer = previous;
				spareLastFrame = ring.frameValue() - 1;
				cellsOffset = uploadCells;
				current = uploading;
				patchOffset = cellsOffset + current.cells.capacity();
				publishedRevision = current.lightRevision;
				patchesSinceUpload = 0;
				cancelUpload();
			}
		}
		if (current != null && patchRadius > 0 && current.lightRevision < localRevision) {
			patchNearby(cb, patchRadius);
		}

		patchRadius = 0;
		if (gridBuffer == null) {
			gridBuffer = Buf.dynamic(ctx, 16, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
			MemoryUtil.memPutLong(gridBuffer.mapped, 0);
		}
	}

	private boolean matches(Grid grid, int ax, int ay, int az) {
		return grid.worldEpoch == worldEpoch && grid.anchorX == ax && grid.anchorY == ay && grid.anchorZ == az;
	}

	private void cancelUpload() {
		if (uploading != null) uploading.free();
		uploading = null;
	}

	public long lightsAddress(int slot) { return gridBuffer.address; }
	public long cellsAddress(int slot) { return gridBuffer.address + cellsOffset; }

	public int publishedLightRevision() { return current == null ? 0 : publishedRevision; }

	public int originX(int slot) { return current == null ? 0 : current.originX; }
	public int originY(int slot) { return current == null ? 0 : current.originY; }
	public int originZ(int slot) { return current == null ? 0 : current.originZ; }
	public int dimX(int slot) { return current == null ? 0 : current.dimX; }
	public int dimY(int slot) { return current == null ? 0 : current.dimY; }
	public int dimZ(int slot) { return current == null ? 0 : current.dimZ; }
	public int lightCount(int slot) { return current == null ? 0 : current.lightCount; }

	public int lightCount() {
		return current == null ? 0 : current.lightCount;
	}

	public long memoryBytes() {
		return (gridBuffer == null ? 0 : gridBuffer.size) + (spareBuffer == null ? 0 : spareBuffer.size);
	}

	@Override
	public void close() {
		worker.shutdownNow();
		clear();
		if (gridBuffer != null) gridBuffer.close();
		if (spareBuffer != null) spareBuffer.close();
		Grid l = ready.getAndSet(null);
		if (l != null) l.free();
	}
}
