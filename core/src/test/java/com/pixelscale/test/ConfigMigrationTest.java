package com.pixelscale.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.pixelscale.client.config.PixelScaleAutoResolver;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.render.PixelScaleMath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConfigMigrationTest {
	@Test
	void v130ConfigMigratesWithoutChangingEffectiveValuesAndPreservesUnknownKeys(@TempDir Path tempDir) throws Exception {
		PixelScaleConfig.setConfigDir(tempDir);
		try {
			String v130Json = """
				{
				  "configVersion": 5,
				  "enabled": true,
				  "frameGenMode": "ON_3X",
				  "upscaleMode": "XESS_TEMPORAL",
				  "upscaleQuality": "BALANCED",
				  "customRenderScale": 0.72,
				  "rcasSharpness": 0.44,
				  "rcasAtNative": false,
				  "motionBlurStrength": 0.35,
				  "useDepthReprojection": false,
				  "opticalFlowRefinement": false,
				  "flowConfidenceStrength": 0.62,
				  "adaptiveMinBaseFps": 34,
				  "lowLatencyFg": true,
				  "fastOpticalFlow": true,
				  "ecoMode": true,
				  "subPixelJitter": false,
				  "negativeMipBias": true,
				  "targetDynamicFps": 120,
				  "showF3DebugInfo": false,
				  "showHudOverlay": true,
				  "showFrameTimeGraph": false,
				  "splitScreenCompare": true,
				  "splitScreenPosition": 0.35,
				  "debugShowMotionVectors": true,
				  "futureSettingFlag": true,
				  "customUserMetadata": {
				    "tag": "keep-me",
				    "version": 99
				  }
				}
				""";
			Path cfgFile = tempDir.resolve("pixelscale.json");
			Files.writeString(cfgFile, v130Json);

			PixelScaleConfig loaded = PixelScaleConfig.load();
			assertEquals(6, loaded.configVersion);
			assertEquals(PixelScaleConfig.Profile.CUSTOM, loaded.activeProfile);

			// Effective values from 1.3.0 must be 100% preserved
			assertTrue(loaded.enabled);
			assertEquals(PixelScaleConfig.FrameGenMode.ON_3X, loaded.frameGenMode);
			assertEquals(PixelScaleConfig.UpscaleMode.XESS_TEMPORAL, loaded.upscaleMode);
			assertEquals(PixelScaleConfig.UpscaleQuality.BALANCED, loaded.upscaleQuality);
			assertEquals(0.72f, loaded.customRenderScale, 1e-4f);
			assertEquals(0.44f, loaded.rcasSharpness, 1e-4f);
			assertFalse(loaded.rcasAtNative);
			assertEquals(0.35f, loaded.motionBlurStrength, 1e-4f);
			assertFalse(loaded.useDepthReprojection);
			assertFalse(loaded.opticalFlowRefinement);
			assertEquals(0.62f, loaded.flowConfidenceStrength, 1e-4f);
			assertEquals(34, loaded.adaptiveMinBaseFps);
			assertTrue(loaded.lowLatencyFg);
			assertTrue(loaded.fastOpticalFlow);
			assertFalse(loaded.ecoMode, "Eco / Battery Saver must always start OFF on mod startup");
			assertFalse(loaded.subPixelJitter);
			assertTrue(loaded.negativeMipBias);
			assertEquals(120, loaded.targetDynamicFps);
			assertFalse(loaded.showF3DebugInfo);
			assertTrue(loaded.showHudOverlay);
			assertFalse(loaded.showFrameTimeGraph);
			assertTrue(loaded.splitScreenCompare);
			assertEquals(0.35f, loaded.splitScreenPosition, 1e-4f);
			assertTrue(loaded.debugShowMotionVectors);

			// Migrated Tri-state fields MUST be explicit ON/OFF, NEVER AUTO
			assertEquals(PixelScaleConfig.Tri.OFF, loaded.triUseDepthReprojection);
			assertEquals(PixelScaleConfig.Tri.OFF, loaded.triOpticalFlowRefinement);
			assertEquals(PixelScaleConfig.Tri.ON, loaded.triFastOpticalFlow);
			assertEquals(PixelScaleConfig.Tri.OFF, loaded.triSubPixelJitter);
			assertEquals(PixelScaleConfig.Tri.ON, loaded.triNegativeMipBias);

			// Re-resolving even under Vulkan + Iris ON must NOT alter migrated explicit ON/OFF values
			PixelScaleAutoResolver.resolve(
				loaded,
				new PixelScaleAutoResolver.RuntimeContext(true, true, PixelScaleMath.HardwareTier.HIGH_END, 3840, 2160)
			);
			assertFalse(loaded.useDepthReprojection);
			assertFalse(loaded.opticalFlowRefinement);
			assertTrue(loaded.fastOpticalFlow);
			assertFalse(loaded.subPixelJitter);
			assertTrue(loaded.negativeMipBias);

			// Save and reload again: effective values identical AND unknown keys preserved
			loaded.save();
			PixelScaleConfig reloaded = PixelScaleConfig.load();
			assertEquals(6, reloaded.configVersion);
			assertEquals(loaded.frameGenMode, reloaded.frameGenMode);
			assertEquals(loaded.upscaleMode, reloaded.upscaleMode);
			assertEquals(loaded.triNegativeMipBias, reloaded.triNegativeMipBias);
			assertTrue(reloaded.negativeMipBias);

			JsonObject savedJson = JsonParser.parseString(Files.readString(cfgFile)).getAsJsonObject();
			assertTrue(savedJson.has("futureSettingFlag"), "Unknown primitive key must be preserved");
			assertTrue(savedJson.get("futureSettingFlag").getAsBoolean());
			assertTrue(savedJson.has("customUserMetadata"), "Unknown object key must be preserved");
			assertEquals("keep-me", savedJson.getAsJsonObject("customUserMetadata").get("tag").getAsString());
			assertEquals(99, savedJson.getAsJsonObject("customUserMetadata").get("version").getAsInt());
		} finally {
			PixelScaleConfig.setConfigDir(null);
		}
	}
}
