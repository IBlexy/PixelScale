package com.pixelscale.test;

import com.pixelscale.client.config.PixelScaleAutoResolver;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.config.PixelScalePendingRevert;
import com.pixelscale.client.config.PixelScaleSettingRegistry;
import com.pixelscale.client.config.SettingDef;
import com.pixelscale.client.render.PixelScaleMath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProfileTest {
	@Test
	void profileApplicationIsIdempotentForAllProfiles() {
		PixelScaleAutoResolver.RuntimeContext ctx = new PixelScaleAutoResolver.RuntimeContext(
			false, false, PixelScaleMath.HardwareTier.MAINSTREAM, 1920, 1080
		);
		for (PixelScaleConfig.Profile profile : PixelScaleConfig.Profile.values()) {
			if (profile == PixelScaleConfig.Profile.CUSTOM) {
				continue;
			}
			PixelScaleConfig cfg = new PixelScaleConfig();
			PixelScaleAutoResolver.applyProfile(cfg, profile, ctx);
			String snap1 = snapshot(cfg);
			PixelScaleAutoResolver.applyProfile(cfg, profile, ctx);
			String snap2 = snapshot(cfg);
			assertEquals(snap1, snap2, "Applying profile twice must be idempotent: " + profile);
			assertEquals(profile, cfg.activeProfile);
			assertTrue(cfg.enabled);
		}
	}

	@Test
	void batteryProfileEnablesEcoModeAndFastOpticalFlow() {
		PixelScaleConfig cfg = new PixelScaleConfig();
		PixelScaleAutoResolver.RuntimeContext ctx = new PixelScaleAutoResolver.RuntimeContext(
			false, false, PixelScaleMath.HardwareTier.HIGH_END, 1920, 1080
		);
		PixelScaleAutoResolver.applyProfile(cfg, PixelScaleConfig.Profile.BATTERY, ctx);
		assertEquals(PixelScaleConfig.Profile.BATTERY, cfg.activeProfile);
		assertTrue(cfg.ecoMode);
		assertEquals(PixelScaleConfig.FrameGenMode.ON_2X, cfg.frameGenMode);
		assertTrue(cfg.fastOpticalFlow, "BATTERY/ecoMode must resolve fastOpticalFlow to true");
	}

	@Test
	@SuppressWarnings("unchecked")
	void manualEditToProfileManagedSettingSwitchesProfileToCustomWithoutRevertingValue() {
		PixelScaleConfig cfg = new PixelScaleConfig();
		PixelScaleAutoResolver.RuntimeContext ctx = new PixelScaleAutoResolver.RuntimeContext(
			false, false, PixelScaleMath.HardwareTier.MAINSTREAM, 1920, 1080
		);
		PixelScaleAutoResolver.applyProfile(cfg, PixelScaleConfig.Profile.BALANCED, ctx);
		assertEquals(PixelScaleConfig.Profile.BALANCED, cfg.activeProfile);

		List<SettingDef<?>> defs = PixelScaleSettingRegistry.create(cfg, () -> ctx, () -> {});

		// Non-managed setting (f3_info) must NOT flip activeProfile to CUSTOM
		SettingDef<Boolean> f3Def = (SettingDef<Boolean>) PixelScaleSettingRegistry.findById(defs, "f3_info");
		assertNotNull(f3Def);
		assertFalse(f3Def.profileManaged());
		f3Def.setter().accept(false);
		assertEquals(PixelScaleConfig.Profile.BALANCED, cfg.activeProfile);
		assertFalse(cfg.showF3DebugInfo);

		// Managed setting (frame_gen) switches profile to CUSTOM and preserves user's value
		SettingDef<PixelScaleConfig.FrameGenMode> fgDef =
			(SettingDef<PixelScaleConfig.FrameGenMode>) PixelScaleSettingRegistry.findById(defs, "frame_gen");
		assertNotNull(fgDef);
		assertTrue(fgDef.profileManaged());
		fgDef.setter().accept(PixelScaleConfig.FrameGenMode.ON_4X);
		assertEquals(PixelScaleConfig.Profile.CUSTOM, cfg.activeProfile);
		assertEquals(PixelScaleConfig.FrameGenMode.ON_4X, cfg.frameGenMode);

		// Re-apply QUALITY, then edit a Tri-state managed setting
		PixelScaleAutoResolver.applyProfile(cfg, PixelScaleConfig.Profile.QUALITY, ctx);
		assertEquals(PixelScaleConfig.Profile.QUALITY, cfg.activeProfile);
		SettingDef<PixelScaleConfig.Tri> depthDef =
			(SettingDef<PixelScaleConfig.Tri>) PixelScaleSettingRegistry.findById(defs, "depth_reproj");
		assertNotNull(depthDef);
		depthDef.setter().accept(PixelScaleConfig.Tri.OFF);
		assertEquals(PixelScaleConfig.Profile.CUSTOM, cfg.activeProfile);
		assertFalse(cfg.useDepthReprojection);
	}

	@Test
	void disablingFsrAndConfirmingKeepPersistsOffWhileUnconfirmedReverts(@TempDir Path tempDir) {
		PixelScaleConfig.setConfigDir(tempDir);
		try {
			PixelScaleConfig cfg = new PixelScaleConfig();
			PixelScaleAutoResolver.RuntimeContext ctx = new PixelScaleAutoResolver.RuntimeContext(
				false, false, PixelScaleMath.HardwareTier.MAINSTREAM, 1920, 1080
			);
			PixelScaleAutoResolver.applyProfile(cfg, PixelScaleConfig.Profile.BALANCED, ctx);
			assertEquals(PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL, cfg.upscaleMode);
			assertEquals(PixelScaleConfig.UpscaleQuality.QUALITY, cfg.upscaleQuality);

			PixelScalePendingRevert pending = new PixelScalePendingRevert();
			pending.captureBeforeRiskyChange(cfg, 1_000L);
			cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.OFF);
			assertEquals(PixelScaleConfig.UpscaleMode.OFF, cfg.upscaleMode);
			assertEquals(PixelScaleConfig.UpscaleQuality.OFF, cfg.upscaleQuality);

			// Confirming (Keep or Save & Close) preserves OFF across save/load
			pending.keep();
			assertFalse(pending.isPending());
			cfg.save();
			PixelScaleConfig reloaded = PixelScaleConfig.load();
			assertEquals(PixelScaleConfig.UpscaleMode.OFF, reloaded.upscaleMode);
			assertEquals(PixelScaleConfig.UpscaleQuality.OFF, reloaded.upscaleQuality);

			// Unconfirmed risky change reverts cleanly on cancel/timeout
			pending.captureBeforeRiskyChange(reloaded, 2_000L);
			reloaded.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.PERFORMANCE);
			assertTrue(pending.isExpired(12_000L));
			assertTrue(pending.revert(reloaded));
			assertEquals(PixelScaleConfig.UpscaleMode.OFF, reloaded.upscaleMode);
			assertEquals(PixelScaleConfig.UpscaleQuality.OFF, reloaded.upscaleQuality);
		} finally {
			PixelScaleConfig.setConfigDir(null);
		}
	}

	private static String snapshot(PixelScaleConfig c) {
		return c.activeProfile + "|" + c.enabled + "|" + c.frameGenMode + "|" + c.upscaleMode + "|"
			+ c.upscaleQuality + "|" + c.rcasSharpness + "|" + c.rcasAtNative + "|" + c.motionBlurStrength + "|"
			+ c.ecoMode + "|" + c.lowLatencyFg + "|" + c.adaptiveMinBaseFps + "|" + c.flowConfidenceStrength + "|"
			+ c.useDepthReprojection + "|" + c.opticalFlowRefinement + "|" + c.fastOpticalFlow + "|"
			+ c.subPixelJitter + "|" + c.negativeMipBias + "|"
			+ c.triUseDepthReprojection + "|" + c.triOpticalFlowRefinement + "|" + c.triFastOpticalFlow + "|"
			+ c.triSubPixelJitter + "|" + c.triNegativeMipBias;
	}
}
