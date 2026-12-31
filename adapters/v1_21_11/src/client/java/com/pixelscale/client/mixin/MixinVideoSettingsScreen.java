package com.pixelscale.client.mixin;

import com.pixelscale.client.gui.PixelScaleScreen;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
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

	@Inject(method = "addOptions", at = @At("TAIL"))
	private void pixelscale$addVideoSettingsButton(CallbackInfo ci) {
		if (this.list != null) {
			this.list.addSmall(
				Button.builder(Component.translatable("pixelscale.video_button"), btn -> {
					if (this.minecraft != null) {
						this.minecraft.setScreen(new PixelScaleScreen(this));
					}
				}).width(310).build(),
				null
			);
		}
	}
}
