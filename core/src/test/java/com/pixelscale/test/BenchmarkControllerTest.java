package com.pixelscale.test;

import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.diagnostics.PixelScaleBenchmarkController;
import com.pixelscale.client.diagnostics.PixelScaleClientTickHelper;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class BenchmarkControllerTest {

	@Test
	void computeStatsProducesAccurateAverageAndSlowestOnePercentLow() {
		float[] samples = new float[100];
		Arrays.fill(samples, 10.0f); // 100 FPS baseline
		samples[99] = 50.0f;         // 1 slowest frame (1% of 100) at 50 ms -> 20 FPS 1% Low

		PixelScaleBenchmarkController.PhaseStats stats = PixelScaleBenchmarkController.computeStats(samples, samples.length);
		assertEquals(100, stats.sampleCount());
		assertEquals(10.4f, stats.avgFrameMs(), 0.01f);
		assertEquals(1000.0f / 10.4f, stats.avgFps(), 0.2f);
		assertEquals(20.0f, stats.onePercentLowFps(), 0.1f);

		PixelScaleBenchmarkController.PhaseStats empty = PixelScaleBenchmarkController.computeStats(new float[0], 0);
		assertEquals(0, empty.sampleCount());
		assertEquals(0.0f, empty.avgFps(), 0.001f);
	}

	@Test
	void twentySecondFixedSceneLifecycleRestoresConfigAndSanitizesReport() {
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.enabled = false;
		cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_2X;

		PixelScaleBenchmarkController bench = new PixelScaleBenchmarkController();
		long t = 1_000L;
		bench.start(cfg, t);
		assertTrue(bench.isRunning());
		assertEquals(PixelScaleBenchmarkController.Phase.MEASURING_OFF, bench.getPhase());
		assertFalse(cfg.enabled);

		// Phase 1: 10s Mod OFF (warmup skipped by onRenderFrame, then ~16.67ms = 60 FPS samples)
		long ns = 1_000_000_000L;
		for (int i = 0; i < 40; i++) {
			t += 250L;
			ns += 16_666_667L;
			bench.onRenderFrame(ns, t);
			bench.tick(cfg, true, 60, t);
		}
		assertEquals(PixelScaleBenchmarkController.Phase.MEASURING_ON, bench.getPhase());
		assertTrue(cfg.enabled);

		// Phase 2: 10s Mod ON (~8.33ms = 120 FPS samples)
		for (int i = 0; i < 40; i++) {
			t += 250L;
			ns += 8_333_333L;
			bench.onRenderFrame(ns, t);
			bench.tick(cfg, true, 120, t);
		}

		assertFalse(bench.isRunning());
		assertEquals(PixelScaleBenchmarkController.Phase.FINISHED, bench.getPhase());
		assertTrue(bench.consumePendingReopenBenchmark());
		assertFalse(cfg.enabled, "Original pre-benchmark enabled state must be restored verbatim");

		PixelScaleBenchmarkController.BenchmarkResult res = bench.getLastResult();
		assertNotNull(res);
		assertTrue(res.fixedScene());
		assertEquals(60.0f, res.offStats().avgFps(), 1.0f);
		assertEquals(120.0f, res.onStats().avgFps(), 1.5f);
		assertTrue(res.avgGainPercent() > 90.0f);

		String report = PixelScaleBenchmarkController.formatClipboardReport(
			new PixelScaleBenchmarkController.BenchmarkResult(
				res.offStats(),
				res.onStats(),
				res.avgGainPercent(),
				res.lowGainPercent(),
				res.modeLabel(),
				"Vulkan",
				"AMD Radeon RX 6600 C:\\Users\\Furkan\\driver.dll 192.168.0.5",
				true,
				true
			),
			"Furkan"
		);
		assertTrue(report.contains("Mod OFF (10s):"));
		assertTrue(report.contains("Mod ON  (10s):"));
		assertTrue(report.contains("1% Low"));
		assertTrue(report.contains("Fixed scene"));
		assertFalse(report.toLowerCase().contains("furkan"));
		assertFalse(report.contains("C:\\Users"));
		assertFalse(report.contains("192.168.0.5"));
	}

	@Test
	void abortImmediatelyRestoresOriginalEnabledState() {
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.enabled = true;

		PixelScaleBenchmarkController bench = new PixelScaleBenchmarkController();
		bench.start(cfg, 5_000L);
		assertFalse(cfg.enabled);

		bench.tick(cfg, false, 60, 6_000L);
		assertFalse(bench.isRunning());
		assertTrue(cfg.enabled, "Leaving world mid-benchmark must restore original enabled=true");
	}

	@Test
	void openingMenuDuringBenchmarkAbortsAndRestoresOriginalConfig() {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		boolean prevEnabled = cfg.enabled;
		try {
			cfg.enabled = true;
			PixelScaleBenchmarkController bench = PixelScaleBenchmarkController.get();
			bench.start(cfg, System.currentTimeMillis());
			assertTrue(bench.isRunning());
			assertFalse(cfg.enabled);

			// Simulating user pressing ESC / opening a pause screen mid-benchmark
			PixelScaleClientTickHelper.tick(true, true, 120, null, null, null);
			assertFalse(bench.isRunning(), "Opening a screen mid-benchmark must abort cleanly");
			assertTrue(cfg.enabled, "Aborting on screen open must restore original enabled state");
		} finally {
			PixelScaleBenchmarkController.get().abort(cfg);
			cfg.enabled = prevEnabled;
		}
	}
}
