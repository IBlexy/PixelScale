package com.pixelscale.client.diagnostics;

import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.gl.MobileGlCompat;
import com.pixelscale.client.gui.AbstractRegistryPixelScaleScreen;
import com.pixelscale.client.render.PixelScaleEngine;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

/**
 * Shared client-tick coordinator for Faz 2 features (First-Run Wizard, live 15s A/B test,
 * and FG Regression Guard). Does zero work for any feature disabled in {@link PixelScaleConfig}.
 */
public final class PixelScaleClientTickHelper {
	private static int lastShownAbSecond = -1;
	private static PixelScaleWizardController.AbPhase lastShownAbPhase = PixelScaleWizardController.AbPhase.IDLE;
	private static int lastShownBenchSecond = -1;
	private static PixelScaleBenchmarkController.Phase lastShownBenchPhase = PixelScaleBenchmarkController.Phase.IDLE;

	private PixelScaleClientTickHelper() {
	}

	public static void tick(
		boolean inWorld,
		boolean anyScreenOpen,
		int mcFps,
		Consumer<Component> sendOverlay,
		Consumer<Component> sendChat,
		Runnable openWizardScreen
	) {
		PixelScaleConfig cfg = PixelScaleConfig.get();

		// 0. 20-second Fixed-Scene Benchmark (zero work when idle; aborts cleanly if pause/GUI screen opens)
		PixelScaleBenchmarkController bench = PixelScaleBenchmarkController.get();
		if (bench.isRunning()) {
			if (!inWorld || anyScreenOpen) {
				bench.abort(cfg);
				lastShownBenchSecond = -1;
				lastShownBenchPhase = PixelScaleBenchmarkController.Phase.IDLE;
				if (inWorld && sendOverlay != null) {
					sendOverlay.accept(Component.translatable("pixelscale.bench.aborted").withStyle(ChatFormatting.YELLOW));
				}
				return;
			}
			long nowMs = System.currentTimeMillis();
			bench.tick(cfg, true, mcFps, nowMs);
			if (bench.isRunning() && sendOverlay != null) {
				int remSec = bench.getRemainingPhaseSeconds(nowMs);
				PixelScaleBenchmarkController.Phase ph = bench.getPhase();
				if (remSec != lastShownBenchSecond || ph != lastShownBenchPhase) {
					lastShownBenchSecond = remSec;
					lastShownBenchPhase = ph;
					String key = (ph == PixelScaleBenchmarkController.Phase.MEASURING_OFF)
						? "pixelscale.bench.progress_off"
						: "pixelscale.bench.progress_on";
					sendOverlay.accept(Component.translatable(key, remSec).withStyle(ChatFormatting.GOLD));
				}
			}
			if (openWizardScreen != null && bench.consumePendingReopenBenchmark()) {
				AbstractRegistryPixelScaleScreen.requestInitialMode(AbstractRegistryPixelScaleScreen.ViewMode.BENCHMARK);
				openWizardScreen.run();
			}
			return;
		} else {
			lastShownBenchSecond = -1;
			lastShownBenchPhase = PixelScaleBenchmarkController.Phase.IDLE;
			if (inWorld && openWizardScreen != null && bench.consumePendingReopenBenchmark()) {
				AbstractRegistryPixelScaleScreen.requestInitialMode(AbstractRegistryPixelScaleScreen.ViewMode.BENCHMARK);
				openWizardScreen.run();
				return;
			}
		}

		// 0b. One-time mobile GL renderer fallback guidance in chat (zero spam)
		if (inWorld && sendChat != null && PixelScaleEngine.get().consumeMobileGlHintNotice()) {
			String key = MobileGlCompat.get().gl4es()
				? "pixelscale.gl.failure_gl4es"
				: "pixelscale.gl.failure_generic";
			sendChat.accept(Component.translatable(key).withStyle(ChatFormatting.YELLOW));
		}

		// 1. Regression Guard (zero work when disabled)
		if (cfg.enableRegressionGuard) {
			PixelScaleRegressionGuard guard = PixelScaleRegressionGuard.get();
			guard.tickLive(inWorld, anyScreenOpen, mcFps);
			if (inWorld && sendChat != null && guard.consumePendingChatNotification()) {
				sendChat.accept(
					Component.translatable(
						"pixelscale.guard.chat_warning",
						guard.getLastAlertFgFps(),
						guard.getLastAlertBaselineFps()
					).withStyle(ChatFormatting.YELLOW)
				);
			}
		}

		// 2. First-Run Wizard & optional 15s A/B test (zero work when disabled)
		PixelScaleWizardController wizard = PixelScaleWizardController.get();
		if (!cfg.enableFirstRunWizard) {
			if (wizard.isAbTestRunning()) {
				wizard.abortAbTest(cfg);
			}
			return;
		}

		long nowMs = System.currentTimeMillis();
		if (wizard.isAbTestRunning()) {
			if (!inWorld || anyScreenOpen) {
				wizard.abortAbTest(cfg);
				lastShownAbSecond = -1;
				lastShownAbPhase = PixelScaleWizardController.AbPhase.IDLE;
				if (inWorld && sendOverlay != null) {
					sendOverlay.accept(Component.translatable("pixelscale.wizard.ab_aborted").withStyle(ChatFormatting.YELLOW));
				}
				return;
			}
			wizard.tickAbTest(cfg, true, mcFps, nowMs);
			if (wizard.isAbTestRunning() && sendOverlay != null) {
				int remSec = wizard.getRemainingPhaseSeconds(nowMs);
				PixelScaleWizardController.AbPhase ph = wizard.getPhase();
				if (remSec != lastShownAbSecond || ph != lastShownAbPhase) {
					lastShownAbSecond = remSec;
					lastShownAbPhase = ph;
					String key = (ph == PixelScaleWizardController.AbPhase.MEASURING_OFF)
						? "pixelscale.wizard.ab_progress_off"
						: "pixelscale.wizard.ab_progress_on";
					sendOverlay.accept(Component.translatable(key, remSec).withStyle(ChatFormatting.AQUA));
				}
			}
		} else {
			lastShownAbSecond = -1;
			lastShownAbPhase = PixelScaleWizardController.AbPhase.IDLE;
		}

		if (inWorld && openWizardScreen != null) {
			if (wizard.consumePendingReopenWizard()) {
				AbstractRegistryPixelScaleScreen.requestInitialMode(AbstractRegistryPixelScaleScreen.ViewMode.WIZARD);
				openWizardScreen.run();
			} else if (wizard.shouldAutoOpenOnWorldJoin(cfg, true, anyScreenOpen)) {
				AbstractRegistryPixelScaleScreen.requestInitialMode(AbstractRegistryPixelScaleScreen.ViewMode.WIZARD);
				openWizardScreen.run();
			}
		}
	}
}
