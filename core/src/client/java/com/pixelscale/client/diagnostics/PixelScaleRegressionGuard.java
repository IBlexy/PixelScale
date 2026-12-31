package com.pixelscale.client.diagnostics;

import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.render.PixelScaleEngine;

/**
 * Pure, testable Frame Generation regression guard.
 * Observes a known FG-OFF real FPS baseline and triggers at most ONE non-intrusive user notification
 * per session if FG-ON total FPS remains below {@code 0.95 * baseline} for 10 consecutive seconds.
 * Never automatically disables FG (requires explicit user confirmation) and does zero work when disabled.
 */
public final class PixelScaleRegressionGuard {
	public static final float DEFAULT_THRESHOLD_RATIO = 0.95f;
	public static final long SUSTAINED_DURATION_MS = 10_000L;
	private static final long BASELINE_WARMUP_MS = 3_000L;

	private static final PixelScaleRegressionGuard INSTANCE = new PixelScaleRegressionGuard();

	private float baselineFps;
	private long fgOffWarmupMs;
	private long belowThresholdMs;
	private boolean alertedThisSession;
	private boolean alertBannerActive;
	private boolean pendingChatNotification;
	private int lastAlertFgFps;
	private int lastAlertBaselineFps;
	private long lastTickMs;

	public PixelScaleRegressionGuard() {
	}

	public static PixelScaleRegressionGuard get() {
		return INSTANCE;
	}

	/** Pure threshold check: returns true only when a valid baseline exists and total FPS is strictly below ratio. */
	public static boolean isBelowThreshold(float totalFps, float knownBaselineFps, float ratio) {
		if (!Float.isFinite(totalFps) || !Float.isFinite(knownBaselineFps)
			|| totalFps <= 0.0f || knownBaselineFps <= 5.0f) {
			return false;
		}
		return totalFps < (knownBaselineFps * ratio);
	}

	public void recordBaseline(float realOffFps) {
		if (!Float.isFinite(realOffFps) || realOffFps <= 5.0f || realOffFps > 2000.0f) {
			return;
		}
		baselineFps = (baselineFps <= 0.0f) ? realOffFps : (baselineFps * 0.70f + realOffFps * 0.30f);
	}

	public float getKnownBaselineFps() {
		return baselineFps;
	}

	public boolean hasAlertedThisSession() {
		return alertedThisSession;
	}

	public boolean isAlertBannerActive() {
		return alertBannerActive;
	}

	public int getLastAlertFgFps() {
		return lastAlertFgFps;
	}

	public int getLastAlertBaselineFps() {
		return lastAlertBaselineFps;
	}

	public boolean consumePendingChatNotification() {
		if (pendingChatNotification) {
			pendingChatNotification = false;
			return true;
		}
		return false;
	}

	public void dismissAlert() {
		alertBannerActive = false;
		pendingChatNotification = false;
	}

	public void resetSession() {
		baselineFps = 0.0f;
		fgOffWarmupMs = 0L;
		belowThresholdMs = 0L;
		alertedThisSession = false;
		alertBannerActive = false;
		pendingChatNotification = false;
		lastAlertFgFps = 0;
		lastAlertBaselineFps = 0;
		lastTickMs = 0L;
	}

	/**
	 * Pure state-step method suitable for deterministic unit testing.
	 * Returns {@code true} on the exact step when the session alert triggers (at most once per session).
	 */
	public boolean step(boolean enabledInConfig, boolean fgActive, float measuredTotalFps, float observedOffFps, long dtMs) {
		if (!enabledInConfig || dtMs <= 0L) {
			belowThresholdMs = 0L;
			fgOffWarmupMs = 0L;
			return false;
		}
		long clampedDt = Math.min(dtMs, 2_000L);

		if (!fgActive) {
			belowThresholdMs = 0L;
			if (Float.isFinite(observedOffFps) && observedOffFps > 5.0f && observedOffFps <= 2000.0f) {
				fgOffWarmupMs += clampedDt;
				if (fgOffWarmupMs >= BASELINE_WARMUP_MS) {
					recordBaseline(observedOffFps);
				}
			} else {
				fgOffWarmupMs = 0L;
			}
			return false;
		}

		fgOffWarmupMs = 0L;
		if (alertedThisSession || baselineFps <= 5.0f) {
			belowThresholdMs = 0L;
			return false;
		}

		if (isBelowThreshold(measuredTotalFps, baselineFps, DEFAULT_THRESHOLD_RATIO)) {
			belowThresholdMs += clampedDt;
			if (belowThresholdMs >= SUSTAINED_DURATION_MS) {
				alertedThisSession = true;
				alertBannerActive = true;
				pendingChatNotification = true;
				lastAlertFgFps = Math.round(measuredTotalFps);
				lastAlertBaselineFps = Math.round(baselineFps);
				return true;
			}
		} else {
			belowThresholdMs = 0L;
		}
		return false;
	}

	/**
	 * Live client-tick entrypoint. Does zero work when {@code enableRegressionGuard} is false,
	 * when not in-world, or while a modal GUI screen is open.
	 */
	public void tickLive(boolean inWorld, boolean modalScreenOpen, int mcFps) {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		if (!cfg.enableRegressionGuard) {
			lastTickMs = 0L;
			belowThresholdMs = 0L;
			return;
		}
		if (!inWorld || modalScreenOpen || PixelScaleWizardController.get().isAbTestRunning()) {
			lastTickMs = 0L;
			belowThresholdMs = 0L;
			fgOffWarmupMs = 0L;
			return;
		}
		long now = System.currentTimeMillis();
		if (lastTickMs == 0L) {
			lastTickMs = now;
			return;
		}
		long dt = now - lastTickMs;
		if (dt < 500L) {
			return;
		}
		lastTickMs = now;

		PixelScaleEngine engine = PixelScaleEngine.get();
		boolean fgActive = cfg.enabled && engine.isFrameGenActiveForDisplay();
		float totalFps = fgActive ? engine.getMeasuredTotalFps() : mcFps;
		float offFps = (!fgActive && mcFps > 5) ? mcFps : 0.0f;
		step(true, fgActive, totalFps, offFps, dt);
	}
}
