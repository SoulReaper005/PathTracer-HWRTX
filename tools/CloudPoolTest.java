package dev.pathtracer.core.render;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

class CloudPoolTest {
	public static void main(String[] args) {
		CloudPool pool = new CloudPool();
		Set<Integer> unique = new HashSet<>();
		Map<Long, Long> last = new HashMap<>();
		Set<Integer> coverage = new HashSet<>();
		Set<Integer> fronts = new HashSet<>();
		int swaps = 0, rare = 0, checks = 0;

		for (int step = 0; step < 3000; step++) {
			int x = step - 1500;
			int z = (int) (Math.sin(step / 30.0) * 25) + step / 500 * 700;
			int[] cells = pool.update(x, z);
			Map<Long, Long> now = new HashMap<>();
			Set<Integer> specials = new HashSet<>();

			for (int i = 0; i < cells.length; i++) {
				int slot = cells[i] & 63;
				int shape = pool.shape(slot);
				if (pool.pending(slot) >= 0) throw new AssertionError();
				unique.add(shape);
				long key = ((long) (x + i % 35) << 32) | Integer.toUnsignedLong(z + i / 35);
				if ((cells[i] & 64) == 0) throw new AssertionError();

				coverage.add(cells[i] >> 7 & 63);
				fronts.add(cells[i] >> 13 & 15);
				long state = ((long) shape << 32) | cells[i];

				if (last.containsKey(key)) {
					if (last.get(key) != state) throw new AssertionError();
					checks++;
				}

				now.put(key, state);

				if (slot >= 60) {
					if (!specials.add(slot)) throw new AssertionError();
					rare++;
				}

				for (int dz = 0; dz <= Math.min(i / 35, 2); dz++) {
					for (int dx = -Math.min(2, i % 35); dx <= Math.min(34 - i % 35, 2); dx++) {
						int k = i - dz * 35 + dx;
						if (k < i && (cells[k] & 63) == slot) throw new AssertionError();
					}
				}
			}

			last = now;

			for (int j = 0; j < 64; j++) {
				if (pool.pending(j) >= 0 && step % 3 == 0) {
					pool.uploaded(j);
					swaps++;
				}
			}
		}

		System.out.printf("Unique %d, swaps %d, rare %d, checks %d%n", unique.size(), swaps, rare, checks);
		if (unique.size() != 172 || swaps == 0 || checks == 0) throw new AssertionError();
		if (coverage.size() != 64 || fronts.size() != 16) throw new AssertionError();
	}
}
