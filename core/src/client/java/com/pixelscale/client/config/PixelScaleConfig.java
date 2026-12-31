package com.pixelscale.client.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pixelscale.client.PixelScaleLog;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class PixelScaleConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Set<String> KNOWN_FIELD_NAMES = collectKnownFieldNames();
	private static volatile Path configDirOverride;

	private static Set<String> collectKnownFieldNames() {
		Set<String> names = new HashSet<>();
		for (Field f : PixelScaleConfig.class.getDeclaredFields()) {
			int mod = f.getModifiers();
			if (!Modifier.isStatic(mod) && !Modifier.isTransient(mod)) {
				names.add(f.getName());
			}
		}
		return names;
	}

	public static void setConfigDir(Path dir) {
		configDirOverride = dir;
	}

	private static Path resolveConfigDir() {
		if (configDirOverride != null) {
			return configDirOverride;
		}
		try {
			Class<?> cls = Class.forName("net.fabricmc.loader.api.FabricLoader");
			Object loader = cls.getMethod("getInstance").invoke(null);
			Object path = cls.getMethod("getConfigDir").invoke(loader);
			if (path instanceof Path p) {
				return p;
			}
		} catch (Throwable ignored) {
		}
		for (String fmlPathsClass : new String[] {
			"net.neoforged.fml.loading.FMLPaths",
			"net.minecraftforge.fml.loading.FMLPaths"
		}) {
			try {
				Class<?> cls = Class.forName(fmlPathsClass);
				Object configDirConst = cls.getField("CONFIGDIR").get(null);
				Object path = cls.getMethod("get").invoke(configDirConst);
				if (path instanceof Path p) {
					return p;
				}
			} catch (Throwable ignored) {
			}
		}
		return Path.of("config");
	}

	private static Path getConfigPath() {
		return resolveConfigDir().resolve("pixelscale.json");
	}

	private static Path findLegacyConfigPath() {
		Path configDir = resolveConfigDir();
		for (String legacyName : new String[] { "pixelkingdom.json", "lumiflow.json" }) {
			Path candidate = configDir.resolve(legacyName);
			if (Files.exists(candidate)) {
				return candidate;
			}
		}
		return null;
	}

	public enum UpscaleMode {
		OFF("pixelscale.upscaler.off"),
		FSR3_TEMPORAL("pixelscale.upscaler.fsr3"),
		XESS_TEMPORAL("pixelscale.upscaler.xess"),
		FSR1_SPATIAL("pixelscale.upscaler.fsr1");

		public final String translationKey;

		UpscaleMode(String translationKey) {
			this.translationKey = translationKey;
		}

		public boolean isTemporal() {
			return this == FSR3_TEMPORAL || this == XESS_TEMPORAL;
		}
	}

	public enum UpscaleQuality {
		OFF(1.00f, "pixelscale.fsr.off"),
		NATIVE_AA(1.00f, "pixelscale.fsr.native_aa"),
		ULTRA_QUALITY(0.77f, "pixelscale.fsr.ultra_quality"),
		QUALITY(0.67f, "pixelscale.fsr.quality"),
		BALANCED(0.59f, "pixelscale.fsr.balanced"),
		PERFORMANCE(0.50f, "pixelscale.fsr.performance"),
		ULTRA_PERFORMANCE(0.33f, "pixelscale.fsr.ultra_performance"),
		DYNAMIC(0.77f, "pixelscale.fsr.dynamic"),
		CUSTOM(0.85f, "pixelscale.fsr.custom"),
		SUPERSAMPLE_125(1.25f, "pixelscale.fsr.ss_125"),
		SUPERSAMPLE_150(1.50f, "pixelscale.fsr.ss_150"),
		SUPERSAMPLE_200(2.00f, "pixelscale.fsr.ss_200");

		public final float defaultScale;
		public final String translationKey;

		UpscaleQuality(float defaultScale, String translationKey) {
			this.defaultScale = defaultScale;
			this.translationKey = translationKey;
		}
	}

	public enum FrameGenMode {
		OFF("pixelscale.fg.off", 1, false),
		ON_2X("pixelscale.fg.on_2x", 2, false),
		ON_3X("pixelscale.fg.on_3x", 3, false),
		ON_4X("pixelscale.fg.on_4x", 4, false),
		ADAPTIVE_2X("pixelscale.fg.adaptive", 2, true),
		MATCH_HZ("pixelscale.fg.match_hz", 2, true);

		public final String translationKey;
		public final int baseMultiplier;
		public final boolean adaptive;

		FrameGenMode(String translationKey, int baseMultiplier, boolean adaptive) {
			this.translationKey = translationKey;
			this.baseMultiplier = baseMultiplier;
			this.adaptive = adaptive;
		}
	}

	public enum Profile {
		AUTO("pixelscale.profile.auto"),
		LOW_END("pixelscale.profile.low_end"),
		BALANCED("pixelscale.profile.balanced"),
		QUALITY("pixelscale.profile.quality"),
		BATTERY("pixelscale.profile.battery"),
		CUSTOM("pixelscale.profile.custom");

		public final String translationKey;

		Profile(String translationKey) {
			this.translationKey = translationKey;
		}
	}

	public enum Tri {
		AUTO("pixelscale.tri.auto"),
		ON("pixelscale.tri.on"),
		OFF("pixelscale.tri.off");

		public final String translationKey;

		Tri(String translationKey) {
			this.translationKey = translationKey;
		}
	}

	public int configVersion = 6;
	public Profile activeProfile = Profile.CUSTOM;
	public boolean enabled = true;
	public FrameGenMode frameGenMode = FrameGenMode.ON_2X;
	public UpscaleMode upscaleMode = UpscaleMode.OFF;
	public UpscaleQuality upscaleQuality = UpscaleQuality.OFF;
	public float customRenderScale = 0.85f;
	public float rcasSharpness = 0.28f;
	public boolean rcasAtNative = false;
	/** Per-pixel hand-protected motion blur strength (0.0 = Off, 1.0 = Full). */
	public float motionBlurStrength = 0.0f;
	public boolean useDepthReprojection = true;
	public boolean opticalFlowRefinement = true;
	public float flowConfidenceStrength = 0.75f;
	public int adaptiveMinBaseFps = 28;
	public boolean lowLatencyFg = false;
	public boolean fastOpticalFlow = false;
	/** Eco / battery-saver mode: paces display to <=120 Hz at 2x FG with quarter-res fast optical flow. */
	public boolean ecoMode = false;
	/** Real Halton(2,3) camera projection jitter for TSR (auto-disabled when Iris shaders are active). */
	public boolean subPixelJitter = true;
	public boolean negativeMipBias = true;
	public int targetDynamicFps = 90;
	public boolean showF3DebugInfo = true;
	public boolean showHudOverlay = false;
	public boolean showFrameTimeGraph = true;
	public boolean splitScreenCompare = false;
	public float splitScreenPosition = 0.50f;
	public boolean debugShowMotionVectors = false;

	// v1.4.0: Tri-state ("Auto / On / Off") layer that resolves into the existing effective booleans above
	public Tri triUseDepthReprojection = Tri.AUTO;
	public Tri triOpticalFlowRefinement = Tri.AUTO;
	public Tri triFastOpticalFlow = Tri.AUTO;
	public Tri triSubPixelJitter = Tri.AUTO;
	public Tri triNegativeMipBias = Tri.AUTO;

	// v1.4.1: Optional helper features (each independently disableable; disabled features do zero work)
	public boolean enableFirstRunWizard = true;
	public boolean autoOpenFirstRunWizard = false;
	public boolean firstRunWizardCompleted = false;
	public boolean enableRegressionGuard = true;
	public boolean enableDiagnosticTools = true;
	public boolean enableTroubleshootingScreen = true;

	// Preserves unknown JSON keys across load -> save cycles for forward/backward compatibility
	private transient JsonObject extraUnknownKeys;

	private static PixelScaleConfig instance;

	public void resetTriToAuto() {
		this.triUseDepthReprojection = Tri.AUTO;
		this.triOpticalFlowRefinement = Tri.AUTO;
		this.triFastOpticalFlow = Tri.AUTO;
		this.triSubPixelJitter = Tri.AUTO;
		this.triNegativeMipBias = Tri.AUTO;
	}

	public static PixelScaleConfig get() {
		if (instance == null) {
			instance = load();
		}
		return instance;
	}

	public float getEffectiveRenderScale() {
		if (!enabled || upscaleMode == UpscaleMode.OFF) {
			return 1.0f;
		}
		switch (upscaleQuality) {
			case OFF:
				return 1.0f;
			case DYNAMIC:
				return com.pixelscale.client.render.PixelScaleEngine.get().getDynamicRenderScale();
			case CUSTOM:
				return Math.max(0.33f, Math.min(2.00f, customRenderScale));
			default:
				return upscaleQuality.defaultScale;
		}
	}

	public void applyUpscaleModeSelection(UpscaleMode mode) {
		this.upscaleMode = (mode != null) ? mode : UpscaleMode.OFF;
		if (this.upscaleMode == UpscaleMode.OFF) {
			this.upscaleQuality = UpscaleQuality.OFF;
		} else if (this.upscaleQuality == UpscaleQuality.OFF
			|| (!this.upscaleMode.isTemporal() && this.upscaleQuality == UpscaleQuality.NATIVE_AA)) {
			this.upscaleQuality = UpscaleQuality.ULTRA_QUALITY;
		}
	}

	public void applyUpscaleQualitySelection(UpscaleQuality quality) {
		this.upscaleQuality = (quality != null) ? quality : UpscaleQuality.OFF;
		if (this.upscaleQuality == UpscaleQuality.OFF) {
			this.upscaleMode = UpscaleMode.OFF;
		} else if (this.upscaleQuality == UpscaleQuality.NATIVE_AA && !this.upscaleMode.isTemporal()) {
			this.upscaleMode = UpscaleMode.FSR3_TEMPORAL;
		} else if (this.upscaleMode == UpscaleMode.OFF) {
			this.upscaleMode = UpscaleMode.FSR3_TEMPORAL;
		}
	}

	public void applyCustomRenderScaleSelection(float scale) {
		this.customRenderScale = Math.max(0.33f, Math.min(2.00f, scale));
		this.upscaleQuality = UpscaleQuality.CUSTOM;
		if (this.upscaleMode == UpscaleMode.OFF) {
			this.upscaleMode = UpscaleMode.FSR3_TEMPORAL;
		}
	}

	/** True when internal 3D world resolution differs from native (downscaling &lt; 100% or supersampling &gt; 100%). */
	public boolean isRenderScaleModified() {
		return enabled && upscaleMode != UpscaleMode.OFF && Math.abs(getEffectiveRenderScale() - 1.0f) > 0.005f;
	}

	/** True when DLAA-style 100% Native Temporal Anti-Aliasing is active. */
	public boolean isNativeAaActive() {
		return enabled
			&& upscaleMode.isTemporal()
			&& upscaleQuality != UpscaleQuality.OFF
			&& Math.abs(getEffectiveRenderScale() - 1.0f) <= 0.005f;
	}

	public boolean isMotionBlurActive() {
		return enabled && motionBlurStrength > 0.005f;
	}

	public boolean isUpscalingActive() {
		return isRenderScaleModified() || isNativeAaActive();
	}

	public boolean isFrameGenActive() {
		return enabled && frameGenMode != FrameGenMode.OFF;
	}

	/**
	 * Toggles Live Split-Screen Comparison (auto-enabling PixelScale when turning split-screen ON).
	 */
	public boolean toggleSplitScreenCompare() {
		this.splitScreenCompare = !this.splitScreenCompare;
		if (this.splitScreenCompare && !this.enabled) {
			this.enabled = true;
		}
		save();
		com.pixelscale.client.render.PixelScaleEngine.get().invalidateHistory();
		return this.splitScreenCompare;
	}

	private static final UpscaleQuality[] PRESET_QUALITY_ORDER = {
		UpscaleQuality.OFF,
		UpscaleQuality.ULTRA_QUALITY,
		UpscaleQuality.QUALITY,
		UpscaleQuality.BALANCED,
		UpscaleQuality.PERFORMANCE,
		UpscaleQuality.ULTRA_PERFORMANCE
	};

	/**
	 * One-click recommended settings based on GPU tier, native resolution and Iris shader state.
	 * Enables PixelScale and returns a short human-readable summary of the applied preset.
	 */
	public String applyRecommendedPreset(
		com.pixelscale.client.render.PixelScaleMath.HardwareTier tier,
		int nativeW,
		int nativeH,
		boolean shaderActive
	) {
		if (tier == null) {
			tier = com.pixelscale.client.render.PixelScaleMath.HardwareTier.MAINSTREAM;
		}
		int res = com.pixelscale.client.render.PixelScaleMath.classifyResolution(nativeW, nativeH);
		// Quality-preserving preset table: never auto-selects ULTRA_PERFORMANCE (33%) to avoid temporal blur.
		// Indices into PRESET_QUALITY_ORDER: 0=OFF(100%), 1=ULTRA_QUALITY(77%), 2=QUALITY(67%), 3=BALANCED(59%), 4=PERFORMANCE(50%).
		int[][] table = {
			{ 2, 3, 4 }, // INTEGRATED
			{ 1, 2, 3 }, // ENTRY
			{ 0, 1, 2 }, // MAINSTREAM
			{ 0, 0, 1 }  // HIGH_END
		};
		int idx = table[tier.ordinal()][res];
		if (shaderActive && !(tier == com.pixelscale.client.render.PixelScaleMath.HardwareTier.HIGH_END && res == 0)) {
			idx = Math.min(4, idx + 1);
		}
		UpscaleQuality quality = PRESET_QUALITY_ORDER[idx];

		this.enabled = true;
		applyUpscaleQualitySelection(quality);
		if (quality != UpscaleQuality.OFF) {
			this.upscaleMode = UpscaleMode.FSR3_TEMPORAL;
		}
		boolean weak = tier == com.pixelscale.client.render.PixelScaleMath.HardwareTier.INTEGRATED
			|| tier == com.pixelscale.client.render.PixelScaleMath.HardwareTier.ENTRY;
		this.frameGenMode = weak ? FrameGenMode.ADAPTIVE_2X : FrameGenMode.ON_2X;
		this.adaptiveMinBaseFps = 28;
		this.fastOpticalFlow = tier == com.pixelscale.client.render.PixelScaleMath.HardwareTier.INTEGRATED;
		this.useDepthReprojection = true;
		this.opticalFlowRefinement = true;
		this.lowLatencyFg = false;
		this.ecoMode = false;
		this.subPixelJitter = true;
		this.negativeMipBias = true;
		this.rcasAtNative = true;
		this.rcasSharpness = (quality == UpscaleQuality.OFF) ? 0.20f : 0.35f;
		this.motionBlurStrength = 0.0f;
		this.splitScreenCompare = false;
		this.flowConfidenceStrength = 0.75f;
		this.activeProfile = Profile.AUTO;
		resetTriToAuto();
		PixelScaleAutoResolver.rememberHardwareTier(tier);
		PixelScaleAutoResolver.resolve(
			this,
			new PixelScaleAutoResolver.RuntimeContext(
				PixelScaleAutoResolver.isRuntimeVulkanBackend(),
				shaderActive,
				tier,
				nativeW,
				nativeH
			)
		);
		clampValues();

		String resLabel = res == 0 ? "1080p" : (res == 1 ? "1440p" : "4K");
		String scaleLabel;
		if (quality == UpscaleQuality.OFF) {
			scaleLabel = "Native 100% + RCAS";
		} else {
			int[] scaledDims = com.pixelscale.client.render.PixelScaleMath.computeSafeScaledDimensions(
				nativeW > 0 ? nativeW : 1920,
				nativeH > 0 ? nativeH : 1080,
				quality.defaultScale,
				4096
			);
			scaleLabel = "TSR " + Math.round(quality.defaultScale * 100f) + "% (" + scaledDims[0] + "x" + scaledDims[1] + ")";
		}
		String fgLabel = (frameGenMode == FrameGenMode.ADAPTIVE_2X) ? "FG Adaptive" : "FG 2x";
		return tier.name() + " | " + resLabel + (shaderActive ? " + Shaders" : "") + " -> " + scaleLabel + " + " + fgLabel;
	}

	public static PixelScaleConfig load() {
		Path configPath = getConfigPath();
		boolean migratedFromLegacy = false;
		Path sourcePath = configPath;
		if (!Files.exists(configPath)) {
			Path legacyPath = findLegacyConfigPath();
			if (legacyPath != null) {
				sourcePath = legacyPath;
				migratedFromLegacy = true;
			}
		}

		if (Files.exists(sourcePath)) {
			try {
				String json = Files.readString(sourcePath);
				JsonElement parsed = JsonParser.parseString(json);
				if (parsed != null && parsed.isJsonObject()) {
					JsonObject rootObj = parsed.getAsJsonObject();
					PixelScaleConfig loaded = GSON.fromJson(rootObj, PixelScaleConfig.class);
					if (loaded != null) {
						JsonObject extras = new JsonObject();
						for (Map.Entry<String, JsonElement> entry : rootObj.entrySet()) {
							if (!KNOWN_FIELD_NAMES.contains(entry.getKey())) {
								extras.add(entry.getKey(), entry.getValue().deepCopy());
							}
						}
						loaded.extraUnknownKeys = extras.size() > 0 ? extras : null;

						boolean saveNeeded = migratedFromLegacy;
						if (loaded.configVersion < 4) {
							if (loaded.configVersion < 3) {
								loaded.showF3DebugInfo = true;
								loaded.showHudOverlay = false;
							}
							loaded.enabled = false;
							loaded.configVersion = 4;
							saveNeeded = true;
						}
						if (loaded.configVersion < 5) {
							loaded.subPixelJitter = true;
							loaded.showFrameTimeGraph = true;
							loaded.splitScreenCompare = false;
							loaded.splitScreenPosition = 0.50f;
							loaded.configVersion = 5;
							saveNeeded = true;
						}
						if (loaded.configVersion < 6) {
							// Preserve exact 1.3.x behavior: existing booleans migrate to ON / OFF, never AUTO
							loaded.triUseDepthReprojection = loaded.useDepthReprojection ? Tri.ON : Tri.OFF;
							loaded.triOpticalFlowRefinement = loaded.opticalFlowRefinement ? Tri.ON : Tri.OFF;
							loaded.triFastOpticalFlow = loaded.fastOpticalFlow ? Tri.ON : Tri.OFF;
							loaded.triSubPixelJitter = loaded.subPixelJitter ? Tri.ON : Tri.OFF;
							loaded.triNegativeMipBias = loaded.negativeMipBias ? Tri.ON : Tri.OFF;
							loaded.activeProfile = Profile.CUSTOM;
							loaded.configVersion = 6;
							saveNeeded = true;
						}
						// Always start with Eco / Battery Saver OFF on mod startup so FPS pacing never stays silently capped
						if (loaded.ecoMode || loaded.activeProfile == Profile.BATTERY) {
							loaded.ecoMode = false;
							if (loaded.activeProfile == Profile.BATTERY) {
								loaded.activeProfile = Profile.CUSTOM;
							}
							saveNeeded = true;
						}
						loaded.clampValues();
						PixelScaleAutoResolver.resolve(loaded, PixelScaleAutoResolver.detectContext());
						if (saveNeeded) {
							loaded.save();
						}
						return loaded;
					}
				}
			} catch (Exception e) {
				PixelScaleLog.LOGGER.warn("Failed to read PixelScale config, using defaults.", e);
			}
		}

		PixelScaleConfig fresh = new PixelScaleConfig();
		PixelScaleAutoResolver.resolve(fresh, PixelScaleAutoResolver.detectContext());
		fresh.save();
		return fresh;
	}

	public void clampValues() {
		if (activeProfile == null) activeProfile = Profile.CUSTOM;
		if (triUseDepthReprojection == null) triUseDepthReprojection = Tri.AUTO;
		if (triOpticalFlowRefinement == null) triOpticalFlowRefinement = Tri.AUTO;
		if (triFastOpticalFlow == null) triFastOpticalFlow = Tri.AUTO;
		if (triSubPixelJitter == null) triSubPixelJitter = Tri.AUTO;
		if (triNegativeMipBias == null) triNegativeMipBias = Tri.AUTO;
		if (upscaleQuality == null) upscaleQuality = UpscaleQuality.OFF;
		if (upscaleMode == null || upscaleQuality == UpscaleQuality.OFF) {
			upscaleMode = UpscaleMode.OFF;
		} else if (upscaleMode == UpscaleMode.OFF
			|| (upscaleQuality == UpscaleQuality.NATIVE_AA && !upscaleMode.isTemporal())) {
			upscaleMode = UpscaleMode.FSR3_TEMPORAL;
		}
		if (frameGenMode == null) frameGenMode = FrameGenMode.ON_2X;
		customRenderScale = Math.max(0.33f, Math.min(2.00f, customRenderScale));
		rcasSharpness = Math.max(0.00f, Math.min(1.00f, rcasSharpness));
		motionBlurStrength = Math.max(0.00f, Math.min(1.00f, motionBlurStrength));
		flowConfidenceStrength = Math.max(0.00f, Math.min(1.00f, flowConfidenceStrength));
		adaptiveMinBaseFps = Math.max(15, Math.min(90, adaptiveMinBaseFps));
		targetDynamicFps = Math.max(30, Math.min(240, targetDynamicFps));
		splitScreenPosition = Math.max(0.10f, Math.min(0.90f, splitScreenPosition));
	}

	public void save() {
		clampValues();
		Path configPath = getConfigPath();
		try {
			Files.createDirectories(configPath.getParent());
			JsonObject out = GSON.toJsonTree(this).getAsJsonObject();
			if (extraUnknownKeys != null) {
				for (Map.Entry<String, JsonElement> entry : extraUnknownKeys.entrySet()) {
					if (!out.has(entry.getKey())) {
						out.add(entry.getKey(), entry.getValue().deepCopy());
					}
				}
			}
			Files.writeString(configPath, GSON.toJson(out));
		} catch (IOException e) {
			PixelScaleLog.LOGGER.error("Failed to save PixelScale config.", e);
		}
	}
}
