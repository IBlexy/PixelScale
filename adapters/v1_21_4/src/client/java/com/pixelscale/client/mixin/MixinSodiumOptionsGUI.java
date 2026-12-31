package com.pixelscale.client.mixin;

import com.pixelscale.client.gui.PixelScaleScreen;
import net.caffeinemc.mods.sodium.client.gui.SodiumOptionsGUI;
import net.caffeinemc.mods.sodium.client.gui.widgets.FlatButtonWidget;
import net.caffeinemc.mods.sodium.client.util.Dim2i;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = SodiumOptionsGUI.class, remap = false)
public abstract class MixinSodiumOptionsGUI extends Screen {
	protected MixinSodiumOptionsGUI(Component title) {
		super(title);
	}

	@Inject(method = "rebuildGUI", at = @At("TAIL"))
	private void pixelscale$addSodiumButton(CallbackInfo ci) {
		this.addRenderableWidget(new FlatButtonWidget(
			new Dim2i(6, this.height - 30, 112, 20),
			Component.translatable("pixelscale.video_button_short"),
			() -> Minecraft.getInstance().setScreen(new PixelScaleScreen(this))
		));
	}
}
