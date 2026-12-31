package com.pixelscale.client.config;

import com.pixelscale.client.render.IrisCompatBridge;
import com.pixelscale.client.render.PixelScaleEngine;
import com.pixelscale.client.render.PixelScaleMath;

/**
 * Pure resolver for Tri-state ("Auto / On / Off") settings and layered presets (Profiles).
 * Writes resolved effective booleans directly into existing {@link PixelScaleConfig} fields
 * so the render engine reads them unchanged.
 */
public final class PixelScaleAutoResolver {
	public record RuntimeContext(
		boolean vulkanBackend,
		boolean irisShadersActive,
		PixelScaleMath.HardwareTier hardwareTier,
		int nativeWidth,
		int nativeHeight,
		boolean mobileGlesWrapper
	) {
		public RuntimeContext(
			boolean vulkanBackend,
			boolean irisShadersActive,
			PixelScaleMath.HardwareTier hardwareTier,
			int nativeWidth,
			int nativeHeight
		) {
			this(vulkanBackend, irisShadersActive, hardwareTier, nativeWidth, nativeHeight, false);
		}

		public static RuntimeContext defaults() {
			return new RuntimeContext(false, false, PixelScaleMath.HardwareTier.MAINSTREAM, 1920, 1080, false);
		}
	}

	private static volatile PixelScaleMath.HardwareTier lastKnownTier = PixelScaleMath.HardwareTier.MAINSTREAM;
	private static volatile boolean hardwareTierDetected;
	private static int tickCounter;
	private static boolean runtimeInitialized;
	private static boolean lastObservedVulkan;
	private static boolean lastObservedIris;

	private PixelScaleAutoResolver() {
	}

	public static void rememberHardwareTier(PixelScaleMath.HardwareTier tier) {
		if (tier != null) {
			lastKnownTier = tier;
			hardwareTierDetected = true;
		}
	}

	private static void ensureHardwareTierDetected() {
		if (hardwareTierDetected) {
			return;
		}
		try {
			String[] gpu = com.pixelscale.client.diagnostics.PixelScaleDiagnostics.detectGpuAndDriver(PixelScaleEngine.get());
			if (gpu != null && gpu.length > 0 && gpu[0] != null && !gpu[0].isBlank() && !"unknown".equalsIgnoreCase(gpu[0])) {
				lastKnownTier = PixelScaleMath.classifyHardware(gpu[0]);
				hardwareTierDetected = true;
			}
		} catch (Throwable ignored) {
		}
	}

	public static boolean isRuntimeVulkanBackend() {
		try {
			PixelScaleEngine engine = PixelScaleEngine.get();
			if (engine.isCustomGpuBackendActive()) {
				return true;
			}
			String name = engine.getGraphicsBackendName();
			return name != null && name.toLowerCase(java.util.Locale.ROOT).contains("vulkan");
		} catch (Throwable ignored) {
			return false;
		}
	}

	public static RuntimeContext detectContext() {
		ensureHardwareTierDetected();
		boolean vulkan = isRuntimeVulkanBackend();
		boolean mobile = !vulkan && com.pixelscale.client.gl.MobileGlCompat.isCachedMobileWrapper();
		boolean iris = false;
		int w = 1920;
		int h = 1080;
		try {
			iris = IrisCompatBridge.isShaderPackInUse();
			PixelScaleEngine engine = PixelScaleEngine.get();
			if (engine.getLastNativeWidth() > 0 && engine.getLastNativeHeight() > 0) {
				w = engine.getLastNativeWidth();
				h = engine.getLastNativeHeight();
			}
		} catch (Throwable ignored) {
		}
		PixelScaleMath.HardwareTier tier = mobile ? PixelScaleMath.HardwareTier.INTEGRATED : lastKnownTier;
		return new RuntimeContext(vulkan, iris, tier, w, h, mobile);
	}

	public static boolean resolveTriValue(PixelScaleConfig.Tri tri, boolean autoValue) {
		if (tri == PixelScaleConfig.Tri.ON) {
			return true;
		}
		if (tri == PixelScaleConfig.Tri.OFF) {
			return false;
		}
		return autoValue;
	}

	/**
	 * Resolves all Tri-state fields into their corresponding effective boolean fields on {@code cfg}.
	 * Returns {@code true} if at least one effective boolean value changed.
	 */
	public static boolean resolve(PixelScaleConfig cfg, RuntimeContext ctx) {
		if (cfg == null) {
			return false;
		}
		RuntimeContext c = (ctx != null) ? ctx : RuntimeContext.defaults();
		PixelScaleMath.HardwareTier tier = (c.hardwareTier() != null)
			? c.hardwareTier()
			: PixelScaleMath.HardwareTier.MAINSTREAM;

		boolean newDepthReproj = resolveTriValue(cfg.triUseDepthReprojection, true);
		boolean newOpticalFlow = resolveTriValue(cfg.triOpticalFlowRefinement, true);
		boolean newFastFlow = resolveTriValue(
			cfg.triFastOpticalFlow,
			cfg.ecoMode || c.mobileGlesWrapper() || tier == PixelScaleMath.HardwareTier.INTEGRATED
		);
		boolean newSubPixelJitter = resolveTriValue(cfg.triSubPixelJitter, !c.irisShadersActive());
		boolean newNegativeMipBias = resolveTriValue(
			cfg.triNegativeMipBias,
			!c.vulkanBackend() && !c.mobileGlesWrapper() && !c.irisShadersActive()
		);

		boolean changed = (cfg.useDepthReprojection != newDepthReproj)
			|| (cfg.opticalFlowRefinement != newOpticalFlow)
			|| (cfg.fastOpticalFlow != newFastFlow)
			|| (cfg.subPixelJitter != newSubPixelJitter)
			|| (cfg.negativeMipBias != newNegativeMipBias);

		cfg.useDepthReprojection = newDepthReproj;
		cfg.opticalFlowRefinement = newOpticalFlow;
		cfg.fastOpticalFlow = newFastFlow;
		cfg.subPixelJitter = newSubPixelJitter;
		cfg.negativeMipBias = newNegativeMipBias;
		return changed;
	}

	/**
	 * Applies a profile deterministically and idempotently. {@link PixelScaleConfig.Profile#AUTO}
	 * reuses {@link PixelScaleConfig#applyRecommendedPreset} without duplicating tier logic.
	 */
	public static String applyProfile(PixelScaleConfig cfg, PixelScaleConfig.Profile profile, RuntimeContext ctx) {
		if (cfg == null) {
			return "";
		}
		PixelScaleConfig.Profile target = (profile != null) ? profile : PixelScaleConfig.Profile.CUSTOM;
		RuntimeContext c = (ctx != null) ? ctx : detectContext();
		if (target == PixelScaleConfig.Profile.CUSTOM) {
			cfg.activeProfile = PixelScaleConfig.Profile.CUSTOM;
			resolve(cfg, c);
			return "";
		}
		if (target == PixelScaleConfig.Profile.AUTO) {
			String summary = cfg.applyRecommendedPreset(
				c.hardwareTier(),
				c.nativeWidth(),
				c.nativeHeight(),
				c.irisShadersActive()
			);
			cfg.activeProfile = PixelScaleConfig.Profile.AUTO;
			cfg.resetTriToAuto();
			resolve(cfg, c);
			return summary;
		}

		cfg.enabled = true;
		cfg.adaptiveMinBaseFps = 28;
		cfg.lowLatencyFg = false;
		cfg.rcasAtNative = true;
		cfg.motionBlurStrength = 0.0f;
		cfg.resetTriToAuto();

		switch (target) {
			case LOW_END -> {
				cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.PERFORMANCE);
				cfg.upscaleMode = PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL;
				cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ADAPTIVE_2X;
				cfg.ecoMode = false;
				cfg.rcasSharpness = 0.40f;
				cfg.flowConfidenceStrength = 0.75f;
				cfg.triFastOpticalFlow = PixelScaleConfig.Tri.ON;
			}
			case BALANCED -> {
				cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.QUALITY);
				cfg.upscaleMode = PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL;
				cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_2X;
				cfg.ecoMode = false;
				cfg.rcasSharpness = 0.35f;
				cfg.flowConfidenceStrength = 0.75f;
			}
			case QUALITY -> {
				cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.NATIVE_AA);
				cfg.upscaleMode = PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL;
				cfg.frameGenMode = PixelScaleConfig.FrameGenMode.MATCH_HZ;
				cfg.ecoMode = false;
				cfg.rcasSharpness = 0.20f;
				cfg.flowConfidenceStrength = 0.80f;
				cfg.triFastOpticalFlow = PixelScaleConfig.Tri.OFF;
			}
			case BATTERY -> {
				cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.BALANCED);
				cfg.upscaleMode = PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL;
				cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_2X;
				cfg.ecoMode = true;
				cfg.rcasSharpness = 0.30f;
				cfg.flowConfidenceStrength = 0.75f;
				cfg.triFastOpticalFlow = PixelScaleConfig.Tri.AUTO;
			}
			default -> {
			}
		}

		cfg.activeProfile = target;
		cfg.clampValues();
		resolve(cfg, c);
		return "";
	}

	/** Called once after client platform initialization so Vulkan vs OpenGL auto-defaults apply immediately. */
	public static void syncOnBackendInit() {
		RuntimeContext ctx = detectContext();
		lastObservedVulkan = ctx.vulkanBackend();
		lastObservedIris = ctx.irisShadersActive();
		runtimeInitialized = true;
		tickCounter = 0;
		resolve(PixelScaleConfig.get(), ctx);
	}

	/**
	 * Cheap once-per-second client-tick poll (every 20 ticks) that re-resolves Tri.AUTO settings
	 * whenever Iris shaders are toggled (e.g. K hotkey) or backend state changes.
	 */
	public static void tickRuntime() {
		tickCounter++;
		if (runtimeInitialized && (tickCounter % 20) != 0) {
			return;
		}
		boolean vulkan = isRuntimeVulkanBackend();
		boolean iris = IrisCompatBridge.isShaderPackInUse();
		if (runtimeInitialized && vulkan == lastObservedVulkan && iris == lastObservedIris) {
			return;
		}
		runtimeInitialized = true;
		lastObservedVulkan = vulkan;
		lastObservedIris = iris;
		PixelScaleConfig cfg = PixelScaleConfig.get();
		if (resolve(cfg, detectContext())) {
			PixelScaleEngine.get().invalidateHistory();
		}
	}
}
