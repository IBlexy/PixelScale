package com.pixelscale.client.mixin;

import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.gui.PixelScaleHud;
import net.minecraft.client.gui.components.debug.DebugEntryFps;
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(DebugEntryFps.class)
public abstract class MixinDebugEntryFps {
	@Inject(method = "display", at = @At("TAIL"))
	private void pixelscale$addF3Line(
		DebugScreenDisplayer displayer,
		Level level,
		LevelChunk clientChunk,
		LevelChunk serverChunk,
		CallbackInfo ci
	) {
		if (PixelScaleConfig.get().showF3DebugInfo) {
			displayer.addPriorityLine(PixelScaleHud.formatF3DebugLine());
		}
	}
}
