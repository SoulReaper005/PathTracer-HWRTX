package dev.pathtracer.core.render;

import java.util.Arrays;

final class CloudPool {
	static final double CELL = 3072.0 / 7;
	static final int HALF = 17;
	static final int SIDE = 2 * HALF + 1;
	static final int SLOTS = 64;
	private static final int ORDINARY = 60;
	private static final int RESERVE = 4;
	private static final int RARE = 160;
	private final int[] refs = new int[SLOTS];
	private final int[] shapes = new int[SLOTS];
	private final int[] replacement = new int[SLOTS];
	private final int[] next = {30, 30, 4};
	private final boolean[] draining = new boolean[SLOTS];
	private int[] cells = new int[SIDE * SIDE];
	private int[] previous = new int[SIDE * SIDE];
	private int centerX, centerZ, cursor;
	private boolean initialized;

	CloudPool() {
		Arrays.fill(replacement, -1);
		Arrays.fill(cells, -1);

		for (int i = 0; i < SLOTS; i++) {
			shapes[i] = i < ORDINARY ? (i & 1) * 80 + i / 2 : RARE + i - ORDINARY;
			draining[i] = i >= ORDINARY - RESERVE && i < ORDINARY;
		}
	}

	int shape(int slot) {
		return shapes[slot];
	}

	int pending(int slot) {
		return replacement[slot];
	}

	void uploaded(int slot) {
		if (refs[slot] != 0 || replacement[slot] < 0) throw new IllegalStateException("Invalid cloud replacement");

		shapes[slot] = replacement[slot];
		replacement[slot] = -1;
	}

	private void replace(int slot) {
		int group = slot < ORDINARY ? slot & 1 : 2;
		int count = group == 2 ? 12 : 80;
		int id;

		do {
			id = group * 80 + next[group];
			next[group] = (next[group] + 1) % count;
		} while (contains(id));

		replacement[slot] = id;
	}

	private boolean contains(int id) {
		for (int i = 0; i < SLOTS; i++) {
			if (shapes[i] == id || replacement[i] == id) return true;
		}

		return false;
	}

	private void rotate() {
		for (int i = 0; i < ORDINARY; i++) {
			int outgoing = (cursor + i) % ORDINARY;
			if (draining[outgoing] || refs[outgoing] == 0) continue;

			for (int spare = outgoing & 1; spare < ORDINARY; spare += 2) {
				if (!draining[spare] || refs[spare] != 0 || replacement[spare] >= 0) continue;

				draining[spare] = false;
				draining[outgoing] = true;
				cursor = (outgoing + 1) % ORDINARY;
				return;
			}
		}
	}

	private static int hash(int x, int z) {
		int h = x * 0x9e3779b9 + z * 0x85ebca6b;
		h = (h ^ h >>> 16) * 0x7feb352d;
		h = (h ^ h >>> 15) * 0x846ca68b;
		return h ^ h >>> 16;
	}

	private long nearby(int cell) {
		long used = 0;
		int row = cell / SIDE;
		int col = cell % SIDE;

		for (int z = Math.max(0, row - 2); z <= Math.min(SIDE - 1, row + 2); z++) {
			for (int x = Math.max(0, col - 2); x <= Math.min(SIDE - 1, col + 2); x++) {
				int entry = cells[z * SIDE + x];
				if (entry >= 0) used |= 1L << (entry & 63);
			}
		}

		return used;
	}

	private int choose(int x, int z, int seed, int cell) {
		int region = hash(Math.floorDiv(x, 20), Math.floorDiv(z, 20));

		if (Math.floorMod(x, 20) == 8 + Math.floorMod(region, 3) && Math.floorMod(z, 20) == 8 + (region >>> 16) % 3) {
			for (int i = ORDINARY; i < SLOTS; i++) {
				if (refs[i] == 0 && replacement[i] < 0) return i;
			}
		}

		long used = nearby(cell);
		int first = (seed >>> 1) % (ORDINARY / 2) * 2 + (seed & 1);
		int best = -1;

		for (int i = 0; i < ORDINARY; i += 2) {
			int slot = (first + i) % ORDINARY;
			if (draining[slot] || (used & (1L << slot)) != 0) continue;

			if (best < 0 || refs[slot] < refs[best]) best = slot;
		}

		return best;
	}

	int[] update(int x, int z) {
		if (initialized && x == centerX && z == centerZ) return cells;

		int[] swap = previous;
		previous = cells;
		cells = swap;
		Arrays.fill(cells, -1);
		int dx = x - centerX;
		int dz = z - centerZ;

		if (initialized) {
			rotate();

			for (int i = 0; i < previous.length; i++) {
				int col = i % SIDE - dx;
				int row = i / SIDE - dz;
				int slot = previous[i] & 63;

				if (col >= 0 && col < SIDE && row >= 0 && row < SIDE) {
					cells[row * SIDE + col] = previous[i];
				} else if (--refs[slot] == 0 && (draining[slot] || slot >= ORDINARY)) {
					replace(slot);
				}
			}
		}

		for (int i = 0; i < cells.length; i++) {
			if (cells[i] != -1) continue;

			int cx = x + i % SIDE - HALF;
			int cz = z + i / SIDE - HALF;
			int seed = hash(cx, cz);
			int slot = choose(cx, cz, seed, i);
			refs[slot]++;
			cells[i] = (seed & 0x7fffff00) | slot;
		}

		centerX = x;
		centerZ = z;
		initialized = true;
		return cells;
	}
}
