package com.pixelscale.client.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.pixelscale.client.render.IrisCompatBridge;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(LevelRenderer.class)
public abstract class MixinLevelRenderer {
	@Shadow @Final private LevelTargetBundle targets;
	@Shadow @Final private LevelRenderState levelRenderState;

	@Shadow protected abstract boolean shouldRenderSky();

	/**
	 * Guards against Iris 1.12.4's {@code MixinLevelRenderer_Sky.preRenderSky}, which cancels
	 * {@code addSkyPass} at {@code SkyRenderer.prepare} when shaders are OFF and {@code fogType != NONE}
	 * (e.g. underwater). Because MC 26.4 allocates {@code targets.sky} via {@code CrossFrameResourcePool}
	 * with {@code clearColor == null}, cancelling before {@code createRenderPass(..., Optional.of(fogColor))}
	 * leaves freshly allocated scaled/resized Vulkan {@code targets.sky} textures with uninitialized VRAM
	 * garbage that {@code blitSky} and {@code improvedFog} ({@code SkySampler}) then draw onto the horizon
	 * and behind translucent water.
	 */
	@ModifyArg(
		method = "addSkyPass",
		at = @At(
			value = "INVOKE",
			target = "Lcom/mojang/blaze3d/framegraph/FramePass;executes(Ljava/lang/Runnable;)V"
		),
		index = 0
	)
	private Runnable pixelscale$guardUnderwaterSkyClear(Runnable task) {
		if (!IrisCompatBridge.isIrisLoaded()
			|| IrisCompatBridge.isShaderPackInUse()
			|| levelRenderState == null
			|| levelRenderState.cameraRenderState == null
			|| levelRenderState.cameraRenderState.fogType == FogType.NONE
			|| levelRenderState.cameraRenderState.fogData == null
			|| targets.sky == null
			|| !shouldRenderSky()) {
			return task;
		}
		return () -> {
			RenderTarget skyTarget = targets.sky.get();
			if (skyTarget != null) {
				GpuTexture skyColor = skyTarget.getColorTexture();
				if (skyColor != null && !skyColor.isClosed()) {
					RenderSystem.getDevice().createCommandEncoder().clearColorTexture(
						skyColor,
						levelRenderState.cameraRenderState.fogData.color
					);
				}
			}
			task.run();
		};
	}
}
