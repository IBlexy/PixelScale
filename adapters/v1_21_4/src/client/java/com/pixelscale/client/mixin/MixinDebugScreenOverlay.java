package com.pixelscale.client.mixin;

import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.gui.PixelScaleHud;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(DebugScreenOverlay.class)
public abstract class MixinDebugScreenOverlay {
	@Inject(method = "getGameInformation", at = @At("RETURN"))
	private void pixelscale$addF3Line(CallbackInfoReturnable<List<String>> cir) {
		if (!PixelScaleConfig.get().showF3DebugInfo) {
			return;
		}
		List<String> lines = cir.getReturnValue();
		if (lines != null) {
			int idx = Math.min(1, lines.size());
			lines.add(idx, PixelScaleHud.formatF3DebugLine());
		}
	}
}
