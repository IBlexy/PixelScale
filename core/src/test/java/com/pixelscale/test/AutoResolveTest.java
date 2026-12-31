package com.pixelscale.test;

import com.pixelscale.client.config.PixelScaleAutoResolver;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.config.PixelScaleSettingRegistry;
import com.pixelscale.client.config.SettingDef;
import com.pixelscale.client.render.PixelScaleMath;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AutoResolveTest {
	@Test
	void autoResolverCoversAllBackendIrisAndHardwareTierCombinations() {
		boolean[] backends = { false, true }; // OpenGL, Vulkan
		boolean[] irisStates = { false, true }; // Iris OFF, Iris ON
		PixelScaleMath.HardwareTier[] tiers = PixelScaleMath.HardwareTier.values();

		for (boolean vulkan : backends) {
			for (boolean iris : irisStates) {
				for (PixelScaleMath.HardwareTier tier : tiers) {
					PixelScaleConfig cfg = new PixelScaleConfig();
					cfg.enabled = true;
					cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.QUALITY);
					cfg.resetTriToAuto();

					PixelScaleAutoResolver.RuntimeContext ctx = new PixelScaleAutoResolver.RuntimeContext(
						vulkan, iris, tier, 1920, 1080
					);
					PixelScaleAutoResolver.resolve(cfg, ctx);

					String label = "vulkan=" + vulkan + ", iris=" + iris + ", tier=" + tier;
					assertTrue(cfg.useDepthReprojection, label);
					assertTrue(cfg.opticalFlowRefinement, label);
					assertEquals(tier == PixelScaleMath.HardwareTier.INTEGRATED, cfg.fastOpticalFlow, label);
					assertEquals(!iris, cfg.subPixelJitter, label);
					assertEquals(!vulkan && !iris, cfg.negativeMipBias, label);

					// Verify UI inactive reason key matches backend/Iris reality
					List<SettingDef<?>> defs = PixelScaleSettingRegistry.create(cfg, () -> ctx, () -> {});
					SettingDef<?> mipDef = PixelScaleSettingRegistry.findById(defs, "negative_mip_bias");
					SettingDef<?> jitDef = PixelScaleSettingRegistry.findById(defs, "subpixel_jitter");
					assertNotNull(mipDef);
					assertNotNull(jitDef);

					if (vulkan) {
						assertEquals("pixelscale.inactive.vulkan_unsupported", mipDef.getInactiveReasonKey(), label);
					} else if (iris) {
						assertEquals("pixelscale.inactive.iris_active", mipDef.getInactiveReasonKey(), label);
					} else {
						assertNull(mipDef.getInactiveReasonKey(), label);
					}

					if (iris) {
						assertEquals("pixelscale.inactive.iris_active", jitDef.getInactiveReasonKey(), label);
					} else {
						assertNull(jitDef.getInactiveReasonKey(), label);
					}
				}
			}
		}
	}

	@Test
	void explicitOnAndOffOverrideAutoResolution() {
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.triUseDepthReprojection = PixelScaleConfig.Tri.OFF;
		cfg.triOpticalFlowRefinement = PixelScaleConfig.Tri.OFF;
		cfg.triFastOpticalFlow = PixelScaleConfig.Tri.ON;
		cfg.triSubPixelJitter = PixelScaleConfig.Tri.ON;
		cfg.triNegativeMipBias = PixelScaleConfig.Tri.OFF;

		PixelScaleAutoResolver.resolve(
			cfg,
			new PixelScaleAutoResolver.RuntimeContext(false, false, PixelScaleMath.HardwareTier.HIGH_END, 1920, 1080)
		);
		assertFalse(cfg.useDepthReprojection);
		assertFalse(cfg.opticalFlowRefinement);
		assertTrue(cfg.fastOpticalFlow);
		assertTrue(cfg.subPixelJitter);
		assertFalse(cfg.negativeMipBias);
	}

	@Test
	void mobileGlesWrapperDisablesMipBiasAndEnablesFastFlowOnAuto() {
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.resetTriToAuto();

		PixelScaleAutoResolver.RuntimeContext mobileCtx = new PixelScaleAutoResolver.RuntimeContext(
			false, false, PixelScaleMath.HardwareTier.MAINSTREAM, 1920, 1080, true
		);
		PixelScaleAutoResolver.resolve(cfg, mobileCtx);
		assertTrue(cfg.fastOpticalFlow);
		assertFalse(cfg.negativeMipBias);
		assertTrue(cfg.subPixelJitter);
	}
}
