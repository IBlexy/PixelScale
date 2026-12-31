package com.pixelscale.client.config;

/**
 * Pure UI-side 10-second Keep / Revert state machine for risky display changes
 * (Frame Generation mode, Upscale mode, Upscale quality, Custom scale).
 */
public final class PixelScalePendingRevert {
	public static final long TIMEOUT_MS = 10_000L;

	private boolean pending;
	private long deadlineMs;
	private PixelScaleConfig.Profile prevProfile;
	private PixelScaleConfig.FrameGenMode prevFrameGenMode;
	private PixelScaleConfig.UpscaleMode prevUpscaleMode;
	private PixelScaleConfig.UpscaleQuality prevUpscaleQuality;
	private float prevCustomRenderScale;

	public void captureBeforeRiskyChange(PixelScaleConfig cfg, long nowMs) {
		if (cfg == null) {
			return;
		}
		if (!pending) {
			prevProfile = cfg.activeProfile;
			prevFrameGenMode = cfg.frameGenMode;
			prevUpscaleMode = cfg.upscaleMode;
			prevUpscaleQuality = cfg.upscaleQuality;
			prevCustomRenderScale = cfg.customRenderScale;
			pending = true;
		}
		deadlineMs = nowMs + TIMEOUT_MS;
	}

	public boolean isPending() {
		return pending;
	}

	public int remainingSeconds(long nowMs) {
		if (!pending) {
			return 0;
		}
		long rem = deadlineMs - nowMs;
		if (rem <= 0L) {
			return 0;
		}
		return (int) ((rem + 999L) / 1000L);
	}

	public boolean isExpired(long nowMs) {
		return pending && nowMs >= deadlineMs;
	}

	public void keep() {
		pending = false;
		deadlineMs = 0L;
	}

	public boolean revert(PixelScaleConfig cfg) {
		if (!pending || cfg == null) {
			pending = false;
			return false;
		}
		cfg.activeProfile = prevProfile != null ? prevProfile : PixelScaleConfig.Profile.CUSTOM;
		cfg.frameGenMode = prevFrameGenMode != null ? prevFrameGenMode : PixelScaleConfig.FrameGenMode.ON_2X;
		cfg.upscaleMode = prevUpscaleMode != null ? prevUpscaleMode : PixelScaleConfig.UpscaleMode.OFF;
		cfg.upscaleQuality = prevUpscaleQuality != null ? prevUpscaleQuality : PixelScaleConfig.UpscaleQuality.OFF;
		cfg.customRenderScale = prevCustomRenderScale;
		cfg.clampValues();
		pending = false;
		deadlineMs = 0L;
		return true;
	}
}
