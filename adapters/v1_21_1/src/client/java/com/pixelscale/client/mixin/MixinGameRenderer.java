package com.pixelscale.client.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.pixelscale.client.render.PixelScaleEngine;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

@Mixin(GameRenderer.class)
public abstract class MixinGameRenderer {
	@Shadow @Final private Minecraft minecraft;
	@Shadow @Final private Camera mainCamera;

	@Shadow protected abstract double getFov(Camera camera, float partialTick, boolean useFovSetting);
	@Shadow public abstract Matrix4f getProjectionMatrix(double fov);

	@Unique private RenderTarget pixelscale$nativeMainTarget;
	@Unique private PixelScaleEngine.FramePlan pixelscale$plan = PixelScaleEngine.FramePlan.PASSTHROUGH;
	@Unique private boolean pixelscale$inputRenderLevel;
	@Unique private boolean pixelscale$suppressedWorldRender;
	@Unique private boolean pixelscale$renderedRealWorld;
	@Unique private boolean pixelscale$auxTargetsScaled;
	@Unique private boolean pixelscale$windowSizeScaled;
	@Unique private int pixelscale$savedWindowW;
	@Unique private int pixelscale$savedWindowH;

	@Inject(method = "render", at = @At("HEAD"), order = 500)
	private void pixelscale$captureRenderHead(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
		pixelscale$restoreWindowSizeIfScaled();
		pixelscale$nativeMainTarget = null;
		pixelscale$suppressedWorldRender = false;
		pixelscale$renderedRealWorld = false;
		pixelscale$inputRenderLevel = renderLevel;

		int nativeW = minecraft.getWindow().getWidth();
		int nativeH = minecraft.getWindow().getHeight();
		boolean shouldRenderLevel = renderLevel && minecraft.isGameLoadFinished() && minecraft.level != null;
		pixelscale$plan = PixelScaleEngine.get().beginFrame(
			shouldRenderLevel,
			minecraft.level,
			minecraft.getMainRenderTarget(),
			nativeW,
			nativeH
		);
		if (!shouldRenderLevel && pixelscale$auxTargetsScaled) {
			pixelscale$syncAuxTargets(nativeW, nativeH);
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
			target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel(Lnet/minecraft/client/DeltaTracker;)V"
		)
	)
	private void pixelscale$beforeWorldRender(CallbackInfo ci) {
		int nativeW = minecraft.getWindow().getWidth();
		int nativeH = minecraft.getWindow().getHeight();
		PixelScaleEngine engine = PixelScaleEngine.get();

		if (pixelscale$plan == PixelScaleEngine.FramePlan.REAL_WORLD_SCALED) {
			pixelscale$renderedRealWorld = true;
			engine.onBeforeRealLevelRender();
			TextureTarget scaled = (TextureTarget) engine.getOrCreateScaledWorldTarget(nativeW, nativeH);
			pixelscale$syncAuxTargets(scaled.width, scaled.height);
			pixelscale$auxTargetsScaled = true;
			pixelscale$savedWindowW = nativeW;
			pixelscale$savedWindowH = nativeH;
			minecraft.getWindow().setWidth(scaled.width);
			minecraft.getWindow().setHeight(scaled.height);
			pixelscale$windowSizeScaled = true;
			pixelscale$nativeMainTarget = minecraft.getMainRenderTarget();
			((MinecraftAccessor) minecraft).pixelscale$setMainRenderTarget(scaled);
			scaled.clear(Minecraft.ON_OSX);
			scaled.bindWrite(true);
		} else if (pixelscale$plan == PixelScaleEngine.FramePlan.REAL_WORLD_NATIVE) {
			pixelscale$renderedRealWorld = true;
			engine.onBeforeRealLevelRender();
			if (pixelscale$auxTargetsScaled) {
				pixelscale$syncAuxTargets(nativeW, nativeH);
				pixelscale$auxTargetsScaled = false;
				minecraft.getMainRenderTarget().bindWrite(true);
			}
		} else if (pixelscale$plan == PixelScaleEngine.FramePlan.PASSTHROUGH && pixelscale$auxTargetsScaled) {
			pixelscale$syncAuxTargets(nativeW, nativeH);
			pixelscale$auxTargetsScaled = false;
			minecraft.getMainRenderTarget().bindWrite(true);
		}
	}

	@Redirect(
		method = "render",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/LevelRenderer;doEntityOutline()V"
		)
	)
	private void pixelscale$doEntityOutlineScaled(LevelRenderer levelRenderer) {
		if (pixelscale$nativeMainTarget != null) {
			RenderTarget worldTarget = minecraft.getMainRenderTarget();
			RenderTarget outlineTarget = (levelRenderer != null) ? levelRenderer.entityTarget() : null;
			if (worldTarget != null
				&& outlineTarget != null
				&& minecraft.player != null
				&& !((GameRenderer) (Object) this).isPanoramicMode()) {
				RenderSystem.enableBlend();
				RenderSystem.blendFuncSeparate(
					GlStateManager.SourceFactor.SRC_ALPHA,
					GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
					GlStateManager.SourceFactor.ZERO,
					GlStateManager.DestFactor.ONE
				);
				outlineTarget.blitToScreen(worldTarget.width, worldTarget.height, false);
				RenderSystem.disableBlend();
				RenderSystem.defaultBlendFunc();
			}
		} else if (levelRenderer != null) {
			levelRenderer.doEntityOutline();
		}
	}

	@Inject(method = "getProjectionMatrix", at = @At("RETURN"))
	private void pixelscale$jitterProjectionMatrix(double fov, CallbackInfoReturnable<Matrix4f> cir) {
		PixelScaleEngine.get().applyProjectionJitter(cir.getReturnValue());
	}

	@Inject(
		method = "renderLevel",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/Camera;setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V",
			shift = At.Shift.AFTER
		)
	)
	private void pixelscale$captureCamera(DeltaTracker deltaTracker, CallbackInfo ci) {
		if (pixelscale$renderedRealWorld && mainCamera != null) {
			PixelScaleEngine engine = PixelScaleEngine.get();
			float pt = deltaTracker.getGameTimeDeltaPartialTick(true);
			Vec3 pos = mainCamera.getPosition();
			engine.beginUnjitteredProjectionQuery();
			Matrix4f proj;
			try {
				proj = getProjectionMatrix(getFov(mainCamera, pt, true));
			} finally {
				engine.endUnjitteredProjectionQuery();
			}
			Matrix4f viewRot = new Matrix4f().rotation(mainCamera.rotation().conjugate(new Quaternionf()));
			engine.captureCameraState(pos.x, pos.y, pos.z, proj, viewRot);
		}
	}

	@Inject(
		method = "renderLevel",
		at = @At(
			value = "INVOKE",
			target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(IZ)V"
		)
	)
	private void pixelscale$captureWorldDepthBeforeHandClear(CallbackInfo ci) {
		if (pixelscale$renderedRealWorld && PixelScaleEngine.get().isFrameGenActiveForTelemetry()) {
			PixelScaleEngine.get().captureWorldDepth(minecraft.getMainRenderTarget(), true);
		}
	}

	@Inject(method = "renderLevel", at = @At("RETURN"))
	private void pixelscale$captureWorldDepthFallback(CallbackInfo ci) {
		PixelScaleEngine engine = PixelScaleEngine.get();
		if (pixelscale$renderedRealWorld && engine.isFrameGenActiveForTelemetry()) {
			if (engine.hasCapturedDepthThisFrame()) {
				engine.capturePostHandDepth(minecraft.getMainRenderTarget());
			} else {
				engine.captureWorldDepth(minecraft.getMainRenderTarget(), false);
			}
		}
	}

	@ModifyVariable(
		method = "render",
		at = @At(
			value = "INVOKE",
			target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(IZ)V",
			ordinal = 0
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
			target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(IZ)V",
			ordinal = 0
		)
	)
	private void pixelscale$afterWorldBeforeGui(CallbackInfo ci) {
		pixelscale$restoreWindowSizeIfScaled();
		PixelScaleEngine engine = PixelScaleEngine.get();
		if (pixelscale$nativeMainTarget != null) {
			RenderTarget worldTarget = minecraft.getMainRenderTarget();
			((MinecraftAccessor) minecraft).pixelscale$setMainRenderTarget(pixelscale$nativeMainTarget);
			pixelscale$nativeMainTarget = null;
			if (pixelscale$renderedRealWorld) {
				engine.onRealWorldRendered(worldTarget, minecraft.getMainRenderTarget());
			}
			minecraft.getMainRenderTarget().bindWrite(true);
		} else if (pixelscale$suppressedWorldRender) {
			pixelscale$suppressedWorldRender = false;
			engine.presentHeldRealFrame(minecraft.getMainRenderTarget());
			minecraft.getMainRenderTarget().bindWrite(true);
		} else if (pixelscale$renderedRealWorld) {
			engine.onRealWorldRendered(minecraft.getMainRenderTarget(), minecraft.getMainRenderTarget());
			minecraft.getMainRenderTarget().bindWrite(true);
		}
		pixelscale$renderedRealWorld = false;
	}

	@Inject(method = "render", at = @At("RETURN"))
	private void pixelscale$safetyRestore(CallbackInfo ci) {
		pixelscale$restoreWindowSizeIfScaled();
		if (pixelscale$nativeMainTarget != null) {
			((MinecraftAccessor) minecraft).pixelscale$setMainRenderTarget(pixelscale$nativeMainTarget);
			pixelscale$nativeMainTarget = null;
		}
		pixelscale$suppressedWorldRender = false;
		pixelscale$renderedRealWorld = false;
		PixelScaleEngine.get().onRenderFrameSafetyCleanup();
	}

	@Inject(method = "resize", at = @At("HEAD"))
	private void pixelscale$onResize(int width, int height, CallbackInfo ci) {
		pixelscale$windowSizeScaled = false;
		pixelscale$auxTargetsScaled = false;
		if (pixelscale$nativeMainTarget != null) {
			((MinecraftAccessor) minecraft).pixelscale$setMainRenderTarget(pixelscale$nativeMainTarget);
			pixelscale$nativeMainTarget = null;
		}
		PixelScaleEngine.get().onWindowResized();
	}

	@Unique
	private void pixelscale$restoreWindowSizeIfScaled() {
		if (pixelscale$windowSizeScaled) {
			pixelscale$windowSizeScaled = false;
			if (pixelscale$savedWindowW > 0 && pixelscale$savedWindowH > 0) {
				minecraft.getWindow().setWidth(pixelscale$savedWindowW);
				minecraft.getWindow().setHeight(pixelscale$savedWindowH);
			}
		}
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void pixelscale$onClose(CallbackInfo ci) {
		PixelScaleEngine.get().close();
	}

	@Unique private static Field[] pixelscale$levelPostChainFields;
	@Unique private static Field pixelscale$postChainScreenTargetField;
	@Unique private static boolean pixelscale$postChainFieldsResolved;

	@Unique
	private void pixelscale$syncAuxTargets(int w, int h) {
		if (w <= 0 || h <= 0 || minecraft.levelRenderer == null) {
			return;
		}
		LevelRenderer lr = minecraft.levelRenderer;
		RenderTarget entityTarget = lr.entityTarget();
		RenderTarget translucentTarget = lr.getTranslucentTarget();
		boolean needChainResize = (entityTarget != null && (entityTarget.width != w || entityTarget.height != h))
			|| (translucentTarget != null && (translucentTarget.width != w || translucentTarget.height != h));
		if (needChainResize) {
			pixelscale$resizeLevelPostChains(lr, w, h);
		}
		pixelscale$resizeAuxTarget(lr.entityTarget(), w, h);
		pixelscale$resizeAuxTarget(lr.getTranslucentTarget(), w, h);
		pixelscale$resizeAuxTarget(lr.getItemEntityTarget(), w, h);
		pixelscale$resizeAuxTarget(lr.getParticlesTarget(), w, h);
		pixelscale$resizeAuxTarget(lr.getWeatherTarget(), w, h);
		pixelscale$resizeAuxTarget(lr.getCloudsTarget(), w, h);
		pixelscale$syncEstrogenTargets(w, h);
	}

	@Unique private static Field[] pixelscale$estrogenTargetFields;
	@Unique private static Field[] pixelscale$estrogenChainFields;
	@Unique private static boolean pixelscale$estrogenFieldsResolved;

	@Unique
	private static void pixelscale$syncEstrogenTargets(int w, int h) {
		if (!pixelscale$estrogenFieldsResolved) {
			pixelscale$estrogenFieldsResolved = true;
			try {
				Class<?> cls = Class.forName("dev.mayaqq.estrogen.client.content.EstrogenRenderer");
				List<Field> targets = new ArrayList<>(2);
				List<Field> chains = new ArrayList<>(2);
				for (Field f : cls.getDeclaredFields()) {
					if ((f.getModifiers() & java.lang.reflect.Modifier.STATIC) == 0) {
						continue;
					}
					if (RenderTarget.class.isAssignableFrom(f.getType())) {
						f.setAccessible(true);
						targets.add(f);
					} else if (PostChain.class.isAssignableFrom(f.getType())) {
						f.setAccessible(true);
						chains.add(f);
					}
				}
				pixelscale$estrogenTargetFields = targets.toArray(new Field[0]);
				pixelscale$estrogenChainFields = chains.toArray(new Field[0]);
			} catch (Throwable ignored) {
				pixelscale$estrogenTargetFields = new Field[0];
				pixelscale$estrogenChainFields = new Field[0];
			}
		}
		boolean anyChanged = false;
		if (pixelscale$estrogenTargetFields != null) {
			for (Field f : pixelscale$estrogenTargetFields) {
				try {
					RenderTarget rt = (RenderTarget) f.get(null);
					if (rt != null && (rt.width != w || rt.height != h)) {
						anyChanged = true;
						pixelscale$resizeAuxTarget(rt, w, h);
					}
				} catch (Throwable ignored) {
				}
			}
		}
		if (anyChanged && pixelscale$estrogenChainFields != null) {
			for (Field f : pixelscale$estrogenChainFields) {
				try {
					PostChain chain = (PostChain) f.get(null);
					if (chain != null) {
						pixelscale$resizePostChainWithOrtho(chain, w, h);
					}
				} catch (Throwable ignored) {
				}
			}
		}
	}

	@Unique
	private static void pixelscale$resizeLevelPostChains(LevelRenderer lr, int w, int h) {
		if (!pixelscale$postChainFieldsResolved) {
			pixelscale$postChainFieldsResolved = true;
			try {
				List<Field> chains = new ArrayList<>(2);
				for (Field f : LevelRenderer.class.getDeclaredFields()) {
					if (f.getType() == PostChain.class) {
						f.setAccessible(true);
						chains.add(f);
					}
				}
				pixelscale$levelPostChainFields = chains.toArray(new Field[0]);
				for (Field f : PostChain.class.getDeclaredFields()) {
					if (f.getType() == RenderTarget.class) {
						f.setAccessible(true);
						pixelscale$postChainScreenTargetField = f;
						break;
					}
				}
			} catch (Throwable ignored) {
				pixelscale$levelPostChainFields = new Field[0];
			}
		}
		if (pixelscale$levelPostChainFields == null) {
			return;
		}
		for (Field f : pixelscale$levelPostChainFields) {
			try {
				PostChain chain = (PostChain) f.get(lr);
				if (chain != null) {
					pixelscale$resizePostChainWithOrtho(chain, w, h);
				}
			} catch (Throwable ignored) {
			}
		}
	}

	@Unique
	private static void pixelscale$resizePostChainWithOrtho(PostChain chain, int w, int h) {
		RenderTarget screenTarget = null;
		if (pixelscale$postChainScreenTargetField != null) {
			try {
				screenTarget = (RenderTarget) pixelscale$postChainScreenTargetField.get(chain);
			} catch (Throwable ignored) {
			}
		}
		if (screenTarget != null) {
			int savedW = screenTarget.width;
			int savedH = screenTarget.height;
			int savedViewW = screenTarget.viewWidth;
			int savedViewH = screenTarget.viewHeight;
			try {
				screenTarget.width = w;
				screenTarget.height = h;
				screenTarget.viewWidth = w;
				screenTarget.viewHeight = h;
				chain.resize(w, h);
			} finally {
				screenTarget.width = savedW;
				screenTarget.height = savedH;
				screenTarget.viewWidth = savedViewW;
				screenTarget.viewHeight = savedViewH;
			}
		} else {
			chain.resize(w, h);
		}
	}

	@Unique
	private static void pixelscale$resizeAuxTarget(RenderTarget target, int w, int h) {
		if (target != null && (target.width != w || target.height != h)) {
			target.resize(w, h, Minecraft.ON_OSX);
		}
	}
}
