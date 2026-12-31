package com.pixelscale.test;

import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.diagnostics.PixelScaleRegressionGuard;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RegressionGuardTest {

	@Test
	void pureThresholdRequiresKnownBaselineAndStrictRatioDrop() {
		// No baseline or invalid numbers must never trigger
		assertFalse(PixelScaleRegressionGuard.isBelowThreshold(50.0f, 0.0f, 0.95f));
		assertFalse(PixelScaleRegressionGuard.isBelowThreshold(50.0f, 4.0f, 0.95f));
		assertFalse(PixelScaleRegressionGuard.isBelowThreshold(0.0f, 100.0f, 0.95f));
		assertFalse(PixelScaleRegressionGuard.isBelowThreshold(Float.NaN, 100.0f, 0.95f));
		assertFalse(PixelScaleRegressionGuard.isBelowThreshold(50.0f, Float.POSITIVE_INFINITY, 0.95f));

		// Boundary around 0.95 * 100 = 95
		assertFalse(PixelScaleRegressionGuard.isBelowThreshold(100.0f, 100.0f, 0.95f));
		assertFalse(PixelScaleRegressionGuard.isBelowThreshold(95.0f, 100.0f, 0.95f));
		assertTrue(PixelScaleRegressionGuard.isBelowThreshold(94.9f, 100.0f, 0.95f));
		assertTrue(PixelScaleRegressionGuard.isBelowThreshold(60.0f, 100.0f, 0.95f));
	}

	@Test
	void neverAlertsWithoutKnownBaseline() {
		PixelScaleRegressionGuard guard = new PixelScaleRegressionGuard();
		for (int i = 0; i < 20; i++) {
			assertFalse(guard.step(true, true, 30.0f, 0.0f, 1_000L));
		}
		assertFalse(guard.hasAlertedThisSession());
		assertFalse(guard.isAlertBannerActive());
		assertFalse(guard.consumePendingChatNotification());
	}

	@Test
	void alertsOnceAfterTenConsecutiveSecondsAndResetsOnRecovery() {
		PixelScaleRegressionGuard guard = new PixelScaleRegressionGuard();
		// Establish baseline (~100 FPS) during FG OFF warmup (>= 3s)
		for (int i = 0; i < 4; i++) {
			assertFalse(guard.step(true, false, 100.0f, 100.0f, 1_000L));
		}
		assertTrue(guard.getKnownBaselineFps() >= 99.0f);

		// Drop below 0.95 * 100 for 9 seconds -> not yet
		for (int i = 0; i < 9; i++) {
			assertFalse(guard.step(true, true, 80.0f, 0.0f, 1_000L));
		}
		assertFalse(guard.hasAlertedThisSession());

		// Recover for 1 second -> timer must reset
		assertFalse(guard.step(true, true, 120.0f, 0.0f, 1_000L));

		// Drop again for 9 seconds -> still not triggered
		for (int i = 0; i < 9; i++) {
			assertFalse(guard.step(true, true, 80.0f, 0.0f, 1_000L));
		}
		assertFalse(guard.hasAlertedThisSession());

		// 10th consecutive second triggers ONCE
		assertTrue(guard.step(true, true, 80.0f, 0.0f, 1_000L));
		assertTrue(guard.hasAlertedThisSession());
		assertTrue(guard.isAlertBannerActive());
		assertEquals(80, guard.getLastAlertFgFps());
		assertEquals(100, guard.getLastAlertBaselineFps());
		assertTrue(guard.consumePendingChatNotification());
		assertFalse(guard.consumePendingChatNotification(), "Chat notification must only be consumed once");

		// Continued low FPS in the same session must never spam again
		for (int i = 0; i < 20; i++) {
			assertFalse(guard.step(true, true, 50.0f, 0.0f, 1_000L));
		}
		assertFalse(guard.consumePendingChatNotification());

		guard.dismissAlert();
		assertFalse(guard.isAlertBannerActive());
	}

	@Test
	void disabledGuardRunsNothingAndNeverAutoDisablesFg() {
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.enabled = true;
		cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_4X;
		cfg.enableRegressionGuard = false;

		PixelScaleRegressionGuard guard = new PixelScaleRegressionGuard();
		for (int i = 0; i < 5; i++) {
			assertFalse(guard.step(cfg.enableRegressionGuard, false, 120.0f, 120.0f, 1_000L));
		}
		assertEquals(0.0f, guard.getKnownBaselineFps(), 0.001f);

		guard.recordBaseline(120.0f);
		for (int i = 0; i < 15; i++) {
			assertFalse(guard.step(cfg.enableRegressionGuard, true, 40.0f, 0.0f, 1_000L));
		}
		assertFalse(guard.hasAlertedThisSession());
		assertEquals(PixelScaleConfig.FrameGenMode.ON_4X, cfg.frameGenMode, "Guard must never auto-disable FG");
	}
}
