package com.pixelscale.client.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.pixelscale.client.render.PixelScaleEngine;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class MixinGameRenderer {
	@Shadow @Final private Minecraft minecraft;
	@Shadow @Final private GameRenderState gameRenderState;
	@Shadow @Final @Mutable private RenderTarget mainRenderTarget;

	@Unique private RenderTarget pixelscale$nativeMainTarget;
	@Unique private PixelScaleEngine.FramePlan pixelscale$plan = PixelScaleEngine.FramePlan.PASSTHROUGH;
	@Unique private boolean pixelscale$hasPlanFromExtract;
	@Unique private boolean pixelscale$inputExtractRenderLevel;
	@Unique private boolean pixelscale$suppressedExtract;
	@Unique private DeltaTracker pixelscale$lastDeltaTracker;
	@Unique private boolean pixelscale$inputRenderLevel;
	@Unique private boolean pixelscale$suppressedWorldRender;
	@Unique private boolean pixelscale$renderedRealWorld;
	@Unique private boolean pixelscale$scaledGlobalsActive;
	@Unique private boolean pixelscale$auxTargetsScaled;
	@Unique private boolean pixelscale$windowSizeScaled;
	@Unique private int pixelscale$savedWindowW;
	@Unique private int pixelscale$savedWindowH;
	@Unique private final Matrix4f pixelscale$savedCamProj = new Matrix4f();
	@Unique private boolean pixelscale$camProjJittered;

	@Inject(
		method = "extract",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/GameRenderer;extractOptions()V",
			shift = At.Shift.AFTER
		),
		order = 500
	)
	private void pixelscale$planInExtract(DeltaTracker deltaTracker, boolean advanceGameTime, CallbackInfo ci) {
		pixelscale$restoreWindowSizeIfScaled();
		pixelscale$syncSkyRenderTarget(mainRenderTarget);
		pixelscale$hasPlanFromExtract = false;
		pixelscale$suppressedExtract = false;

		if (deltaTracker == DeltaTracker.ONE) {
			return;
		}

		int nativeW = gameRenderState.windowRenderState.width;
		int nativeH = gameRenderState.windowRenderState.height;
		boolean shouldRenderLevel = advanceGameTime && minecraft.isGameLoadFinished() && minecraft.level != null;
		pixelscale$inputExtractRenderLevel = shouldRenderLevel;
		pixelscale$plan = PixelScaleEngine.get().beginFrame(shouldRenderLevel, minecraft.level, mainRenderTarget, nativeW, nativeH);
		pixelscale$hasPlanFromExtract = true;
		if (pixelscale$plan == PixelScaleEngine.FramePlan.PRESENT_HELD_REAL_FRAME) {
			pixelscale$suppressedExtract = true;
		}
	}

	@ModifyVariable(
		method = "extract",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/GameRenderer;extractOptions()V",
			shift = At.Shift.AFTER
		),
		ordinal = 2,
		order = 1500
	)
	private boolean pixelscale$suppressLevelExtractIfHeld(boolean readyForLevelRendering) {
		return pixelscale$suppressedExtract ? false : readyForLevelRendering;
	}

	@ModifyVariable(
		method = "extract",
		at = @At(
			value = "FIELD",
			target = "Lnet/minecraft/client/Minecraft;gui:Lnet/minecraft/client/gui/Gui;"
		),
		ordinal = 2
	)
	private boolean pixelscale$restoreLevelExtractForGui(boolean readyForLevelRendering) {
		if (pixelscale$suppressedExtract) {
			pixelscale$suppressedExtract = false;
			return pixelscale$inputExtractRenderLevel;
		}
		return readyForLevelRendering;
	}

	@Inject(method = "extract", at = @At("RETURN"))
	private void pixelscale$safetyResetExtract(DeltaTracker deltaTracker, boolean advanceGameTime, CallbackInfo ci) {
		pixelscale$suppressedExtract = false;
	}

	@Inject(method = "render", at = @At("HEAD"), order = 500)
	private void pixelscale$captureRenderHead(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
		pixelscale$restoreWindowSizeIfScaled();
		pixelscale$syncSkyRenderTarget(mainRenderTarget);
		pixelscale$nativeMainTarget = null;
		pixelscale$suppressedWorldRender = false;
		pixelscale$renderedRealWorld = false;
		pixelscale$scaledGlobalsActive = false;
		pixelscale$lastDeltaTracker = deltaTracker;
		pixelscale$inputRenderLevel = renderLevel;

		boolean shouldRenderLevel = renderLevel && minecraft.isGameLoadFinished() && minecraft.level != null;
		if (pixelscale$hasPlanFromExtract) {
			pixelscale$hasPlanFromExtract = false;
			if (!shouldRenderLevel) {
				pixelscale$plan = PixelScaleEngine.FramePlan.PASSTHROUGH;
			}
		} else {
			int nativeW = gameRenderState.windowRenderState.width;
			int nativeH = gameRenderState.windowRenderState.height;
			pixelscale$plan = PixelScaleEngine.get().beginFrame(shouldRenderLevel, minecraft.level, mainRenderTarget, nativeW, nativeH);
		}
		if (!shouldRenderLevel && pixelscale$auxTargetsScaled) {
			pixelscale$syncAuxTargets(gameRenderState.windowRenderState.width, gameRenderState.windowRenderState.height);
			pixelscale$auxTargetsScaled = false;
		}
		if (pixelscale$plan == PixelScaleEngine.FramePlan.PRESENT_HELD_REAL_FRAME) {
			pixelscale$suppressedWorldRender = true;
		}
	}

	@ModifyVariable(method = "render", at = @At("HEAD"), argsOnly = true, order = 1500)
	private boolean pixelscale$suppressWorldIfHeld(boolean renderLevel) {
		return pixelscale$suppressedWorldRender ? false : renderLevel;
	}

	@Inject(
		method = "render",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/GlobalSettingsUniform;update(IIDJLnet/minecraft/client/DeltaTracker;ILnet/minecraft/world/phys/Vec3;Z)V",
			shift = At.Shift.AFTER
		)
	)
	private void pixelscale$beforeWorldRender(CallbackInfo ci) {
		int nativeW = gameRenderState.windowRenderState.width;
		int nativeH = gameRenderState.windowRenderState.height;
		PixelScaleEngine engine = PixelScaleEngine.get();

		switch (pixelscale$plan) {
			case PRESENT_HELD_REAL_FRAME -> {
			}
			case REAL_WORLD_SCALED -> {
				pixelscale$renderedRealWorld = true;
				engine.onBeforeRealLevelRender();
				TextureTarget scaled = (TextureTarget) engine.getOrCreateScaledWorldTarget(nativeW, nativeH);
				pixelscale$syncAuxTargets(scaled.width, scaled.height);
				pixelscale$auxTargetsScaled = true;
				pixelscale$savedWindowW = nativeW;
				pixelscale$savedWindowH = nativeH;
				gameRenderState.windowRenderState.width = scaled.width;
				gameRenderState.windowRenderState.height = scaled.height;
				minecraft.getWindow().setWidth(scaled.width);
				minecraft.getWindow().setHeight(scaled.height);
				pixelscale$windowSizeScaled = true;
				pixelscale$nativeMainTarget = mainRenderTarget;
				mainRenderTarget = scaled;
				pixelscale$syncSkyRenderTarget(scaled);
				pixelscale$updateGlobalSettings(scaled.width, scaled.height, true);
				pixelscale$scaledGlobalsActive = true;
				double depthClear = engine.isIrisShaderActiveCached() ? 1.0D : 0.0D;
				RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
					scaled.getColorTexture(),
					gameRenderState.guiRenderState.clearColorOverride,
					scaled.getDepthTexture(),
					depthClear
				);
			}
			case REAL_WORLD_NATIVE -> {
				pixelscale$renderedRealWorld = true;
				engine.onBeforeRealLevelRender();
				pixelscale$syncSkyRenderTarget(mainRenderTarget);
				if (pixelscale$auxTargetsScaled) {
					pixelscale$syncAuxTargets(nativeW, nativeH);
					pixelscale$auxTargetsScaled = false;
				}
			}
			case PASSTHROUGH -> {
				pixelscale$syncSkyRenderTarget(mainRenderTarget);
				if (pixelscale$auxTargetsScaled) {
					pixelscale$syncAuxTargets(nativeW, nativeH);
					pixelscale$auxTargetsScaled = false;
				}
			}
		}
	}

	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void pixelscale$captureCamera(DeltaTracker deltaTracker, CallbackInfo ci) {
		pixelscale$camProjJittered = false;
		if (pixelscale$renderedRealWorld && gameRenderState.levelRenderState != null) {
			CameraRenderState cam = gameRenderState.levelRenderState.cameraRenderState;
			if (cam != null) {
				PixelScaleEngine engine = PixelScaleEngine.get();
				Vec3 pos = cam.pos != null ? cam.pos : Vec3.ZERO;
				engine.captureCameraState(pos.x, pos.y, pos.z, cam.projectionMatrix, cam.viewRotationMatrix);
				if (cam.projectionMatrix != null && engine.isProjectionJitterArmed()) {
					pixelscale$savedCamProj.set(cam.projectionMatrix);
					engine.applyProjectionJitter(cam.projectionMatrix);
					pixelscale$camProjJittered = true;
				}
			}
		}
	}

	@Inject(
		method = "renderLevel",
		at = @At(
			value = "INVOKE",
			target = "Lcom/mojang/blaze3d/systems/CommandEncoder;clearDepthTexture(Lcom/mojang/blaze3d/textures/GpuTexture;D)V"
		)
	)
	private void pixelscale$captureWorldDepthBeforeHandClear(CallbackInfo ci) {
		if (pixelscale$renderedRealWorld && PixelScaleEngine.get().isFrameGenActiveForTelemetry()) {
			PixelScaleEngine.get().captureWorldDepth(mainRenderTarget, true);
		}
	}

	@Inject(method = "renderLevel", at = @At("RETURN"))
	private void pixelscale$captureWorldDepthFallback(CallbackInfo ci) {
		if (pixelscale$camProjJittered && gameRenderState.levelRenderState != null) {
			CameraRenderState cam = gameRenderState.levelRenderState.cameraRenderState;
			if (cam != null && cam.projectionMatrix != null) {
				cam.projectionMatrix.set(pixelscale$savedCamProj);
			}
			pixelscale$camProjJittered = false;
		}
		PixelScaleEngine engine = PixelScaleEngine.get();
		if (pixelscale$renderedRealWorld && engine.isFrameGenActiveForTelemetry()) {
			if (engine.hasCapturedDepthThisFrame()) {
				engine.capturePostHandDepth(mainRenderTarget);
			} else {
				engine.captureWorldDepth(mainRenderTarget, false);
			}
		}
	}

	@ModifyVariable(
		method = "render",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/fog/FogRenderer;endFrame()V",
			shift = At.Shift.AFTER
		),
		argsOnly = true
	)
	private boolean pixelscale$restoreRenderLevelForGui(boolean renderLevel) {
		return pixelscale$inputRenderLevel;
	}

	@Inject(
		method = "render",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/fog/FogRenderer;endFrame()V",
			shift = At.Shift.AFTER
		)
	)
	private void pixelscale$afterWorldBeforeGui(CallbackInfo ci) {
		pixelscale$restoreNativeGlobalsIfScaled();
		PixelScaleEngine engine = PixelScaleEngine.get();
		if (pixelscale$nativeMainTarget != null) {
			RenderTarget worldTarget = mainRenderTarget;
			mainRenderTarget = pixelscale$nativeMainTarget;
			pixelscale$nativeMainTarget = null;
			pixelscale$syncSkyRenderTarget(mainRenderTarget);
			if (pixelscale$renderedRealWorld) {
				engine.onRealWorldRendered(worldTarget, mainRenderTarget);
			}
		} else if (pixelscale$suppressedWorldRender) {
			pixelscale$suppressedWorldRender = false;
			engine.presentHeldRealFrame(mainRenderTarget);
		} else if (pixelscale$renderedRealWorld) {
			engine.onRealWorldRendered(mainRenderTarget, mainRenderTarget);
		}
		pixelscale$renderedRealWorld = false;
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void pixelscale$safetyRestore(CallbackInfo ci) {
		pixelscale$restoreNativeGlobalsIfScaled();
		if (pixelscale$nativeMainTarget != null) {
			mainRenderTarget = pixelscale$nativeMainTarget;
			pixelscale$nativeMainTarget = null;
		}
		pixelscale$syncSkyRenderTarget(mainRenderTarget);
		pixelscale$suppressedWorldRender = false;
		pixelscale$renderedRealWorld = false;
		PixelScaleEngine.get().onRenderFrameSafetyCleanup();
	}

	@Inject(method = "resize", at = @At("HEAD"))
	private void pixelscale$onResize(int width, int height, CallbackInfo ci) {
		pixelscale$windowSizeScaled = false;
		pixelscale$scaledGlobalsActive = false;
		pixelscale$auxTargetsScaled = false;
		pixelscale$hasPlanFromExtract = false;
		if (pixelscale$nativeMainTarget != null) {
			mainRenderTarget = pixelscale$nativeMainTarget;
			pixelscale$nativeMainTarget = null;
		}
		pixelscale$syncSkyRenderTarget(mainRenderTarget);
		PixelScaleEngine.get().onWindowResized();
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void pixelscale$onClose(CallbackInfo ci) {
		pixelscale$syncSkyRenderTarget(mainRenderTarget);
		PixelScaleEngine.get().close();
	}

	@Unique
	private void pixelscale$syncSkyRenderTarget(RenderTarget target) {
		if (target == null || minecraft.levelRenderer == null) {
			return;
		}
		SkyRenderer sky = minecraft.levelRenderer.skyRenderer();
		if (sky instanceof SkyRendererAccessor accessor && accessor.pixelscale$getRenderTarget() != target) {
			accessor.pixelscale$setRenderTarget(target);
		}
	}

	@Unique
	private void pixelscale$restoreWindowSizeIfScaled() {
		if (pixelscale$windowSizeScaled) {
			pixelscale$windowSizeScaled = false;
			if (pixelscale$savedWindowW > 0 && pixelscale$savedWindowH > 0) {
				gameRenderState.windowRenderState.width = pixelscale$savedWindowW;
				gameRenderState.windowRenderState.height = pixelscale$savedWindowH;
				minecraft.getWindow().setWidth(pixelscale$savedWindowW);
				minecraft.getWindow().setHeight(pixelscale$savedWindowH);
			}
		}
	}

	@Unique
	private void pixelscale$restoreNativeGlobalsIfScaled() {
		pixelscale$restoreWindowSizeIfScaled();
		if (!pixelscale$scaledGlobalsActive) {
			return;
		}
		pixelscale$scaledGlobalsActive = false;
		pixelscale$updateGlobalSettings(
			gameRenderState.windowRenderState.width,
			gameRenderState.windowRenderState.height,
			pixelscale$inputRenderLevel && minecraft.level != null
		);
	}

	@Unique
	private void pixelscale$updateGlobalSettings(int width, int height, boolean levelActive) {
		if (width <= 0 || height <= 0 || !((Object) this instanceof GameRendererAccessor accessor)) {
			return;
		}
		GlobalSettingsUniform uniform = accessor.pixelscale$getGlobalSettingsUniform();
		if (uniform == null) {
			return;
		}
		LevelRenderState levelState = gameRenderState.levelRenderState;
		Vec3 camPos = (levelState != null && levelState.cameraRenderState != null && levelState.cameraRenderState.pos != null)
			? levelState.cameraRenderState.pos
			: Vec3.ZERO;
		uniform.update(
			width,
			height,
			gameRenderState.optionsRenderState.glintStrength,
			(levelActive && minecraft.level != null) ? minecraft.level.getGameTime() : 0L,
			(levelActive && pixelscale$lastDeltaTracker != null) ? pixelscale$lastDeltaTracker : DeltaTracker.ZERO,
			gameRenderState.optionsRenderState.menuBackgroundBlurriness,
			camPos,
			gameRenderState.optionsRenderState.textureFiltering == TextureFilteringMethod.RGSS
		);
	}

	@Unique
	private void pixelscale$syncAuxTargets(int w, int h) {
		if (w <= 0 || h <= 0) {
			return;
		}
		if (minecraft.levelRenderer instanceof LevelRendererAccessor accessor) {
			RenderTarget outline = accessor.pixelscale$getEntityOutlineTarget();
			if (outline != null && (outline.width != w || outline.height != h)) {
				outline.resize(w, h);
			}
		}
	}
}
