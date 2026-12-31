package com.pixelscale.client.config;

import com.pixelscale.client.render.PixelScaleEngine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Single source of truth for all 24 PixelScale settings and the Recommended Profile action (25 controls).
 * Generates the tabbed settings screen, Sodium Basic page, and widget active/reason/sync behavior.
 */
public final class PixelScaleSettingRegistry {
	private PixelScaleSettingRegistry() {
	}

	public static List<SettingDef<?>> create(PixelScaleConfig cfg) {
		return create(cfg, PixelScaleAutoResolver::detectContext, () -> PixelScaleEngine.get().applyRecommendedPreset());
	}

	public static List<SettingDef<?>> create(
		PixelScaleConfig cfg,
		Supplier<PixelScaleAutoResolver.RuntimeContext> ctxSupplier,
		Runnable recommendedPresetAction
	) {
		Supplier<PixelScaleAutoResolver.RuntimeContext> ctx = (ctxSupplier != null)
			? ctxSupplier
			: PixelScaleAutoResolver::detectContext;
		Runnable presetRunner = (recommendedPresetAction != null)
			? recommendedPresetAction
			: () -> PixelScaleEngine.get().applyRecommendedPreset();

		List<SettingDef<?>> list = new ArrayList<>(25);

		// === TAB 1: BASIC (6 controls) ===
		list.add(new SettingDef<>(
			"recommended_preset",
			SettingDef.Tab.BASIC,
			SettingDef.Kind.ACTION,
			"pixelscale.option.recommended_preset",
			"pixelscale.tooltip.recommended_preset",
			() -> "",
			ignored -> presetRunner.run(),
			() -> true,
			() -> null,
			SettingDef.Impact.HIGH,
			SettingDef.Impact.HIGH,
			false,
			false,
			String.class,
			0.0f, 0.0f, "",
			true
		));

		list.add(new SettingDef<>(
			"enabled",
			SettingDef.Tab.BASIC,
			SettingDef.Kind.BOOL,
			"pixelscale.option.enabled",
			"pixelscale.tooltip.enabled",
			() -> cfg.enabled,
			val -> cfg.enabled = Boolean.TRUE.equals(val),
			() -> true,
			() -> null,
			SettingDef.Impact.HIGH,
			SettingDef.Impact.HIGH,
			false,
			false,
			Boolean.class,
			0.0f, 1.0f, Boolean.TRUE,
			true
		));

		list.add(new SettingDef<>(
			"frame_gen",
			SettingDef.Tab.BASIC,
			SettingDef.Kind.ENUM,
			"pixelscale.option.frame_gen",
			"pixelscale.tooltip.frame_gen",
			() -> cfg.frameGenMode,
			managed(cfg, val -> {
				cfg.frameGenMode = (val != null) ? val : PixelScaleConfig.FrameGenMode.OFF;
			}),
			() -> true,
			() -> cfg.enabled ? null : "pixelscale.inactive.mod_disabled",
			SettingDef.Impact.HIGH,
			SettingDef.Impact.MEDIUM,
			true,
			true,
			PixelScaleConfig.FrameGenMode.class,
			0.0f, 0.0f, PixelScaleConfig.FrameGenMode.ON_2X,
			true
		));

		list.add(new SettingDef<>(
			"upscale_quality",
			SettingDef.Tab.BASIC,
			SettingDef.Kind.ENUM,
			"pixelscale.option.upscale_quality",
			"pixelscale.tooltip.upscale_quality",
			() -> cfg.upscaleQuality,
			managed(cfg, val -> cfg.applyUpscaleQualitySelection(val)),
			() -> true,
			() -> cfg.enabled ? null : "pixelscale.inactive.mod_disabled",
			SettingDef.Impact.HIGH,
			SettingDef.Impact.HIGH,
			true,
			true,
			PixelScaleConfig.UpscaleQuality.class,
			0.0f, 0.0f, PixelScaleConfig.UpscaleQuality.OFF,
			true
		));

		list.add(new SettingDef<>(
			"sharpness",
			SettingDef.Tab.BASIC,
			SettingDef.Kind.PERCENT,
			"pixelscale.option.sharpness",
			"pixelscale.tooltip.sharpness",
			() -> cfg.rcasSharpness,
			managed(cfg, val -> cfg.rcasSharpness = clampFloat(val, 0.00f, 1.00f)),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (!(cfg.isUpscalingActive() || cfg.rcasAtNative)) {
					return "pixelscale.inactive.upscale_and_native_rcas_off";
				}
				return null;
			},
			SettingDef.Impact.LOW,
			SettingDef.Impact.MEDIUM,
			true,
			false,
			Float.class,
			0.00f, 1.00f, 0.28f,
			false
		));

		list.add(new SettingDef<>(
			"motion_blur",
			SettingDef.Tab.BASIC,
			SettingDef.Kind.PERCENT,
			"pixelscale.option.motion_blur",
			"pixelscale.tooltip.motion_blur",
			() -> cfg.motionBlurStrength,
			managed(cfg, val -> cfg.motionBlurStrength = clampFloat(val, 0.00f, 1.00f)),
			() -> true,
			() -> cfg.enabled ? null : "pixelscale.inactive.mod_disabled",
			SettingDef.Impact.LOW,
			SettingDef.Impact.MEDIUM,
			true,
			false,
			Float.class,
			0.00f, 1.00f, 0.00f,
			false
		));

		// === TAB 2: ADVANCED (9 controls) ===
		list.add(new SettingDef<>(
			"upscale_mode",
			SettingDef.Tab.ADVANCED,
			SettingDef.Kind.ENUM,
			"pixelscale.option.upscale_mode",
			"pixelscale.tooltip.upscale_mode",
			() -> cfg.upscaleMode,
			managed(cfg, val -> cfg.applyUpscaleModeSelection(val)),
			() -> true,
			() -> cfg.enabled ? null : "pixelscale.inactive.mod_disabled",
			SettingDef.Impact.MEDIUM,
			SettingDef.Impact.HIGH,
			true,
			true,
			PixelScaleConfig.UpscaleMode.class,
			0.0f, 0.0f, PixelScaleConfig.UpscaleMode.OFF,
			true
		));

		list.add(new SettingDef<>(
			"custom_scale",
			SettingDef.Tab.ADVANCED,
			SettingDef.Kind.PERCENT,
			"pixelscale.option.custom_scale",
			"pixelscale.tooltip.custom_scale",
			() -> cfg.customRenderScale,
			managed(cfg, val -> cfg.applyCustomRenderScaleSelection(clampFloat(val, 0.33f, 2.00f))),
			() -> true,
			() -> cfg.enabled ? null : "pixelscale.inactive.mod_disabled",
			SettingDef.Impact.HIGH,
			SettingDef.Impact.HIGH,
			true,
			true,
			Float.class,
			0.33f, 2.00f, 0.85f,
			true
		));

		list.add(new SettingDef<>(
			"target_fps",
			SettingDef.Tab.ADVANCED,
			SettingDef.Kind.INT,
			"pixelscale.option.target_fps",
			"pixelscale.tooltip.target_fps",
			() -> cfg.targetDynamicFps,
			val -> cfg.targetDynamicFps = clampInt(val, 30, 240),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (cfg.upscaleQuality != PixelScaleConfig.UpscaleQuality.DYNAMIC) {
					return "pixelscale.inactive.dynamic_only";
				}
				return null;
			},
			SettingDef.Impact.MEDIUM,
			SettingDef.Impact.MEDIUM,
			false,
			false,
			Integer.class,
			30.0f, 240.0f, 90,
			false
		));

		list.add(new SettingDef<>(
			"min_base_fps",
			SettingDef.Tab.ADVANCED,
			SettingDef.Kind.INT,
			"pixelscale.option.min_base_fps",
			"pixelscale.tooltip.min_base_fps",
			() -> cfg.adaptiveMinBaseFps,
			managed(cfg, val -> cfg.adaptiveMinBaseFps = clampInt(val, 15, 90)),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (!cfg.frameGenMode.adaptive) return "pixelscale.inactive.adaptive_fg_only";
				return null;
			},
			SettingDef.Impact.LOW,
			SettingDef.Impact.LOW,
			true,
			false,
			Integer.class,
			15.0f, 90.0f, 28,
			false
		));

		list.add(new SettingDef<>(
			"low_latency",
			SettingDef.Tab.ADVANCED,
			SettingDef.Kind.BOOL,
			"pixelscale.option.low_latency",
			"pixelscale.tooltip.low_latency",
			() -> cfg.lowLatencyFg,
			managed(cfg, val -> cfg.lowLatencyFg = Boolean.TRUE.equals(val)),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (cfg.frameGenMode == PixelScaleConfig.FrameGenMode.OFF) return "pixelscale.inactive.fg_off";
				return null;
			},
			SettingDef.Impact.NONE,
			SettingDef.Impact.LOW,
			true,
			false,
			Boolean.class,
			0.0f, 1.0f, Boolean.FALSE,
			false
		));

		list.add(new SettingDef<>(
			"eco_mode",
			SettingDef.Tab.ADVANCED,
			SettingDef.Kind.BOOL,
			"pixelscale.option.eco_mode",
			"pixelscale.tooltip.eco_mode",
			() -> cfg.ecoMode,
			managed(cfg, val -> {
				cfg.ecoMode = Boolean.TRUE.equals(val);
				PixelScaleAutoResolver.resolve(cfg, ctx.get());
			}),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (cfg.frameGenMode == PixelScaleConfig.FrameGenMode.OFF) return "pixelscale.inactive.fg_off";
				return null;
			},
			SettingDef.Impact.HIGH,
			SettingDef.Impact.LOW,
			true,
			false,
			Boolean.class,
			0.0f, 1.0f, Boolean.FALSE,
			true
		));

		list.add(new SettingDef<>(
			"rcas_native",
			SettingDef.Tab.ADVANCED,
			SettingDef.Kind.BOOL,
			"pixelscale.option.rcas_native",
			"pixelscale.tooltip.rcas_native",
			() -> cfg.rcasAtNative,
			managed(cfg, val -> cfg.rcasAtNative = Boolean.TRUE.equals(val)),
			() -> true,
			() -> cfg.enabled ? null : "pixelscale.inactive.mod_disabled",
			SettingDef.Impact.LOW,
			SettingDef.Impact.LOW,
			true,
			false,
			Boolean.class,
			0.0f, 1.0f, Boolean.FALSE,
			false
		));

		list.add(new SettingDef<>(
			"subpixel_jitter",
			SettingDef.Tab.ADVANCED,
			SettingDef.Kind.TRI,
			"pixelscale.option.subpixel_jitter",
			"pixelscale.tooltip.subpixel_jitter",
			() -> cfg.triSubPixelJitter,
			managed(cfg, val -> {
				cfg.triSubPixelJitter = (val != null) ? val : PixelScaleConfig.Tri.AUTO;
				PixelScaleAutoResolver.resolve(cfg, ctx.get());
			}),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (!cfg.upscaleMode.isTemporal()) return "pixelscale.inactive.temporal_upscaler_only";
				if (ctx.get().irisShadersActive()) return "pixelscale.inactive.iris_active";
				return null;
			},
			SettingDef.Impact.NONE,
			SettingDef.Impact.HIGH,
			true,
			false,
			PixelScaleConfig.Tri.class,
			0.0f, 0.0f, PixelScaleConfig.Tri.AUTO,
			false
		));

		list.add(new SettingDef<>(
			"negative_mip_bias",
			SettingDef.Tab.ADVANCED,
			SettingDef.Kind.TRI,
			"pixelscale.option.negative_mip_bias",
			"pixelscale.tooltip.negative_mip_bias",
			() -> cfg.triNegativeMipBias,
			managed(cfg, val -> {
				cfg.triNegativeMipBias = (val != null) ? val : PixelScaleConfig.Tri.AUTO;
				PixelScaleAutoResolver.resolve(cfg, ctx.get());
			}),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				PixelScaleAutoResolver.RuntimeContext c = ctx.get();
				if (c.vulkanBackend()) return "pixelscale.inactive.vulkan_unsupported";
				if (c.irisShadersActive()) return "pixelscale.inactive.iris_active";
				if (cfg.upscaleMode == PixelScaleConfig.UpscaleMode.OFF || cfg.getEffectiveRenderScale() >= 0.995f) {
					return "pixelscale.inactive.downscale_only";
				}
				return null;
			},
			SettingDef.Impact.NONE,
			SettingDef.Impact.MEDIUM,
			true,
			false,
			PixelScaleConfig.Tri.class,
			0.0f, 0.0f, PixelScaleConfig.Tri.AUTO,
			false
		));

		// === TAB 3: EXPERT (4 controls) ===
		list.add(new SettingDef<>(
			"depth_reproj",
			SettingDef.Tab.EXPERT,
			SettingDef.Kind.TRI,
			"pixelscale.option.depth_reproj",
			"pixelscale.tooltip.depth_reproj",
			() -> cfg.triUseDepthReprojection,
			managed(cfg, val -> {
				cfg.triUseDepthReprojection = (val != null) ? val : PixelScaleConfig.Tri.AUTO;
				PixelScaleAutoResolver.resolve(cfg, ctx.get());
			}),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (cfg.frameGenMode == PixelScaleConfig.FrameGenMode.OFF) return "pixelscale.inactive.fg_off";
				return null;
			},
			SettingDef.Impact.LOW,
			SettingDef.Impact.HIGH,
			true,
			false,
			PixelScaleConfig.Tri.class,
			0.0f, 0.0f, PixelScaleConfig.Tri.AUTO,
			false
		));

		list.add(new SettingDef<>(
			"optical_flow",
			SettingDef.Tab.EXPERT,
			SettingDef.Kind.TRI,
			"pixelscale.option.optical_flow",
			"pixelscale.tooltip.optical_flow",
			() -> cfg.triOpticalFlowRefinement,
			managed(cfg, val -> {
				cfg.triOpticalFlowRefinement = (val != null) ? val : PixelScaleConfig.Tri.AUTO;
				PixelScaleAutoResolver.resolve(cfg, ctx.get());
			}),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (cfg.frameGenMode == PixelScaleConfig.FrameGenMode.OFF) return "pixelscale.inactive.fg_off";
				return null;
			},
			SettingDef.Impact.MEDIUM,
			SettingDef.Impact.HIGH,
			true,
			false,
			PixelScaleConfig.Tri.class,
			0.0f, 0.0f, PixelScaleConfig.Tri.AUTO,
			false
		));

		list.add(new SettingDef<>(
			"fast_flow",
			SettingDef.Tab.EXPERT,
			SettingDef.Kind.TRI,
			"pixelscale.option.fast_flow",
			"pixelscale.tooltip.fast_flow",
			() -> cfg.triFastOpticalFlow,
			managed(cfg, val -> {
				cfg.triFastOpticalFlow = (val != null) ? val : PixelScaleConfig.Tri.AUTO;
				PixelScaleAutoResolver.resolve(cfg, ctx.get());
			}),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (cfg.frameGenMode == PixelScaleConfig.FrameGenMode.OFF) return "pixelscale.inactive.fg_off";
				return null;
			},
			SettingDef.Impact.MEDIUM,
			SettingDef.Impact.MEDIUM,
			true,
			false,
			PixelScaleConfig.Tri.class,
			0.0f, 0.0f, PixelScaleConfig.Tri.AUTO,
			false
		));

		list.add(new SettingDef<>(
			"confidence",
			SettingDef.Tab.EXPERT,
			SettingDef.Kind.PERCENT,
			"pixelscale.option.confidence",
			"pixelscale.tooltip.confidence",
			() -> cfg.flowConfidenceStrength,
			managed(cfg, val -> cfg.flowConfidenceStrength = clampFloat(val, 0.00f, 1.00f)),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (cfg.frameGenMode == PixelScaleConfig.FrameGenMode.OFF && !cfg.upscaleMode.isTemporal()) {
					return "pixelscale.inactive.fg_or_tsr_required";
				}
				return null;
			},
			SettingDef.Impact.NONE,
			SettingDef.Impact.MEDIUM,
			true,
			false,
			Float.class,
			0.00f, 1.00f, 0.75f,
			false
		));

		// === TAB 4: TOOLS & DIAGNOSTICS (6 controls) ===
		list.add(new SettingDef<>(
			"split_compare",
			SettingDef.Tab.TOOLS,
			SettingDef.Kind.BOOL,
			"pixelscale.option.split_compare",
			"pixelscale.tooltip.split_compare",
			() -> cfg.splitScreenCompare,
			val -> cfg.splitScreenCompare = Boolean.TRUE.equals(val),
			() -> true,
			() -> cfg.enabled ? null : "pixelscale.inactive.mod_disabled",
			SettingDef.Impact.LOW,
			SettingDef.Impact.NONE,
			false,
			false,
			Boolean.class,
			0.0f, 1.0f, Boolean.FALSE,
			false
		));

		list.add(new SettingDef<>(
			"split_pos",
			SettingDef.Tab.TOOLS,
			SettingDef.Kind.PERCENT,
			"pixelscale.option.split_pos",
			"pixelscale.tooltip.split_pos",
			() -> cfg.splitScreenPosition,
			val -> cfg.splitScreenPosition = clampFloat(val, 0.10f, 0.90f),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (!cfg.splitScreenCompare) return "pixelscale.inactive.split_off";
				return null;
			},
			SettingDef.Impact.NONE,
			SettingDef.Impact.NONE,
			false,
			false,
			Float.class,
			0.10f, 0.90f, 0.50f,
			false
		));

		list.add(new SettingDef<>(
			"f3_info",
			SettingDef.Tab.TOOLS,
			SettingDef.Kind.BOOL,
			"pixelscale.option.f3_info",
			"pixelscale.tooltip.f3_info",
			() -> cfg.showF3DebugInfo,
			val -> cfg.showF3DebugInfo = Boolean.TRUE.equals(val),
			() -> true,
			() -> null,
			SettingDef.Impact.NONE,
			SettingDef.Impact.NONE,
			false,
			false,
			Boolean.class,
			0.0f, 1.0f, Boolean.TRUE,
			false
		));

		list.add(new SettingDef<>(
			"overlay",
			SettingDef.Tab.TOOLS,
			SettingDef.Kind.BOOL,
			"pixelscale.option.overlay",
			"pixelscale.tooltip.overlay",
			() -> cfg.showHudOverlay,
			val -> cfg.showHudOverlay = Boolean.TRUE.equals(val),
			() -> true,
			() -> cfg.enabled ? null : "pixelscale.inactive.mod_disabled",
			SettingDef.Impact.NONE,
			SettingDef.Impact.NONE,
			false,
			false,
			Boolean.class,
			0.0f, 1.0f, Boolean.FALSE,
			false
		));

		list.add(new SettingDef<>(
			"frame_graph",
			SettingDef.Tab.TOOLS,
			SettingDef.Kind.BOOL,
			"pixelscale.option.frame_graph",
			"pixelscale.tooltip.frame_graph",
			() -> cfg.showFrameTimeGraph,
			val -> cfg.showFrameTimeGraph = Boolean.TRUE.equals(val),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (!cfg.showHudOverlay) return "pixelscale.inactive.overlay_off";
				return null;
			},
			SettingDef.Impact.NONE,
			SettingDef.Impact.NONE,
			false,
			false,
			Boolean.class,
			0.0f, 1.0f, Boolean.TRUE,
			false
		));

		list.add(new SettingDef<>(
			"debug_flow",
			SettingDef.Tab.TOOLS,
			SettingDef.Kind.BOOL,
			"pixelscale.option.debug_flow",
			"pixelscale.tooltip.debug_flow",
			() -> cfg.debugShowMotionVectors,
			val -> cfg.debugShowMotionVectors = Boolean.TRUE.equals(val),
			() -> true,
			() -> {
				if (!cfg.enabled) return "pixelscale.inactive.mod_disabled";
				if (cfg.frameGenMode == PixelScaleConfig.FrameGenMode.OFF) return "pixelscale.inactive.fg_off";
				return null;
			},
			SettingDef.Impact.NONE,
			SettingDef.Impact.NONE,
			false,
			false,
			Boolean.class,
			0.0f, 1.0f, Boolean.FALSE,
			false
		));

		return Collections.unmodifiableList(list);
	}

	public static List<SettingDef<?>> entriesForTab(List<SettingDef<?>> all, SettingDef.Tab tab) {
		List<SettingDef<?>> out = new ArrayList<>();
		for (SettingDef<?> def : all) {
			if (def.tab() == tab) {
				out.add(def);
			}
		}
		return out;
	}

	public static SettingDef<?> findById(List<SettingDef<?>> all, String id) {
		for (SettingDef<?> def : all) {
			if (def.id().equals(id)) {
				return def;
			}
		}
		return null;
	}

	/** Returns the currently resolved effective boolean value for a Tri-state setting ID. */
	public static boolean getResolvedTriBoolean(PixelScaleConfig cfg, String id) {
		return switch (id) {
			case "depth_reproj" -> cfg.useDepthReprojection;
			case "optical_flow" -> cfg.opticalFlowRefinement;
			case "fast_flow" -> cfg.fastOpticalFlow;
			case "subpixel_jitter" -> cfg.subPixelJitter;
			case "negative_mip_bias" -> cfg.negativeMipBias;
			default -> false;
		};
	}

	public static String enumTranslationKey(Object value) {
		if (value instanceof PixelScaleConfig.FrameGenMode m) return m.translationKey;
		if (value instanceof PixelScaleConfig.UpscaleMode m) return m.translationKey;
		if (value instanceof PixelScaleConfig.UpscaleQuality q) return q.translationKey;
		if (value instanceof PixelScaleConfig.Tri t) return t.translationKey;
		if (value instanceof PixelScaleConfig.Profile p) return p.translationKey;
		return String.valueOf(value);
	}

	private static <T> Consumer<T> managed(PixelScaleConfig cfg, Consumer<T> delegate) {
		return val -> {
			delegate.accept(val);
			cfg.activeProfile = PixelScaleConfig.Profile.CUSTOM;
		};
	}

	private static float clampFloat(Float val, float min, float max) {
		float v = (val != null && Float.isFinite(val)) ? val : min;
		return Math.max(min, Math.min(max, v));
	}

	private static int clampInt(Integer val, int min, int max) {
		int v = (val != null) ? val : min;
		return Math.max(min, Math.min(max, v));
	}
}
