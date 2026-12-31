package com.pixelscale.client.gui;

import com.pixelscale.client.PixelScaleClient;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.render.PixelScaleTelemetry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;

public final class PixelScaleHud {
	private PixelScaleHud() {
	}

	public static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
		event.registerAboveAll(
			ResourceLocation.fromNamespaceAndPath(PixelScaleClient.MOD_ID, "perf_overlay"),
			PixelScaleHud::renderOverlay
		);
	}

	public static String formatF3DebugLine() {
		return PixelScaleTelemetry.formatF3Line();
	}

	private static void renderOverlay(GuiGraphics gui, DeltaTracker deltaTracker) {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		if (!cfg.enabled || (!cfg.showHudOverlay && !cfg.splitScreenCompare)) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return;
		}

		Font font = mc.font;
		String leftLabel = Component.translatable("pixelscale.split.left").getString();
		String rightLabel = Component.translatable("pixelscale.split.right").getString();
		PixelScaleTelemetry.renderHudElements(new PixelScaleTelemetry.HudDrawOps() {
			@Override
			public int guiWidth() {
				return gui.guiWidth();
			}

			@Override
			public int guiHeight() {
				return gui.guiHeight();
			}

			@Override
			public int stringWidth(String text) {
				return font.width(text);
			}

			@Override
			public void fill(int x1, int y1, int x2, int y2, int color) {
				gui.fill(x1, y1, x2, y2, color);
			}

			@Override
			public void drawText(String text, int x, int y, int color) {
				gui.drawString(font, text, x, y, color);
			}
		}, leftLabel, rightLabel);
	}
}