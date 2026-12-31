package com.pixelscale.client.mixin;

import com.pixelscale.client.gui.PixelScaleScreen;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.OptionsSubScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VideoSettingsScreen.class)
public abstract class MixinVideoSettingsScreen extends OptionsSubScreen {
	protected MixinVideoSettingsScreen(Screen lastScreen, Options options, Component title) {
		super(lastScreen, options, title);
	}

	@Inject(method = "init", at = @At("TAIL"))
	private void pixelscale$addVideoSettingsButton(CallbackInfo ci) {
		int btnW = 98;
		boolean fitsBottomRight = (this.width / 2 + 106 + btnW) <= (this.width - 4);
		int x = fitsBottomRight ? (this.width / 2 + 106) : (this.width - btnW - 6);
		int y = fitsBottomRight ? (this.height - 27) : 6;
		this.addRenderableWidget(
			Button.builder(Component.translatable("pixelscale.video_button_short"), btn -> {
				if (this.minecraft != null) {
					this.minecraft.setScreen(new PixelScaleScreen(this));
				}
			}).bounds(x, y, btnW, 20).build()
		);
	}
}
