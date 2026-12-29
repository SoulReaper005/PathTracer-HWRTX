package dev.pathtracer.core.render;

import dev.pathtracer.mc.PathTracerClient;
import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Reads cloud tiles as BC4 blocks, a near volume and a coarser one for distant clouds. */
final class CloudTiles {
	record Dims(int size, int height) {
		static Dims of(int size) {
			return new Dims(size, size * 9 / 16);
		}

		int blocks() {
			return size * (height / 4) * (size / 4);
		}

		int blockBytes() {
			return blocks() * 8;
		}
	}

	record Tile(byte[] near, byte[] distant) {
	}

	static final Dims NEAR = Dims.of(192);
	static final Dims DISTANT = Dims.of(128);
	private static final int PLANES = 10;
	private static final int BYTES = (NEAR.blocks() + DISTANT.blocks()) * PLANES;
	private final Path directory = Path.of(System.getProperty("pathtracer.cloudShapes", "cloud-shapes"));

	Tile read(int id) {
		byte[] data = readPlanes(id);
		return new Tile(restore(data, 0, NEAR), restore(data, NEAR.blocks() * PLANES, DISTANT));
	}

	private byte[] readPlanes(int id) {
		Path file = directory.resolve(id + ".bc4.xz");

		if (Files.isRegularFile(file)) {
			try (var input = Files.newInputStream(file)) {
				return decompress(input);
			} catch (IOException e) {
				PathTracerClient.LOGGER.warn("Cannot load {}, using bundled cloud", file, e);
			}
		}

		String path = "/assets/pathtracer/luts/clouds/" + id + ".bc4.xz";

		try (var input = CloudTiles.class.getResourceAsStream(path)) {
			if (input == null) throw new IOException("Missing " + path);

			return decompress(input);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static byte[] decompress(InputStream input) throws IOException {
		try (var xz = new XZInputStream(new BufferedInputStream(input))) {
			byte[] data = xz.readNBytes(BYTES + 1);
			if (data.length != BYTES) throw new IOException("Invalid cloud tile size");

			return data;
		}
	}

	/**
	 * Rebuilds BC4 blocks from ten byte planes: the high endpoint as differences along x and y, the endpoint span,
	 * and eight planes that each hold two 3-bit levels per block.
	 */
	static byte[] restore(byte[] data, int start, Dims dims) {
		int count = dims.blocks();
		int width = dims.size / 4;
		int slice = width * (dims.height / 4);
		var out = ByteBuffer.allocate(count * 8).order(ByteOrder.LITTLE_ENDIAN);
		byte[] above = new byte[width];

		for (int i = 0; i < count; i++) {
			int x = i % width;
			if (i % slice == 0) Arrays.fill(above, (byte) 0);

			above[x] += data[start + i];
			data[start + i] = (byte) (above[x] + (x == 0 ? 0 : data[start + i - 1]));
			int high = data[start + i] & 255;
			long word = high | (long) (high - (data[start + count + i] & 255) & 255) << 8;

			for (int plane = 0; plane < 8; plane++) {
				int pair = data[start + (plane + 2) * count + i];
				word |= (long) (index(pair & 7) | index(pair >> 4 & 7) << 3) << (16 + 6 * plane);
			}

			out.putLong(word);
		}

		return out.array();
	}

	private static int index(int level) {
		return level == 0 ? 0 : level == 7 ? 1 : level + 1;
	}

	static byte[] decodeBc4(byte[] data, int size) {
		ByteBuffer blocks = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
		byte[] pixels = new byte[data.length * 2];

		for (int i = 0; blocks.hasRemaining(); i++) {
			long word = blocks.getLong();
			int high = (int) word & 255;
			int low = (int) (word >>> 8) & 255;
			int start = i / (size / 4) * size * 4 + i % (size / 4) * 4;

			for (int j = 0; j < 16; j++) {
				int index = (int) (word >>> (16 + 3 * j)) & 7;
				int weight = index == 0 ? 0 : index == 1 ? 7 : index - 1;
				pixels[start + j / 4 * size + j % 4] = (byte) ((high * (7 - weight) + low * weight + 3) / 7);
			}
		}

		return pixels;
	}
}
