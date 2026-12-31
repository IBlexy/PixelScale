package com.pixelscale.test;

import com.pixelscale.client.config.PixelScaleAutoResolver;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.config.PixelScaleProfileCodec;
import com.pixelscale.client.render.PixelScaleMath;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProfileCodecTest {

	@Test
	void exportAndReimportRoundTripProducesZeroDiffs() {
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.enabled = true;
		cfg.activeProfile = PixelScaleConfig.Profile.BALANCED;
		cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_2X;
		cfg.upscaleMode = PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL;
		cfg.upscaleQuality = PixelScaleConfig.UpscaleQuality.QUALITY;
		cfg.rcasSharpness = 0.45f;
		cfg.motionBlurStrength = 0.20f;

		String json = PixelScaleProfileCodec.exportJson(cfg);
		PixelScaleProfileCodec.ParseResult res = PixelScaleProfileCodec.previewImport(json, cfg);

		assertTrue(res.valid());
		assertEquals(PixelScaleProfileCodec.SUPPORTED_SCHEMA_VERSION, res.schemaVersion());
		assertTrue(res.diffs().isEmpty(), "Identical export/import must have 0 diffs");
		assertTrue(res.ignoredKeys().isEmpty());
		assertTrue(res.rejectedEntries().isEmpty());
	}

	@Test
	void previewDoesNotMutateTargetAndIgnoresUnknownKeysWhileRejectingOutOfRangeValues() {
		PixelScaleConfig current = new PixelScaleConfig();
		current.enabled = false;
		current.frameGenMode = PixelScaleConfig.FrameGenMode.OFF;
		current.rcasSharpness = 0.25f;
		current.adaptiveMinBaseFps = 28;
		current.customRenderScale = 0.85f;

		String incomingJson = """
			{
			  "schemaVersion": 1,
			  "type": "pixelscale_profile",
			  "settings": {
			    "enabled": true,
			    "frameGenMode": "ON_3X",
			    "rcasSharpness": 0.60,
			    "triNegativeMipBias": "OFF",
			    "unknownFutureFlag": 12345,
			    "anotherUnknown": "hello",
			    "customRenderScale": 5.0,
			    "adaptiveMinBaseFps": 5,
			    "upscaleMode": "INVALID_ENUM_VALUE",
			    "ecoMode": "not_a_boolean"
			  }
			}
			""";

		PixelScaleProfileCodec.ParseResult preview = PixelScaleProfileCodec.previewImport(incomingJson, current);
		assertTrue(preview.valid());

		// Preview must NOT mutate current config
		assertFalse(current.enabled);
		assertEquals(PixelScaleConfig.FrameGenMode.OFF, current.frameGenMode);
		assertEquals(0.25f, current.rcasSharpness, 0.001f);

		// Unknown keys ignored cleanly
		assertEquals(2, preview.ignoredKeys().size());
		assertTrue(preview.ignoredKeys().contains("unknownFutureFlag"));
		assertTrue(preview.ignoredKeys().contains("anotherUnknown"));

		// Out-of-range / invalid type entries rejected
		assertEquals(4, preview.rejectedEntries().size());
		assertTrue(preview.rejectedEntries().contains("customRenderScale"));
		assertTrue(preview.rejectedEntries().contains("adaptiveMinBaseFps"));
		assertTrue(preview.rejectedEntries().contains("upscaleMode"));
		assertTrue(preview.rejectedEntries().contains("ecoMode"));

		// Valid changed keys present in diff preview
		assertEquals(4, preview.diffs().size());

		// Applying updates ONLY validated keys and leaves rejected keys untouched
		PixelScaleAutoResolver.RuntimeContext ctx = new PixelScaleAutoResolver.RuntimeContext(
			false, false, PixelScaleMath.HardwareTier.MAINSTREAM, 1920, 1080
		);
		int applied = PixelScaleProfileCodec.applyImport(preview, current, ctx);
		assertEquals(4, applied);
		assertTrue(current.enabled);
		assertEquals(PixelScaleConfig.FrameGenMode.ON_3X, current.frameGenMode);
		assertEquals(0.60f, current.rcasSharpness, 0.001f);
		assertEquals(PixelScaleConfig.Tri.OFF, current.triNegativeMipBias);
		assertFalse(current.negativeMipBias);

		// Rejected out-of-range values must NOT have overwritten current values
		assertEquals(0.85f, current.customRenderScale, 0.001f);
		assertEquals(28, current.adaptiveMinBaseFps);
	}

	@Test
	void schemaVersionAndMalformedJsonAreRejected() {
		PixelScaleConfig cfg = new PixelScaleConfig();

		assertFalse(PixelScaleProfileCodec.previewImport("", cfg).valid());
		assertFalse(PixelScaleProfileCodec.previewImport("{not json", cfg).valid());
		assertFalse(PixelScaleProfileCodec.previewImport("{\"settings\":{}}", cfg).valid());
		assertFalse(PixelScaleProfileCodec.previewImport("{\"schemaVersion\":99,\"settings\":{}}", cfg).valid());
		assertFalse(PixelScaleProfileCodec.previewImport("{\"schemaVersion\":0,\"settings\":{}}", cfg).valid());
		assertFalse(PixelScaleProfileCodec.previewImport("{\"schemaVersion\":1}", cfg).valid());
	}
}
