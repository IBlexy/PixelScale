package com.pixelscale.test;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.config.PixelScalePendingRevert;
import com.pixelscale.client.config.PixelScaleSettingRegistry;
import com.pixelscale.client.config.SettingDef;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SettingRegistryCoverageTest {
	/**
	 * Hardcoded contract of all 24 existing PixelScaleConfig settings + 1 Recommended Profile action (25 controls).
	 * Removing or renaming any setting fails this test immediately.
	 */
	private static final Set<String> EXPECTED_CONTROL_IDS = Set.of(
		// BASIC (6)
		"recommended_preset",
		"enabled",
		"frame_gen",
		"upscale_quality",
		"sharpness",
		"motion_blur",
		// ADVANCED (9)
		"upscale_mode",
		"custom_scale",
		"target_fps",
		"min_base_fps",
		"low_latency",
		"eco_mode",
		"rcas_native",
		"subpixel_jitter",
		"negative_mip_bias",
		// EXPERT (4)
		"depth_reproj",
		"optical_flow",
		"fast_flow",
		"confidence",
		// TOOLS (6)
		"split_compare",
		"split_pos",
		"f3_info",
		"overlay",
		"frame_graph",
		"debug_flow"
	);

	private static final Set<String> EXPECTED_RISKY_IDS = Set.of(
		"frame_gen",
		"upscale_mode",
		"upscale_quality",
		"custom_scale"
	);

	@Test
	void registryContainsAll25ControlsExactlyOnceWithValidTranslations() throws Exception {
		PixelScaleConfig cfg = new PixelScaleConfig();
		List<SettingDef<?>> defs = PixelScaleSettingRegistry.create(cfg);

		assertEquals(25, defs.size(), "Registry must contain all 24 settings + 1 preset action");

		Map<String, Integer> counts = new HashMap<>();
		for (SettingDef<?> def : defs) {
			counts.merge(def.id(), 1, Integer::sum);
		}
		assertEquals(EXPECTED_CONTROL_IDS, counts.keySet(), "Registry IDs must match expected 25 controls exactly");
		for (String id : EXPECTED_CONTROL_IDS) {
			assertEquals(1, counts.get(id), "Control must appear exactly once: " + id);
		}

		assertEquals(6, PixelScaleSettingRegistry.entriesForTab(defs, SettingDef.Tab.BASIC).size());
		assertEquals(9, PixelScaleSettingRegistry.entriesForTab(defs, SettingDef.Tab.ADVANCED).size());
		assertEquals(4, PixelScaleSettingRegistry.entriesForTab(defs, SettingDef.Tab.EXPERT).size());
		assertEquals(6, PixelScaleSettingRegistry.entriesForTab(defs, SettingDef.Tab.TOOLS).size());

		// Verify riskyChange markers match exact set
		for (SettingDef<?> def : defs) {
			assertEquals(
				EXPECTED_RISKY_IDS.contains(def.id()),
				def.riskyChange(),
				"Unexpected riskyChange flag on " + def.id()
			);
		}

		// Verify every labelKey and tooltipKey exists in both en_us.json and tr_tr.json
		Map<String, String> en = loadLang("/assets/pixelscale/lang/en_us.json");
		Map<String, String> tr = loadLang("/assets/pixelscale/lang/tr_tr.json");
		for (SettingDef<?> def : defs) {
			assertTrue(en.containsKey(def.labelKey()), "Missing en_us labelKey: " + def.labelKey());
			assertTrue(tr.containsKey(def.labelKey()), "Missing tr_tr labelKey: " + def.labelKey());
			assertTrue(en.containsKey(def.tooltipKey()), "Missing en_us tooltipKey: " + def.tooltipKey());
			assertTrue(tr.containsKey(def.tooltipKey()), "Missing tr_tr tooltipKey: " + def.tooltipKey());
		}
	}

	@Test
	void pendingRevertHandlesTimeoutRevertAndKeepCleanly() {
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.enabled = true;
		cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_2X;
		cfg.upscaleMode = PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL;
		cfg.upscaleQuality = PixelScaleConfig.UpscaleQuality.QUALITY;
		cfg.customRenderScale = 0.77f;
		cfg.activeProfile = PixelScaleConfig.Profile.BALANCED;

		PixelScalePendingRevert revert = new PixelScalePendingRevert();
		assertFalse(revert.isPending());

		// First risky edit starts 10s countdown and snapshots original state
		revert.captureBeforeRiskyChange(cfg, 1000L);
		cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_4X;
		cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.SUPERSAMPLE_200);
		cfg.activeProfile = PixelScaleConfig.Profile.CUSTOM;
		assertTrue(revert.isPending());
		assertEquals(10, revert.remainingSeconds(1000L));
		assertEquals(5, revert.remainingSeconds(6000L));
		assertFalse(revert.isExpired(10999L));
		assertTrue(revert.isExpired(11000L));

		// Reverting restores original pre-edit snapshot
		assertTrue(revert.revert(cfg));
		assertFalse(revert.isPending());
		assertEquals(PixelScaleConfig.FrameGenMode.ON_2X, cfg.frameGenMode);
		assertEquals(PixelScaleConfig.UpscaleQuality.QUALITY, cfg.upscaleQuality);
		assertEquals(PixelScaleConfig.Profile.BALANCED, cfg.activeProfile);

		// Keeping clears pending without reverting
		revert.captureBeforeRiskyChange(cfg, 2000L);
		cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_3X;
		revert.keep();
		assertFalse(revert.isPending());
		assertFalse(revert.revert(cfg));
		assertEquals(PixelScaleConfig.FrameGenMode.ON_3X, cfg.frameGenMode);
	}

	private static Map<String, String> loadLang(String path) throws Exception {
		Gson gson = new Gson();
		Type mapType = new TypeToken<Map<String, String>>() {}.getType();
		try (InputStream is = SettingRegistryCoverageTest.class.getResourceAsStream(path)) {
			assertNotNull(is, "Missing lang resource: " + path);
			return gson.fromJson(new String(is.readAllBytes(), StandardCharsets.UTF_8), mapType);
		}
	}
}
