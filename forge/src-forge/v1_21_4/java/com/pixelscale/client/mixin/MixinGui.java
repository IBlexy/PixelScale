package com.pixelscale.client.mixin;

import com.pixelscale.client.gui.PixelScaleHud;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
public abstract class MixinGui {
	@Inject(method = "render", at = @At("TAIL"))
	private void pixelscale$renderHudOverlay(GuiGraphics guiGraphics, DeltaTracker deltaTracker, CallbackInfo ci) {
		PixelScaleHud.renderOverlay(guiGraphics);
	}
}
