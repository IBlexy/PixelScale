package com.pixelscale.client.diagnostics;

import com.pixelscale.client.config.PixelScaleAutoResolver;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.render.IrisCompatBridge;
import com.pixelscale.client.render.PixelScaleEngine;
import com.pixelscale.client.render.PixelScaleMath;

/**
 * Pure controller for the First-Run Wizard and its optional ~15-second live A/B test
 * (7.5s FG OFF -> 7.5s FG ON). Always restores original user config immediately after the test
 * and never persists permanent setting changes without explicit user approval.
 */
public final class PixelScaleWizardController {
	public static final long PHASE_DURATION_MS = 7_500L;
	public static final float BENEFIT_GAIN_RATIO = 1.15f;

	public enum AbPhase {
		IDLE,
		MEASURING_OFF,
		MEASURING_ON,
		FINISHED
	}

	public enum AbVerdict {
		NONE,
		BENEFIT,
		NO_BENEFIT
	}

	public record AbResult(float offAvgFps, float onAvgFps, float gainPercent, AbVerdict verdict) {
	}

	private static final PixelScaleWizardController INSTANCE = new PixelScaleWizardController();

	private boolean promptedThisSession;
	private AbPhase phase = AbPhase.IDLE;
	private long phaseStartMs;
	private long lastSampleMs;
	private double offFpsSum;
	private int offFpsCount;
	private double onFpsSum;
	private int onFpsCount;
	private AbResult lastResult;
	private boolean pendingReopenWizard;

	// Temporary pre-test snapshot restored immediately when A/B finishes or aborts
	private boolean savedEnabled;
	private PixelScaleConfig.FrameGenMode savedFgMode;
	private PixelScaleConfig.Profile savedProfile;
	private boolean savedUseDepth;
	private boolean savedOpticalFlow;
	private boolean savedFastFlow;
	private boolean savedSubPixelJitter;
	private boolean savedNegativeMipBias;
	private boolean hasSavedSnapshot;

	public PixelScaleWizardController() {
	}

	public static PixelScaleWizardController get() {
		return INSTANCE;
	}

	/** Pure A/B verdict classifier (unit-testable without Minecraft). */
	public static AbResult evaluateAb(float offAvgFps, float onAvgFps) {
		if (!Float.isFinite(offAvgFps) || !Float.isFinite(onAvgFps) || offAvgFps <= 1.0f || onAvgFps <= 0.0f) {
			return new AbResult(Math.max(0.0f, offAvgFps), Math.max(0.0f, onAvgFps), 0.0f, AbVerdict.NO_BENEFIT);
		}
		float gainPct = ((onAvgFps - offAvgFps) / offAvgFps) * 100.0f;
		AbVerdict verdict = (onAvgFps >= offAvgFps * BENEFIT_GAIN_RATIO)
			? AbVerdict.BENEFIT
			: AbVerdict.NO_BENEFIT;
		return new AbResult(offAvgFps, onAvgFps, gainPct, verdict);
	}

	/** Builds a preview summary of the recommended profile WITHOUT modifying live config. */
	public static String previewRecommendedSummary() {
		PixelScaleEngine engine = PixelScaleEngine.get();
		String[] gpu = PixelScaleDiagnostics.detectGpuAndDriver(engine);
		PixelScaleMath.HardwareTier tier = PixelScaleMath.classifyHardware(gpu[0]);
		int w = engine.getLastNativeWidth() > 0 ? engine.getLastNativeWidth() : 1920;
		int h = engine.getLastNativeHeight() > 0 ? engine.getLastNativeHeight() : 1080;
		boolean shaders = IrisCompatBridge.isShaderPackInUse();
		PixelScaleConfig scratch = new PixelScaleConfig();
		return scratch.applyRecommendedPreset(tier, w, h, shaders);
	}

	public boolean shouldAutoOpenOnWorldJoin(PixelScaleConfig cfg, boolean inWorld, boolean anyScreenOpen) {
		if (cfg == null || !cfg.enableFirstRunWizard || !cfg.autoOpenFirstRunWizard || cfg.firstRunWizardCompleted || promptedThisSession) {
			return false;
		}
		if (!inWorld || anyScreenOpen || isAbTestRunning()) {
			return false;
		}
		promptedThisSession = true;
		return true;
	}

	/** Applying recommended settings in the wizard is only unlocked after running the live A/B test. */
	public boolean canApplyRecommended() {
		return lastResult != null;
	}

	public boolean isAbTestRunning() {
		return phase == AbPhase.MEASURING_OFF || phase == AbPhase.MEASURING_ON;
	}

	public AbPhase getPhase() {
		return phase;
	}

	public AbResult getLastResult() {
		return lastResult;
	}

	public boolean consumePendingReopenWizard() {
		if (pendingReopenWizard) {
			pendingReopenWizard = false;
			return true;
		}
		return false;
	}

	public int getRemainingPhaseSeconds(long nowMs) {
		if (!isAbTestRunning()) {
			return 0;
		}
		long rem = (phaseStartMs + PHASE_DURATION_MS) - nowMs;
		return rem <= 0L ? 0 : (int) ((rem + 999L) / 1000L);
	}

	public void startAbTest(PixelScaleConfig cfg, long nowMs) {
		if (cfg == null || !cfg.enableFirstRunWizard) {
			return;
		}
		savedEnabled = cfg.enabled;
		savedFgMode = cfg.frameGenMode;
		savedProfile = cfg.activeProfile;
		savedUseDepth = cfg.useDepthReprojection;
		savedOpticalFlow = cfg.opticalFlowRefinement;
		savedFastFlow = cfg.fastOpticalFlow;
		savedSubPixelJitter = cfg.subPixelJitter;
		savedNegativeMipBias = cfg.negativeMipBias;
		hasSavedSnapshot = true;

		offFpsSum = 0.0;
		offFpsCount = 0;
		onFpsSum = 0.0;
		onFpsCount = 0;
		lastResult = null;
		pendingReopenWizard = false;

		// Phase 1: temporarily run FG OFF (no cfg.save()!)
		cfg.enabled = true;
		cfg.frameGenMode = PixelScaleConfig.FrameGenMode.OFF;
		PixelScaleEngine.get().invalidateHistory();

		phase = AbPhase.MEASURING_OFF;
		phaseStartMs = nowMs;
		lastSampleMs = nowMs;
	}

	public void abortAbTest(PixelScaleConfig cfg) {
		restoreSnapshot(cfg);
		phase = AbPhase.IDLE;
		pendingReopenWizard = false;
	}

	/**
	 * Advances the live ~15s A/B test on client tick. Returns {@code true} while actively running.
	 */
	public boolean tickAbTest(PixelScaleConfig cfg, boolean inWorld, int mcFps, long nowMs) {
		if (!isAbTestRunning()) {
			return false;
		}
		if (cfg == null || !cfg.enableFirstRunWizard || !inWorld) {
			abortAbTest(cfg);
			return false;
		}
		long elapsed = nowMs - phaseStartMs;
		// Skip first 1.5s warmup in each phase before sampling
		if (elapsed >= 1_500L && (nowMs - lastSampleMs) >= 250L) {
			lastSampleMs = nowMs;
			PixelScaleEngine engine = PixelScaleEngine.get();
			if (phase == AbPhase.MEASURING_OFF) {
				int fps = engine.getMeasuredRealFps() > 0 ? engine.getMeasuredRealFps() : mcFps;
				if (fps > 0) {
					offFpsSum += fps;
					offFpsCount++;
				}
			} else if (phase == AbPhase.MEASURING_ON) {
				int fps = engine.getMeasuredTotalFps() > 0 ? engine.getMeasuredTotalFps() : mcFps;
				if (fps > 0) {
					onFpsSum += fps;
					onFpsCount++;
				}
			}
		}

		if (elapsed >= PHASE_DURATION_MS) {
			if (phase == AbPhase.MEASURING_OFF) {
				// Phase 2: temporarily enable 2x FG (no cfg.save()!)
				cfg.enabled = true;
				cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_2X;
				PixelScaleAutoResolver.resolve(cfg, PixelScaleAutoResolver.detectContext());
				PixelScaleEngine.get().invalidateHistory();
				phase = AbPhase.MEASURING_ON;
				phaseStartMs = nowMs;
				lastSampleMs = nowMs;
			} else {
				float offAvg = offFpsCount > 0 ? (float) (offFpsSum / offFpsCount) : 0.0f;
				float onAvg = onFpsCount > 0 ? (float) (onFpsSum / onFpsCount) : 0.0f;
				lastResult = evaluateAb(offAvg, onAvg);
				if (offAvg > 5.0f) {
					PixelScaleRegressionGuard.get().recordBaseline(offAvg);
				}
				// Always restore exact original user config — permanent change only on explicit user approval!
				restoreSnapshot(cfg);
				phase = AbPhase.FINISHED;
				pendingReopenWizard = true;
			}
		}
		return isAbTestRunning();
	}

	private void restoreSnapshot(PixelScaleConfig cfg) {
		if (hasSavedSnapshot && cfg != null) {
			cfg.enabled = savedEnabled;
			cfg.frameGenMode = savedFgMode != null ? savedFgMode : PixelScaleConfig.FrameGenMode.ON_2X;
			cfg.activeProfile = savedProfile != null ? savedProfile : PixelScaleConfig.Profile.CUSTOM;
			cfg.useDepthReprojection = savedUseDepth;
			cfg.opticalFlowRefinement = savedOpticalFlow;
			cfg.fastOpticalFlow = savedFastFlow;
			cfg.subPixelJitter = savedSubPixelJitter;
			cfg.negativeMipBias = savedNegativeMipBias;
			hasSavedSnapshot = false;
			PixelScaleEngine.get().invalidateHistory();
		}
	}
}
