package com.pixelscale.client.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class PixelScaleScreen extends AbstractRegistryPixelScaleScreen {
	public PixelScaleScreen(Screen parent) {
		super(parent);
	}

	@Override
	protected void syncWidgetsFromConfig() {
		super.syncWidgetsFromConfig();
	}

	@Override
	protected void setWidgetVisible(AbstractWidget widget, boolean visible) {
		widget.visible = visible;
	}

	@Override
	protected boolean isWidgetVisible(AbstractWidget widget) {
		return widget.visible;
	}

	@Override
	protected void closeToParent() {
		if (this.minecraft != null) {
			this.minecraft.gui.setScreen(this.parent);
		}
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		return handleScroll(scrollY) || super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor gui, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(gui, mouseX, mouseY, partialTick);
		renderChrome(new ScreenDrawOps() {
			@Override
			public void fill(int x1, int y1, int x2, int y2, int color) {
				gui.fill(x1, y1, x2, y2, color);
			}

			@Override
			public void drawCentered(Font font, Component text, int x, int y, int color) {
				gui.centeredText(font, text, x, y, color);
			}

			@Override
			public void drawText(Font font, Component text, int x, int y, int color) {
				gui.text(font, text, x, y, color);
			}
		});
	}
}
