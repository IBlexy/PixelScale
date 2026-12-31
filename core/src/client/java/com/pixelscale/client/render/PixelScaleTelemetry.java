package com.pixelscale.client.render;

import com.pixelscale.client.config.PixelScaleConfig;

import java.util.Locale;

/**
 * Pure telemetry formatting and shared HUD rendering (corner overlay, mini frame-time sparkline,
 * and live split-screen comparison divider) across all Minecraft versions and modloaders.
 */
public final class PixelScaleTelemetry {
	private static final int GRAPH_MAX_SAMPLES = 64;
	private static final int GRAPH_HEIGHT_PX = 20;
	private static final float GRAPH_SCALE_MAX_MS = 50.0f;
	private static final ThreadLocal<float[]> GRAPH_SCRATCH = ThreadLocal.withInitial(() -> new float[GRAPH_MAX_SAMPLES]);

	public interface HudDrawOps {
		int guiWidth();

		int guiHeight();

		int stringWidth(String text);

		void fill(int x1, int y1, int x2, int y2, int color);

		void drawText(String text, int x, int y, int color);
	}

	private PixelScaleTelemetry() {
	}

	public static String resolveUpscalerLabel(PixelScaleConfig.UpscaleMode mode) {
		if (mode == PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL) {
			return "TSR-FSR";
		}
		if (mode == PixelScaleConfig.UpscaleMode.XESS_TEMPORAL) {
			return "TSR-XeSS";
		}
		return "FSR 1.0";
	}

	public static String formatWorkTimeTag(PixelScaleEngine engine) {
		float frameMs = engine.getSmoothedPresentedFrameMs();
		if (frameMs <= 0.05f) {
			frameMs = engine.getSmoothedRealWorkMs();
		}
		if (engine.isGpuTimeValid()) {
			return String.format(Locale.ROOT, "GPU %.1fms / %.1fms", engine.getSmoothedGpuWorkMs(), frameMs);
		}
		return String.format(Locale.ROOT, "%.1fms", frameMs);
	}

	public static String formatF3Line() {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		if (!cfg.enabled) {
			return "\u00A7b[PixelScale] \u00A7cOFF";
		}
		PixelScaleEngine engine = PixelScaleEngine.get();
		if (engine.isNonGlBackendActive()) {
			return "\u00A7b[PixelScale] \u00A7e" + engine.getGraphicsBackendName()
				+ " Backend \u00A77(Switch Graphics Backend -> OpenGL in Video Settings)";
		}
		int realFps = engine.getMeasuredRealFps();
		int totalFps = engine.getMeasuredTotalFps();
		int lowFps = engine.getMeasuredOnePercentLowFps();
		String timeTag = formatWorkTimeTag(engine);
		String lowAndTime = String.format(Locale.ROOT, "\u00A77 | 1%% Low: \u00A7f%d\u00A77 (\u00A7f%s\u00A77)", lowFps, timeTag);

		String fgState;
		if (engine.isFrameGenActiveForDisplay()) {
			int mult = engine.getActiveFgMultiplier();
			int genFps = Math.max(0, totalFps - realFps);
			String latTag = cfg.lowLatencyFg ? " LL" : "";
			String ecoTag = cfg.ecoMode ? " Eco" : "";
			fgState = "\u00A7aFG " + mult + "x" + latTag + ecoTag + "\u00A77 (\u00A7f" + realFps
				+ "\u00A77->\u00A7a" + totalFps + " fps\u00A77, +\u00A7b" + genFps + " gen\u00A77)" + lowAndTime;
		} else if (cfg.frameGenMode == PixelScaleConfig.FrameGenMode.MATCH_HZ) {
			fgState = "\u00A7aFG Match-Hz (Native)\u00A77 (\u00A7f" + realFps + " fps\u00A77)" + lowAndTime;
		} else if (cfg.frameGenMode.adaptive) {
			fgState = "\u00A7eFG Paused (<" + cfg.adaptiveMinBaseFps + " fps)" + lowAndTime;
		} else {
			fgState = "\u00A78FG Off\u00A77 (\u00A7f" + realFps + " fps\u00A77)" + lowAndTime;
		}

		String fsrLabel = resolveUpscalerLabel(cfg.upscaleMode);
		boolean nativeRcas = cfg.enabled && cfg.rcasAtNative && cfg.rcasSharpness > 0.001f;
		String dynTag = (cfg.upscaleQuality == PixelScaleConfig.UpscaleQuality.DYNAMIC) ? " Dyn" : "";
		int scalePct = Math.round(cfg.getEffectiveRenderScale() * 100f);
		String resTag = (engine.getLastNativeWidth() > 0 && engine.getLastNativeHeight() > 0)
			? ("\u00A77" + String.format(Locale.ROOT, " (%dx%d->%dx%d)",
				engine.getLastWorldWidth(), engine.getLastWorldHeight(),
				engine.getLastNativeWidth(), engine.getLastNativeHeight()))
			: "";
		String fsrState;
		if (cfg.isNativeAaActive()) {
			fsrState = "\u00A7e" + fsrLabel + " Native AA 100%" + resTag;
		} else if (cfg.isRenderScaleModified()) {
			String kindPrefix = (scalePct > 100) ? "SSAA " : "";
			fsrState = "\u00A7e" + String.format(Locale.ROOT, "%s%s%s %d%%", kindPrefix, fsrLabel, dynTag, scalePct) + resTag;
		} else {
			fsrState = (nativeRcas ? "\u00A7fNative 100% + RCAS" : "\u00A7fNative 100%") + resTag;
		}

		String passTag = (engine.isCustomGpuBackendActive() || !engine.isGpuTimeValid())
			? String.format(Locale.ROOT, "\u00A77 | CPU Submit \u00A7f%.2fms", engine.getSmoothedPassMs())
			: String.format(Locale.ROOT, "\u00A77 | Pass \u00A7f%.2fms", engine.getSmoothedPassMs());
		String mbTag = cfg.isMotionBlurActive()
			? ("\u00A77 | \u00A7bMB " + Math.round(cfg.motionBlurStrength * 100f) + "%")
			: "";
		String irisTag = engine.isIrisShaderActiveCached() ? "\u00A7d [Iris]" : "";
		String backendName = engine.getGraphicsBackendName();
		String backendTag = engine.isCustomGpuBackendActive()
			? (" \u00A76[" + backendName + "]")
			: (" \u00A77[" + backendName + "]");
		return "\u00A7b[PixelScale" + backendTag + "\u00A7b] \u00A7r" + fgState + passTag + "\u00A77 | \u00A7r" + fsrState + mbTag + irisTag;
	}

	public static String formatHudLine1() {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		PixelScaleEngine engine = PixelScaleEngine.get();
		String modeTag = engine.isFrameGenActiveForDisplay()
			? ("FG " + engine.getActiveFgMultiplier() + "x" + (cfg.lowLatencyFg ? " LL" : "") + (cfg.ecoMode ? " Eco" : ""))
			: (cfg.frameGenMode == PixelScaleConfig.FrameGenMode.MATCH_HZ ? "FG Hz" : "FG Off");
		String fsrLabel = resolveUpscalerLabel(cfg.upscaleMode);
		boolean nativeRcas = cfg.enabled && cfg.rcasAtNative && cfg.rcasSharpness > 0.001f;
		String dynTag = (cfg.upscaleQuality == PixelScaleConfig.UpscaleQuality.DYNAMIC) ? " Dyn" : "";
		int scalePct = Math.round(cfg.getEffectiveRenderScale() * 100f);
		String fsrTag;
		if (cfg.isNativeAaActive()) {
			fsrTag = fsrLabel + " AA 100%";
		} else if (cfg.isRenderScaleModified()) {
			fsrTag = String.format(Locale.ROOT, "%s%s%s %d%%", scalePct > 100 ? "SSAA " : "", fsrLabel, dynTag, scalePct);
		} else {
			fsrTag = nativeRcas ? "Native+RCAS" : "Native 100%";
		}
		String mbTag = cfg.isMotionBlurActive() ? (" | MB " + Math.round(cfg.motionBlurStrength * 100f) + "%") : "";
		String vkTag = engine.isCustomGpuBackendActive() ? " VK" : "";
		return String.format(Locale.ROOT, "PixelScale%s [%s | %s%s]", vkTag, modeTag, fsrTag, mbTag);
	}

	public static String formatHudLine2() {
		PixelScaleEngine engine = PixelScaleEngine.get();
		return String.format(
			Locale.ROOT,
			"FPS: %d -> %d (1%%: %d | %s) | %dx%d -> %dx%d%s",
			engine.getMeasuredRealFps(),
			engine.getMeasuredTotalFps(),
			engine.getMeasuredOnePercentLowFps(),
			formatWorkTimeTag(engine),
			engine.getLastWorldWidth(), engine.getLastWorldHeight(),
			engine.getLastNativeWidth(), engine.getLastNativeHeight(),
			engine.isIrisShaderActiveCached() ? " [Iris]" : ""
		);
	}

	public static String formatScreenStatus() {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		PixelScaleEngine engine = PixelScaleEngine.get();
		if (engine.isNonGlBackendActive()) {
			return engine.getGraphicsBackendName() + " backend detected — OpenGL required (Video Settings -> Graphics Backend -> OpenGL)";
		}
		int scalePct = Math.round(cfg.getEffectiveRenderScale() * 100f);
		String fgPrefix = engine.isFrameGenActiveForDisplay()
			? ("FG " + engine.getActiveFgMultiplier() + "x  |  ")
			: "";
		boolean warnHighMult = cfg.enabled
			&& (cfg.frameGenMode == PixelScaleConfig.FrameGenMode.ON_3X || cfg.frameGenMode == PixelScaleConfig.FrameGenMode.ON_4X)
			&& engine.getMeasuredRealFps() > 0
			&& engine.getMeasuredRealFps() < 45;
		String advisory = warnHighMult ? "  |  3x/4x Rec: 45+ FPS" : "";
		String vkBadge = engine.isCustomGpuBackendActive() ? " [Vulkan]" : "";
		return String.format(
			Locale.ROOT,
			"%sFPS: %d -> %d (1%% Low: %d | %s)  |  %d%% (%dx%d -> %dx%d)%s%s",
			fgPrefix,
			engine.getMeasuredRealFps(),
			engine.getMeasuredTotalFps(),
			engine.getMeasuredOnePercentLowFps(),
			formatWorkTimeTag(engine),
			scalePct,
			engine.getLastWorldWidth(),
			engine.getLastWorldHeight(),
			engine.getLastNativeWidth(),
			engine.getLastNativeHeight(),
			vkBadge,
			advisory
		);
	}

	public static int computeGraphBarHeight(float frameMs, int maxPx) {
		if (maxPx <= 1) {
			return 1;
		}
		float norm = Math.max(0.0f, Math.min(1.0f, frameMs / GRAPH_SCALE_MAX_MS));
		return Math.max(1, Math.min(maxPx, Math.round(norm * maxPx)));
	}

	public static int computeGraphBarColor(float frameMs) {
		if (frameMs <= 16.8f) {
			return 0xCC4AF2A1;
		}
		if (frameMs <= 28.0f) {
			return 0xCCF5C84C;
		}
		return 0xCCF25C5C;
	}

	public static int compute60FpsLineOffsetFromBottom(int maxPx) {
		return Math.max(1, Math.min(Math.max(1, maxPx - 1), Math.round((16.67f / GRAPH_SCALE_MAX_MS) * maxPx)));
	}

	/**
	 * Renders both the Live Split-Screen Comparison divider/labels (when {@code splitScreenCompare} is on)
	 * and the Corner Telemetry + Mini Frame-Time Graph HUD (when {@code showHudOverlay} is on).
	 */
	public static void renderHudElements(HudDrawOps ops, String leftCompareLabel, String rightCompareLabel) {
		if (ops == null) {
			return;
		}
		PixelScaleConfig cfg = PixelScaleConfig.get();
		if (!cfg.enabled) {
			return;
		}

		if (cfg.splitScreenCompare) {
			int guiW = ops.guiWidth();
			int guiH = ops.guiHeight();
			if (guiW > 8 && guiH > 8) {
				int splitX = PixelScaleMath.computeSplitPixelX(guiW, cfg.splitScreenPosition);
				ops.fill(splitX - 1, 0, splitX + 1, guiH, 0xCC4FF5D0);

				String leftTxt = (leftCompareLabel != null && !leftCompareLabel.isEmpty()) ? leftCompareLabel : "< Native OFF";
				String rightTxt = (rightCompareLabel != null && !rightCompareLabel.isEmpty()) ? rightCompareLabel : "PixelScale ON >";
				int lw = ops.stringWidth(leftTxt);
				int rw = ops.stringWidth(rightTxt);
				int badgeY = Math.min(Math.max(8, guiH - 26), 36);
				int lx = Math.max(4, splitX - lw - 10);
				int rx = Math.min(Math.max(4, guiW - rw - 8), splitX + 6);

				ops.fill(lx - 3, badgeY - 2, lx + lw + 3, badgeY + 11, 0xAA10141A);
				ops.drawText(leftTxt, lx, badgeY, 0xFFFFB088);
				ops.fill(rx - 3, badgeY - 2, rx + rw + 3, badgeY + 11, 0xAA10141A);
				ops.drawText(rightTxt, rx, badgeY, 0xFF7CF7D4);
			}
		}

		if (!cfg.showHudOverlay) {
			return;
		}

		String line1 = formatHudLine1();
		String line2 = formatHudLine2();
		int textW = Math.max(ops.stringWidth(line1), ops.stringWidth(line2));
		int graphW = GRAPH_MAX_SAMPLES * 2;
		boolean showGraph = cfg.showFrameTimeGraph;
		int boxW = Math.max(textW, showGraph ? graphW : 0) + 10;
		int boxH = showGraph ? (28 + GRAPH_HEIGHT_PX + 4) : 25;
		int x = 6;
		int y = 6;

		ops.fill(x, y, x + boxW, y + boxH, 0x8810141A);
		ops.drawText(line1, x + 5, y + 4, 0xFF7CF7D4);
		ops.drawText(line2, x + 5, y + 14, 0xFFE5EEF5);

		if (showGraph) {
			int gx = x + 5;
			int gyTop = y + 26;
			int gyBottom = gyTop + GRAPH_HEIGHT_PX;
			ops.fill(gx, gyTop, gx + graphW, gyBottom, 0x66080B10);

			int refY = gyBottom - compute60FpsLineOffsetFromBottom(GRAPH_HEIGHT_PX);
			ops.fill(gx, refY, gx + graphW, refY + 1, 0x447CF7D4);

			float[] buf = GRAPH_SCRATCH.get();
			int count = PixelScaleEngine.get().copyRecentFrameTimes(buf);
			int startBar = GRAPH_MAX_SAMPLES - count;
			for (int i = 0; i < count; i++) {
				float ms = buf[i];
				int bh = computeGraphBarHeight(ms, GRAPH_HEIGHT_PX);
				int bx = gx + (startBar + i) * 2;
				ops.fill(bx, gyBottom - bh, bx + 2, gyBottom, computeGraphBarColor(ms));
			}
		}
	}
}
