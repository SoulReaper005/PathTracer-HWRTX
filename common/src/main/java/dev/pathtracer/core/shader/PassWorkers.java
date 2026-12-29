package dev.pathtracer.core.shader;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

import static dev.pathtracer.core.render.TraceLayout.PASS_COUNT;

public final class PassWorkers {
	private static final int THREADS = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 8);

	private PassWorkers() {}

	public static void run(IntConsumer action) {
		var factory = Thread.ofPlatform().name("LuxelWave compiler ", 1).factory();

		try (var pool = Executors.newFixedThreadPool(THREADS, factory)) {
			var tasks = new CompletableFuture<?>[PASS_COUNT];

			for (int i = 0; i < PASS_COUNT; i++) {
				int pass = i;
				tasks[i] = CompletableFuture.runAsync(() -> action.accept(pass), pool);
			}

			CompletableFuture.allOf(tasks).join();
		} catch (CompletionException failure) {
			if (failure.getCause() instanceof RuntimeException cause) throw cause;
			if (failure.getCause() instanceof Error cause) throw cause;
			throw failure;
		}
	}
}
