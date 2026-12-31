package com.pixelscale.test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.config.PixelScaleSettingRegistry;
import com.pixelscale.client.config.SettingDef;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LocalizationParityTest {

	private static JsonObject loadLang(String resourcePath) throws Exception {
		try (InputStream is = LocalizationParityTest.class.getResourceAsStream(resourcePath)) {
			assertNotNull(is, "Missing lang file: " + resourcePath);
			String json = new String(is.readAllBytes(), StandardCharsets.UTF_8);
			return JsonParser.parseString(json).getAsJsonObject();
		}
	}

	@Test
	void englishAndTurkishLangFilesHaveExactKeyParityAndNonEmptyValues() throws Exception {
		JsonObject en = loadLang("/assets/pixelscale/lang/en_us.json");
		JsonObject tr = loadLang("/assets/pixelscale/lang/tr_tr.json");

		Set<String> enKeys = en.keySet();
		Set<String> trKeys = tr.keySet();
		assertTrue(enKeys.size() >= 200, "Expected full translation set, found " + enKeys.size());
		assertEquals(enKeys, trKeys, "en_us.json and tr_tr.json must have identical key sets");

		for (Map.Entry<String, JsonElement> e : en.entrySet()) {
			assertTrue(e.getValue().isJsonPrimitive() && !e.getValue().getAsString().isBlank(),
				"Blank en_us value for key: " + e.getKey());
		}
		for (Map.Entry<String, JsonElement> e : tr.entrySet()) {
			assertTrue(e.getValue().isJsonPrimitive() && !e.getValue().getAsString().isBlank(),
				"Blank tr_tr value for key: " + e.getKey());
		}
	}

	@Test
	void everyRegistryAndEnumTranslationKeyExistsInBothLocales() throws Exception {
		JsonObject en = loadLang("/assets/pixelscale/lang/en_us.json");
		JsonObject tr = loadLang("/assets/pixelscale/lang/tr_tr.json");

		List<SettingDef<?>> defs = PixelScaleSettingRegistry.create(new PixelScaleConfig());
		for (SettingDef<?> def : defs) {
			assertTrue(en.has(def.labelKey()), "en_us missing labelKey: " + def.labelKey());
			assertTrue(tr.has(def.labelKey()), "tr_tr missing labelKey: " + def.labelKey());
			assertTrue(en.has(def.tooltipKey()), "en_us missing tooltipKey: " + def.tooltipKey());
			assertTrue(tr.has(def.tooltipKey()), "tr_tr missing tooltipKey: " + def.tooltipKey());
		}
		for (SettingDef.Tab tab : SettingDef.Tab.values()) {
			assertTrue(en.has(tab.translationKey) && tr.has(tab.translationKey));
		}
		for (SettingDef.Impact imp : SettingDef.Impact.values()) {
			assertTrue(en.has(imp.translationKey) && tr.has(imp.translationKey));
		}
		for (PixelScaleConfig.Profile p : PixelScaleConfig.Profile.values()) {
			assertTrue(en.has(p.translationKey) && tr.has(p.translationKey));
		}
		for (PixelScaleConfig.Tri t : PixelScaleConfig.Tri.values()) {
			assertTrue(en.has(t.translationKey) && tr.has(t.translationKey));
		}
		for (PixelScaleConfig.FrameGenMode m : PixelScaleConfig.FrameGenMode.values()) {
			assertTrue(en.has(m.translationKey) && tr.has(m.translationKey));
		}
		for (PixelScaleConfig.UpscaleMode m : PixelScaleConfig.UpscaleMode.values()) {
			assertTrue(en.has(m.translationKey) && tr.has(m.translationKey));
		}
		for (PixelScaleConfig.UpscaleQuality q : PixelScaleConfig.UpscaleQuality.values()) {
			assertTrue(en.has(q.translationKey) && tr.has(q.translationKey));
		}
	}
}
