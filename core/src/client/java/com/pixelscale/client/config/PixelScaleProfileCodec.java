package com.pixelscale.client.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Schema-versioned, allowlist-validated JSON Profile Import / Export codec for clipboard sharing.
 * Validates schema version and value ranges, ignores unknown keys safely, and produces a
 * non-destructive diff preview before applying any changes to {@link PixelScaleConfig}.
 */
public final class PixelScaleProfileCodec {
	public static final int SUPPORTED_SCHEMA_VERSION = 1;
	private static final String PROFILE_TYPE = "pixelscale_profile";
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public static final Set<String> ALLOWED_KEYS = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
		"activeProfile",
		"enabled",
		"frameGenMode",
		"adaptiveMinBaseFps",
		"lowLatencyFg",
		"ecoMode",
		"flowConfidenceStrength",
		"upscaleMode",
		"upscaleQuality",
		"customRenderScale",
		"rcasSharpness",
		"rcasAtNative",
		"targetDynamicFps",
		"motionBlurStrength",
		"splitScreenCompare",
		"splitScreenPosition",
		"showF3DebugInfo",
		"showHudOverlay",
		"showFrameTimeGraph",
		"debugShowMotionVectors",
		"triUseDepthReprojection",
		"triOpticalFlowRefinement",
		"triFastOpticalFlow",
		"triSubPixelJitter",
		"triNegativeMipBias"
	)));

	public record DiffEntry(String key, String currentValue, String incomingValue) {
	}

	public record ParseResult(
		boolean valid,
		String errorKey,
		int schemaVersion,
		Map<String, Object> validatedValues,
		List<DiffEntry> diffs,
		List<String> ignoredKeys,
		List<String> rejectedEntries
	) {
	}

	private PixelScaleProfileCodec() {
	}

	public static String exportJson(PixelScaleConfig cfg) {
		PixelScaleConfig c = (cfg != null) ? cfg : new PixelScaleConfig();
		JsonObject root = new JsonObject();
		root.addProperty("schemaVersion", SUPPORTED_SCHEMA_VERSION);
		root.addProperty("type", PROFILE_TYPE);

		JsonObject settings = new JsonObject();
		settings.addProperty("activeProfile", c.activeProfile.name());
		settings.addProperty("enabled", c.enabled);
		settings.addProperty("frameGenMode", c.frameGenMode.name());
		settings.addProperty("adaptiveMinBaseFps", c.adaptiveMinBaseFps);
		settings.addProperty("lowLatencyFg", c.lowLatencyFg);
		settings.addProperty("ecoMode", c.ecoMode);
		settings.addProperty("flowConfidenceStrength", round2(c.flowConfidenceStrength));
		settings.addProperty("upscaleMode", c.upscaleMode.name());
		settings.addProperty("upscaleQuality", c.upscaleQuality.name());
		settings.addProperty("customRenderScale", round2(c.customRenderScale));
		settings.addProperty("rcasSharpness", round2(c.rcasSharpness));
		settings.addProperty("rcasAtNative", c.rcasAtNative);
		settings.addProperty("targetDynamicFps", c.targetDynamicFps);
		settings.addProperty("motionBlurStrength", round2(c.motionBlurStrength));
		settings.addProperty("splitScreenCompare", c.splitScreenCompare);
		settings.addProperty("splitScreenPosition", round2(c.splitScreenPosition));
		settings.addProperty("showF3DebugInfo", c.showF3DebugInfo);
		settings.addProperty("showHudOverlay", c.showHudOverlay);
		settings.addProperty("showFrameTimeGraph", c.showFrameTimeGraph);
		settings.addProperty("debugShowMotionVectors", c.debugShowMotionVectors);
		settings.addProperty("triUseDepthReprojection", c.triUseDepthReprojection.name());
		settings.addProperty("triOpticalFlowRefinement", c.triOpticalFlowRefinement.name());
		settings.addProperty("triFastOpticalFlow", c.triFastOpticalFlow.name());
		settings.addProperty("triSubPixelJitter", c.triSubPixelJitter.name());
		settings.addProperty("triNegativeMipBias", c.triNegativeMipBias.name());

		root.add("settings", settings);
		return GSON.toJson(root);
	}

	/**
	 * Parses, validates, and computes a diff preview against {@code current} WITHOUT modifying {@code current}.
	 */
	public static ParseResult previewImport(String json, PixelScaleConfig current) {
		if (json == null || json.isBlank()) {
			return invalid("pixelscale.profile_io.error.empty", 0);
		}
		JsonObject root;
		try {
			JsonElement parsed = JsonParser.parseString(json);
			if (parsed == null || !parsed.isJsonObject()) {
				return invalid("pixelscale.profile_io.error.invalid_json", 0);
			}
			root = parsed.getAsJsonObject();
		} catch (Throwable t) {
			return invalid("pixelscale.profile_io.error.invalid_json", 0);
		}

		if (!root.has("schemaVersion") || !root.get("schemaVersion").isJsonPrimitive()
			|| !root.get("schemaVersion").getAsJsonPrimitive().isNumber()) {
			return invalid("pixelscale.profile_io.error.missing_schema", 0);
		}
		int schemaVersion;
		try {
			schemaVersion = root.get("schemaVersion").getAsInt();
		} catch (Throwable t) {
			return invalid("pixelscale.profile_io.error.missing_schema", 0);
		}
		if (schemaVersion != SUPPORTED_SCHEMA_VERSION) {
			return invalid("pixelscale.profile_io.error.unsupported_schema", schemaVersion);
		}

		if (!root.has("settings") || !root.get("settings").isJsonObject()) {
			return invalid("pixelscale.profile_io.error.missing_settings", schemaVersion);
		}

		PixelScaleConfig cur = (current != null) ? current : new PixelScaleConfig();
		JsonObject settingsObj = root.getAsJsonObject("settings");
		Map<String, Object> validated = new LinkedHashMap<>();
		List<DiffEntry> diffs = new ArrayList<>();
		List<String> ignored = new ArrayList<>();
		List<String> rejected = new ArrayList<>();

		for (Map.Entry<String, JsonElement> entry : settingsObj.entrySet()) {
			String key = entry.getKey();
			JsonElement rawVal = entry.getValue();
			if (!ALLOWED_KEYS.contains(key)) {
				ignored.add(key);
				continue;
			}
			Object parsedVal = parseAndValidateValue(key, rawVal);
			if (parsedVal == null) {
				rejected.add(key);
				continue;
			}
			validated.put(key, parsedVal);
			Object existingVal = readCurrentValue(cur, key);
			if (!valuesEqual(existingVal, parsedVal)) {
				diffs.add(new DiffEntry(key, formatValue(existingVal), formatValue(parsedVal)));
			}
		}

		return new ParseResult(
			true,
			null,
			schemaVersion,
			Collections.unmodifiableMap(validated),
			Collections.unmodifiableList(diffs),
			Collections.unmodifiableList(ignored),
			Collections.unmodifiableList(rejected)
		);
	}

	/** Applies a previously previewed valid {@link ParseResult} to {@code target}. */
	public static int applyImport(ParseResult parsed, PixelScaleConfig target, PixelScaleAutoResolver.RuntimeContext ctx) {
		if (parsed == null || !parsed.valid() || target == null || parsed.validatedValues().isEmpty()) {
			return 0;
		}
		int applied = 0;
		for (Map.Entry<String, Object> entry : parsed.validatedValues().entrySet()) {
			if (writeValue(target, entry.getKey(), entry.getValue())) {
				applied++;
			}
		}
		target.clampValues();
		PixelScaleAutoResolver.resolve(target, ctx != null ? ctx : PixelScaleAutoResolver.detectContext());
		return applied;
	}

	private static ParseResult invalid(String errorKey, int schemaVersion) {
		return new ParseResult(false, errorKey, schemaVersion, Collections.emptyMap(),
			Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
	}

	private static Object parseAndValidateValue(String key, JsonElement elem) {
		if (elem == null || !elem.isJsonPrimitive()) {
			return null;
		}
		JsonPrimitive p = elem.getAsJsonPrimitive();
		return switch (key) {
			case "activeProfile" -> parseEnum(p, PixelScaleConfig.Profile.class);
			case "frameGenMode" -> parseEnum(p, PixelScaleConfig.FrameGenMode.class);
			case "upscaleMode" -> parseEnum(p, PixelScaleConfig.UpscaleMode.class);
			case "upscaleQuality" -> parseEnum(p, PixelScaleConfig.UpscaleQuality.class);
			case "triUseDepthReprojection", "triOpticalFlowRefinement", "triFastOpticalFlow",
				"triSubPixelJitter", "triNegativeMipBias" -> parseEnum(p, PixelScaleConfig.Tri.class);
			case "enabled", "lowLatencyFg", "ecoMode", "rcasAtNative", "splitScreenCompare",
				"showF3DebugInfo", "showHudOverlay", "showFrameTimeGraph", "debugShowMotionVectors" ->
				p.isBoolean() ? p.getAsBoolean() : null;
			case "adaptiveMinBaseFps" -> parseIntInRange(p, 15, 90);
			case "targetDynamicFps" -> parseIntInRange(p, 30, 240);
			case "customRenderScale" -> parseFloatInRange(p, 0.33f, 2.00f);
			case "rcasSharpness", "motionBlurStrength", "flowConfidenceStrength" -> parseFloatInRange(p, 0.00f, 1.00f);
			case "splitScreenPosition" -> parseFloatInRange(p, 0.10f, 0.90f);
			default -> null;
		};
	}

	private static <E extends Enum<E>> E parseEnum(JsonPrimitive p, Class<E> enumType) {
		if (!p.isString()) {
			return null;
		}
		String name = p.getAsString().trim().toUpperCase(Locale.ROOT);
		for (E constant : enumType.getEnumConstants()) {
			if (constant.name().equals(name)) {
				return constant;
			}
		}
		return null;
	}

	private static Integer parseIntInRange(JsonPrimitive p, int min, int max) {
		if (!p.isNumber()) {
			return null;
		}
		double d = p.getAsDouble();
		if (!Double.isFinite(d) || Math.floor(d) != d) {
			return null;
		}
		int v = (int) d;
		return (v >= min && v <= max) ? v : null;
	}

	private static Float parseFloatInRange(JsonPrimitive p, float min, float max) {
		if (!p.isNumber()) {
			return null;
		}
		float f = p.getAsFloat();
		if (!Float.isFinite(f)) {
			return null;
		}
		return (f >= min - 1e-4f && f <= max + 1e-4f) ? Math.max(min, Math.min(max, f)) : null;
	}

	private static Object readCurrentValue(PixelScaleConfig c, String key) {
		return switch (key) {
			case "activeProfile" -> c.activeProfile;
			case "enabled" -> c.enabled;
			case "frameGenMode" -> c.frameGenMode;
			case "adaptiveMinBaseFps" -> c.adaptiveMinBaseFps;
			case "lowLatencyFg" -> c.lowLatencyFg;
			case "ecoMode" -> c.ecoMode;
			case "flowConfidenceStrength" -> c.flowConfidenceStrength;
			case "upscaleMode" -> c.upscaleMode;
			case "upscaleQuality" -> c.upscaleQuality;
			case "customRenderScale" -> c.customRenderScale;
			case "rcasSharpness" -> c.rcasSharpness;
			case "rcasAtNative" -> c.rcasAtNative;
			case "targetDynamicFps" -> c.targetDynamicFps;
			case "motionBlurStrength" -> c.motionBlurStrength;
			case "splitScreenCompare" -> c.splitScreenCompare;
			case "splitScreenPosition" -> c.splitScreenPosition;
			case "showF3DebugInfo" -> c.showF3DebugInfo;
			case "showHudOverlay" -> c.showHudOverlay;
			case "showFrameTimeGraph" -> c.showFrameTimeGraph;
			case "debugShowMotionVectors" -> c.debugShowMotionVectors;
			case "triUseDepthReprojection" -> c.triUseDepthReprojection;
			case "triOpticalFlowRefinement" -> c.triOpticalFlowRefinement;
			case "triFastOpticalFlow" -> c.triFastOpticalFlow;
			case "triSubPixelJitter" -> c.triSubPixelJitter;
			case "triNegativeMipBias" -> c.triNegativeMipBias;
			default -> null;
		};
	}

	private static boolean writeValue(PixelScaleConfig c, String key, Object val) {
		switch (key) {
			case "activeProfile" -> c.activeProfile = (PixelScaleConfig.Profile) val;
			case "enabled" -> c.enabled = (Boolean) val;
			case "frameGenMode" -> c.frameGenMode = (PixelScaleConfig.FrameGenMode) val;
			case "adaptiveMinBaseFps" -> c.adaptiveMinBaseFps = (Integer) val;
			case "lowLatencyFg" -> c.lowLatencyFg = (Boolean) val;
			case "ecoMode" -> c.ecoMode = (Boolean) val;
			case "flowConfidenceStrength" -> c.flowConfidenceStrength = (Float) val;
			case "upscaleMode" -> c.upscaleMode = (PixelScaleConfig.UpscaleMode) val;
			case "upscaleQuality" -> c.upscaleQuality = (PixelScaleConfig.UpscaleQuality) val;
			case "customRenderScale" -> c.customRenderScale = (Float) val;
			case "rcasSharpness" -> c.rcasSharpness = (Float) val;
			case "rcasAtNative" -> c.rcasAtNative = (Boolean) val;
			case "targetDynamicFps" -> c.targetDynamicFps = (Integer) val;
			case "motionBlurStrength" -> c.motionBlurStrength = (Float) val;
			case "splitScreenCompare" -> c.splitScreenCompare = (Boolean) val;
			case "splitScreenPosition" -> c.splitScreenPosition = (Float) val;
			case "showF3DebugInfo" -> c.showF3DebugInfo = (Boolean) val;
			case "showHudOverlay" -> c.showHudOverlay = (Boolean) val;
			case "showFrameTimeGraph" -> c.showFrameTimeGraph = (Boolean) val;
			case "debugShowMotionVectors" -> c.debugShowMotionVectors = (Boolean) val;
			case "triUseDepthReprojection" -> c.triUseDepthReprojection = (PixelScaleConfig.Tri) val;
			case "triOpticalFlowRefinement" -> c.triOpticalFlowRefinement = (PixelScaleConfig.Tri) val;
			case "triFastOpticalFlow" -> c.triFastOpticalFlow = (PixelScaleConfig.Tri) val;
			case "triSubPixelJitter" -> c.triSubPixelJitter = (PixelScaleConfig.Tri) val;
			case "triNegativeMipBias" -> c.triNegativeMipBias = (PixelScaleConfig.Tri) val;
			default -> {
				return false;
			}
		}
		return true;
	}

	private static boolean valuesEqual(Object a, Object b) {
		if (a == b) {
			return true;
		}
		if (a instanceof Float fa && b instanceof Float fb) {
			return Math.abs(fa - fb) < 0.005f;
		}
		return a != null && a.equals(b);
	}

	private static String formatValue(Object val) {
		if (val == null) {
			return "null";
		}
		if (val instanceof Float f) {
			return String.format(Locale.ROOT, "%.2f", f);
		}
		return val.toString();
	}

	private static float round2(float v) {
		return Math.round(v * 100.0f) / 100.0f;
	}
}
