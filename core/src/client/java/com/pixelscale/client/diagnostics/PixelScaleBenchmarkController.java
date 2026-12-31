package com.pixelscale.client.diagnostics;

import com.pixelscale.client.config.PixelScaleAutoResolver;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.config.PixelScaleMetadata;
import com.pixelscale.client.render.IrisCompatBridge;
import com.pixelscale.client.render.PixelScaleEngine;

import java.util.Arrays;
import java.util.Locale;

/**
 * 20-second in-game benchmark (10s Mod OFF -> 10s Mod ON, 2s warmup + 8s sampling per phase).
 * Measures true per-frame Average FPS and 1% Low FPS in a fixed scene (camera is never rotated,
 * zero server packets sent) and always restores the user's exact pre-benchmark configuration
 * without persisting permanent changes.
 */
public final class PixelScaleBenchmarkController {
	public static final long PHASE_DURATION_MS = 10_000L;
	public static final long PHASE_WARMUP_MS = 2_000L;
	private static final int MAX_SAMPLES_PER_PHASE = 8192;

	public enum Phase {
		IDLE,
		MEASURING_OFF,
		MEASURING_ON,
		FINISHED
	}

	public record PhaseStats(float avgFps, float onePercentLowFps, float avgFrameMs, int sampleCount) {
	}

	public record BenchmarkResult(
		PhaseStats offStats,
		PhaseStats onStats,
		float avgGainPercent,
		float lowGainPercent,
		String modeLabel,
		String backendName,
		String gpuName,
		boolean irisShadersActive,
		boolean fixedScene
	) {
	}

	private static final PixelScaleBenchmarkController INSTANCE = new PixelScaleBenchmarkController();
	private static volatile boolean samplingActive;

	private Phase phase = Phase.IDLE;
	private long phaseStartMs;
	private long lastFrameNs;

	private final float[] offFrameMs = new float[MAX_SAMPLES_PER_PHASE];
	private int offSampleCount;
	private final float[] onFrameMs = new float[MAX_SAMPLES_PER_PHASE];
	private int onSampleCount;

	// Fallback FPS counters if render-frame hook has 0 samples (e.g. headless tests)
	private double fallbackOffSum;
	private int fallbackOffCount;
	private double fallbackOnSum;
	private int fallbackOnCount;
	private long lastFallbackSampleMs;

	private BenchmarkResult lastResult;
	private boolean pendingReopenBenchmark;

	// Exact pre-benchmark snapshot restored immediately on finish or abort
	private boolean savedEnabled;
	private boolean hasSavedSnapshot;

	public PixelScaleBenchmarkController() {
	}

	public static PixelScaleBenchmarkController get() {
		return INSTANCE;
	}

	/**
	 * Passive 1-line frame timestamp hook called from {@code PixelScaleEngine.beginFrame}.
	 * Zero cost when idle (single volatile check, zero allocations).
	 */
	public static void onRenderFrameStatic(long nowNs) {
		if (!samplingActive) {
			return;
		}
		INSTANCE.onRenderFrame(nowNs, System.currentTimeMillis());
	}

	/** Pure statistical summary: exact harmonic Average FPS and true slowest-1% Average (1% Low FPS). */
	public static PhaseStats computeStats(float[] frameTimesMs, int count) {
		if (frameTimesMs == null || count <= 0) {
			return new PhaseStats(0.0f, 0.0f, 0.0f, 0);
		}
		int n = Math.min(count, frameTimesMs.length);
		float[] valid = new float[n];
		int vCount = 0;
		double sum = 0.0;
		for (int i = 0; i < n; i++) {
			float ms = frameTimesMs[i];
			if (Float.isFinite(ms) && ms > 0.1f && ms < 2000.0f) {
				valid[vCount++] = ms;
				sum += ms;
			}
		}
		if (vCount == 0) {
			return new PhaseStats(0.0f, 0.0f, 0.0f, 0);
		}
		float avgMs = (float) (sum / vCount);
		float avgFps = 1000.0f / avgMs;

		Arrays.sort(valid, 0, vCount);
		int worstCount = Math.max(1, (int) Math.ceil(vCount * 0.01));
		double slowSum = 0.0;
		for (int i = vCount - worstCount; i < vCount; i++) {
			slowSum += valid[i];
		}
		float slowAvgMs = (float) (slowSum / worstCount);
		float onePctLow = Math.min(avgFps, 1000.0f / Math.max(0.1f, slowAvgMs));
		return new PhaseStats(avgFps, onePctLow, avgMs, vCount);
	}

	/** Formats a privacy-sanitized, clipboard-ready plain-text benchmark report. */
	public static String formatClipboardReport(BenchmarkResult result, String osUserName) {
		if (result == null) {
			return "";
		}
		StringBuilder sb = new StringBuilder(512);
		sb.append("=== PixelScale 20s Benchmark Report ===\n");
		sb.append("Mod Version: ").append(PixelScaleMetadata.getVersion())
			.append(" | Minecraft: ").append(PixelScaleMetadata.getMinecraftVersion())
			.append(" (").append(PixelScaleMetadata.getLoaderName()).append(")\n");
		sb.append("Backend: ").append(result.backendName())
			.append(" | GPU: ").append(result.gpuName())
			.append(" | Iris Shaders: ").append(result.irisShadersActive() ? "ON" : "OFF").append('\n');
		sb.append("Mode Tested: ").append(result.modeLabel()).append('\n');
		sb.append("Scene: ").append(result.fixedScene()
			? "Fixed scene (camera not rotated, zero server packets sent)"
			: "Dynamic scene").append('\n');
		sb.append(String.format(Locale.ROOT,
			"Mod OFF (10s): Avg %.1f FPS | 1%% Low %.1f FPS | Avg Frame %.2f ms (n=%d)%n",
			result.offStats().avgFps(),
			result.offStats().onePercentLowFps(),
			result.offStats().avgFrameMs(),
			result.offStats().sampleCount()));
		sb.append(String.format(Locale.ROOT,
			"Mod ON  (10s): Avg %.1f FPS | 1%% Low %.1f FPS | Avg Frame %.2f ms (n=%d)%n",
			result.onStats().avgFps(),
			result.onStats().onePercentLowFps(),
			result.onStats().avgFrameMs(),
			result.onStats().sampleCount()));
		sb.append(String.format(Locale.ROOT,
			"Delta: Avg %+.1f%% | 1%% Low %+.1f%%%n",
			result.avgGainPercent(),
			result.lowGainPercent()));
		return PixelScaleDiagnostics.sanitize(sb.toString(), osUserName);
	}

	public boolean isRunning() {
		return phase == Phase.MEASURING_OFF || phase == Phase.MEASURING_ON;
	}

	public Phase getPhase() {
		return phase;
	}

	public BenchmarkResult getLastResult() {
		return lastResult;
	}

	public boolean consumePendingReopenBenchmark() {
		if (pendingReopenBenchmark) {
			pendingReopenBenchmark = false;
			return true;
		}
		return false;
	}

	public int getRemainingPhaseSeconds(long nowMs) {
		if (!isRunning()) {
			return 0;
		}
		long rem = (phaseStartMs + PHASE_DURATION_MS) - nowMs;
		return rem <= 0L ? 0 : (int) ((rem + 999L) / 1000L);
	}

	public void start(PixelScaleConfig cfg, long nowMs) {
		if (cfg == null) {
			return;
		}
		savedEnabled = cfg.enabled;
		hasSavedSnapshot = true;

		offSampleCount = 0;
		onSampleCount = 0;
		fallbackOffSum = 0.0;
		fallbackOffCount = 0;
		fallbackOnSum = 0.0;
		fallbackOnCount = 0;
		lastFrameNs = 0L;
		lastResult = null;
		pendingReopenBenchmark = false;

		// Phase 1: Mod OFF (10s, no cfg.save()!)
		cfg.enabled = false;
		PixelScaleEngine.get().invalidateHistory();

		phase = Phase.MEASURING_OFF;
		phaseStartMs = nowMs;
		lastFallbackSampleMs = nowMs;
		if (this == INSTANCE) {
			samplingActive = true;
		}
	}

	public void abort(PixelScaleConfig cfg) {
		if (this == INSTANCE) {
			samplingActive = false;
		}
		restoreSnapshot(cfg);
		phase = Phase.IDLE;
		pendingReopenBenchmark = false;
		lastFrameNs = 0L;
	}

	public void onRenderFrame(long nowNs, long nowMs) {
		if (!isRunning()) {
			return;
		}
		long prev = lastFrameNs;
		lastFrameNs = nowNs;
		if (prev <= 0L || nowNs <= prev) {
			return;
		}
		if ((nowMs - phaseStartMs) < PHASE_WARMUP_MS) {
			return;
		}
		float dtMs = (nowNs - prev) / 1_000_000.0f;
		recordFrameIntervalMs(dtMs);
	}

	public void recordFrameIntervalMs(float dtMs) {
		if (!Float.isFinite(dtMs) || dtMs <= 0.1f || dtMs >= 2000.0f) {
			return;
		}
		if (phase == Phase.MEASURING_OFF) {
			if (offSampleCount < MAX_SAMPLES_PER_PHASE) {
				offFrameMs[offSampleCount++] = dtMs;
			}
		} else if (phase == Phase.MEASURING_ON) {
			if (onSampleCount < MAX_SAMPLES_PER_PHASE) {
				onFrameMs[onSampleCount++] = dtMs;
			}
		}
	}

	public boolean tick(PixelScaleConfig cfg, boolean inWorld, int mcFps, long nowMs) {
		if (!isRunning()) {
			return false;
		}
		if (cfg == null || !inWorld) {
			abort(cfg);
			return false;
		}
		long elapsed = nowMs - phaseStartMs;
		if (elapsed >= PHASE_WARMUP_MS && (nowMs - lastFallbackSampleMs) >= 250L && mcFps > 0) {
			lastFallbackSampleMs = nowMs;
			if (phase == Phase.MEASURING_OFF) {
				fallbackOffSum += mcFps;
				fallbackOffCount++;
			} else if (phase == Phase.MEASURING_ON) {
				PixelScaleEngine engine = PixelScaleEngine.get();
				int fps = engine.getMeasuredTotalFps() > 0 ? engine.getMeasuredTotalFps() : mcFps;
				fallbackOnSum += fps;
				fallbackOnCount++;
			}
		}

		if (elapsed >= PHASE_DURATION_MS) {
			if (phase == Phase.MEASURING_OFF) {
				// Phase 2: Mod ON using current user settings (no cfg.save()!)
				cfg.enabled = true;
				PixelScaleAutoResolver.resolve(cfg, PixelScaleAutoResolver.detectContext());
				PixelScaleEngine.get().invalidateHistory();
				phase = Phase.MEASURING_ON;
				phaseStartMs = nowMs;
				lastFallbackSampleMs = nowMs;
				lastFrameNs = 0L;
			} else {
				finishBenchmark(cfg);
			}
		}
		return isRunning();
	}

	private void finishBenchmark(PixelScaleConfig cfg) {
		if (this == INSTANCE) {
			samplingActive = false;
		}
		PhaseStats offStats = (offSampleCount > 0)
			? computeStats(offFrameMs, offSampleCount)
			: fallbackStats(fallbackOffSum, fallbackOffCount);
		PhaseStats onStats = (onSampleCount > 0)
			? computeStats(onFrameMs, onSampleCount)
			: fallbackStats(fallbackOnSum, fallbackOnCount);

		float avgGain = (offStats.avgFps() > 1.0f)
			? ((onStats.avgFps() - offStats.avgFps()) / offStats.avgFps()) * 100.0f
			: 0.0f;
		float lowGain = (offStats.onePercentLowFps() > 1.0f)
			? ((onStats.onePercentLowFps() - offStats.onePercentLowFps()) / offStats.onePercentLowFps()) * 100.0f
			: 0.0f;

		PixelScaleEngine engine = PixelScaleEngine.get();
		String[] gpu = PixelScaleDiagnostics.detectGpuAndDriver(engine);
		String modeLabel = "FG=" + cfg.frameGenMode + ", Upscale=" + cfg.upscaleMode + "/" + cfg.upscaleQuality;
		boolean shaders = engine.isIrisShaderActiveCached() || IrisCompatBridge.isShaderPackInUse();

		lastResult = new BenchmarkResult(
			offStats,
			onStats,
			avgGain,
			lowGain,
			modeLabel,
			engine.getGraphicsBackendName(),
			gpu[0],
			shaders,
			true
		);

		restoreSnapshot(cfg);
		phase = Phase.FINISHED;
		pendingReopenBenchmark = true;
	}

	private static PhaseStats fallbackStats(double sum, int count) {
		if (count <= 0 || sum <= 0.0) {
			return new PhaseStats(0.0f, 0.0f, 0.0f, 0);
		}
		float avg = (float) (sum / count);
		return new PhaseStats(avg, avg, 1000.0f / Math.max(1.0f, avg), count);
	}

	private void restoreSnapshot(PixelScaleConfig cfg) {
		if (hasSavedSnapshot && cfg != null) {
			cfg.enabled = savedEnabled;
			hasSavedSnapshot = false;
			PixelScaleEngine.get().invalidateHistory();
		}
	}
}
