package com.pixelscale.client.diagnostics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pixelscale.client.PixelScaleLog;
import com.pixelscale.client.config.PixelScaleMetadata;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * Data-driven loader for {@code /assets/pixelscale/known_issues.json}.
 * Starts empty by design; entries are only matched when a listed mod ID is actually loaded.
 */
public final class PixelScaleKnownIssues {
	public record ModWarning(String modId, String title, String summary, String workaround) {
	}

	private static final String RESOURCE_PATH = "/assets/pixelscale/known_issues.json";

	private PixelScaleKnownIssues() {
	}

	public static List<ModWarning> loadDefault() {
		try (InputStream is = PixelScaleKnownIssues.class.getResourceAsStream(RESOURCE_PATH)) {
			if (is == null) {
				return Collections.emptyList();
			}
			return parse(new String(is.readAllBytes(), StandardCharsets.UTF_8));
		} catch (Throwable t) {
			PixelScaleLog.LOGGER.warn("Failed to read PixelScale known_issues.json.", t);
			return Collections.emptyList();
		}
	}

	public static List<ModWarning> parse(String json) {
		if (json == null || json.isBlank()) {
			return Collections.emptyList();
		}
		try {
			JsonElement root = JsonParser.parseString(json);
			if (root == null || !root.isJsonObject()) {
				return Collections.emptyList();
			}
			JsonObject obj = root.getAsJsonObject();
			if (!obj.has("modWarnings") || !obj.get("modWarnings").isJsonArray()) {
				return Collections.emptyList();
			}
			JsonArray arr = obj.getAsJsonArray("modWarnings");
			List<ModWarning> out = new ArrayList<>();
			for (JsonElement elem : arr) {
				if (!elem.isJsonObject()) {
					continue;
				}
				JsonObject item = elem.getAsJsonObject();
				String modId = getStr(item, "modId");
				String title = getStr(item, "title");
				String summary = getStr(item, "summary");
				String workaround = getStr(item, "workaround");
				if (!modId.isEmpty() && !title.isEmpty()) {
					out.add(new ModWarning(modId, title, summary, workaround));
				}
			}
			return Collections.unmodifiableList(out);
		} catch (Throwable t) {
			return Collections.emptyList();
		}
	}

	public static List<ModWarning> matchInstalledMods(List<ModWarning> warnings, Predicate<String> isModLoaded) {
		if (warnings == null || warnings.isEmpty() || isModLoaded == null) {
			return Collections.emptyList();
		}
		List<ModWarning> matched = new ArrayList<>();
		for (ModWarning w : warnings) {
			if (w != null && w.modId() != null && !w.modId().isBlank() && isModLoaded.test(w.modId())) {
				matched.add(w);
			}
		}
		return Collections.unmodifiableList(matched);
	}

	public static List<ModWarning> findActiveModWarnings() {
		return matchInstalledMods(loadDefault(), PixelScaleMetadata::isModLoaded);
	}

	private static String getStr(JsonObject obj, String key) {
		if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
			return obj.get(key).getAsString().trim();
		}
		return "";
	}
}
