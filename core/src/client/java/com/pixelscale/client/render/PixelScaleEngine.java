package com.pixelscale.client.render;

import com.pixelscale.client.PixelScaleLog;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.gl.GlDepthTarget2D;
import com.pixelscale.client.gl.GlShaderProgram;
import com.pixelscale.client.gl.GlStateGuard;
import com.pixelscale.client.gl.GlTarget2D;
import com.pixelscale.client.gl.MobileGlCompat;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/**
 * Core OpenGL Frame Generation (Depth + Camera Reprojection + Coarse-to-Fine Optical Flow)
 * and AMD FidelityFX FSR 1.0 (EASU + RCAS) pipeline compatible with Iris Shaders.
 */
public final class PixelScaleEngine implements AutoCloseable {
	public enum FramePlan {
		PASSTHROUGH,
		REAL_WORLD_NATIVE,
		REAL_WORLD_SCALED,
		PRESENT_HELD_REAL_FRAME
	}

	private static final PixelScaleEngine INSTANCE = new PixelScaleEngine();

	private PixelScalePlatform platform;
	private PixelScaleGpuBackend activeCustomBackend;
	private final PixelScaleGpuBackend.FrameInputs backendInputs = new PixelScaleGpuBackend.FrameInputs();
	private final PixelScaleGpuBackend.RealFrameOutcome backendOutcome = new PixelScaleGpuBackend.RealFrameOutcome();

	private static final int MAX_CONSECUTIVE_FAILURES = 3;
	private static final int MAX_AUTO_RECOVERIES = 2;

	private boolean initialized;
	private boolean glFailed;
	private boolean glFatalInitFailed;
	private boolean float16FlowSupported = true;
	private int consecutiveFailures;
	private int autoRecoveryCount;
	private boolean userDisabledAfterFailure;
	private boolean nonGlBackendDetected;

	private int emptyVao;
	private int fullscreenVbo;
	private int scratchReadFbo;
	private int scratchDepthReadFbo;
	private int scratchDrawFbo;
	private int clampNearestSampler;
	private int clampLinearSampler;

	private GlShaderProgram fsrEasu;
	private GlShaderProgram fsrTemporal;
	private GlShaderProgram xessTemporal;
	private GlShaderProgram fsrRcas;
	private GlShaderProgram flowDownsample;
	private GlShaderProgram flowEst;
	private GlShaderProgram flowSmooth;
	private GlShaderProgram flowInterpolate;
	private GlShaderProgram motionBlurProgram;
	private GlTarget2D motionBlurTarget;
	private int cachedMaxTextureSize = 4096;
	private long lastEcoFrameNs;
	private long realFrameFence;
	private boolean realFrameFenceUnsupported;
	private static final long REAL_FRAME_FENCE_TIMEOUT_NS = 50_000_000L;
	private static final long PACING_SPIN_MARGIN_NS = 1_500_000L;

	private Object scaledWorldTarget;

	private GlTarget2D prevColor;
	private GlTarget2D currColor;
	private GlTarget2D midColor;
	private GlDepthTarget2D currDepth;
	private int currIrisDepthTexId;
	private int cachedMobileDepthFormat;
	private boolean hasCapturedDepthThisFrame;

	private GlTarget2D prevPyr1;
	private GlTarget2D prevPyr2;
	private GlTarget2D currPyr1;
	private GlTarget2D currPyr2;

	private GlTarget2D flowLevel2;
	private GlTarget2D flowLevel1;
	private GlTarget2D backFlowLevel2;
	private GlTarget2D flowSmoothed;

	private GlTarget2D fsrIntermediate;
	private GlTarget2D fsrHistoryPrev;
	private GlTarget2D fsrHistoryCurr;
	private GlTarget2D splitRawNativeBackup;
	private boolean fsrHistoryValid;
	private boolean hasValidFlowThisCycle;
	private boolean hasValidBackFlowThisCycle;
	private boolean staticSceneThisCycle;
	private boolean depthClearedBeforeHand;

	private int lastWorldWidth;
	private int lastWorldHeight;
	private int lastNativeWidth;
	private int lastNativeHeight;

	private int allocWorldWidth;
	private int allocWorldHeight;
	private int allocNativeWidth;
	private int allocNativeHeight;

	private int lastBeginNativeWidth;
	private int lastBeginNativeHeight;
	private float lastBeginScale = -1.0f;
	private PixelScaleConfig.UpscaleMode lastBeginUpscaleMode = PixelScaleConfig.UpscaleMode.OFF;

	private boolean historyValid;
	private boolean fgHistoryValid;
	private boolean historySwappedForNextReal;
	private int activeFgMultiplier = 1;
	private int totalHeldSteps;
	private int currentHeldStep;
	private long lastRealRenderNs;
	private long currentRealBeginNs;
	private float smoothedRealWorkMs = 6.0f;
	private float smoothedRealCycleMs = 16.0f;
	private float smoothedPassMs;
	private boolean passTimeValid;
	private String lastLoggedBackend;
	private int lastLoggedWorldW;
	private int lastLoggedWorldH;
	private int lastLoggedNativeW;
	private int lastLoggedNativeH;
	private int lastLoggedFgMult;
	private PixelScaleConfig.UpscaleMode lastLoggedUpscaleMode;
	private boolean wasActiveLastFrame;
	private long lastRefreshQueryNs;
	private int cachedRefreshRateHz = 60;
	private Object lastLevel;

	private boolean hasCameraState;
	private double prevCamX;
	private double prevCamY;
	private double prevCamZ;
	private double currCamX;
	private double currCamY;
	private double currCamZ;
	private long prevCamTimeNs;
	private long currCamTimeNs;
	private int stationaryRealFrames;

	private final Matrix4f prevProj = new Matrix4f();
	private final Matrix4f prevViewRot = new Matrix4f();
	private final Matrix4f prevInvProj = new Matrix4f();
	private final Matrix4f prevInvViewRot = new Matrix4f();
	private final Matrix4f currProj = new Matrix4f();
	private final Matrix4f currViewRot = new Matrix4f();
	private final Matrix4f currInvProj = new Matrix4f();
	private final Matrix4f currInvViewRot = new Matrix4f();
	private final Matrix4f irisProjScratch = new Matrix4f();

	private final float[] matScratch = new float[16];

	private int realFrameCounter;
	private int totalFrameCounter;
	private long lastMetricsResetNs = System.nanoTime();
	private int measuredRealFps;
	private int measuredTotalFps;
	private int measuredOnePercentLowFps;
	private final float[] presentedIntervalRingMs = new float[128];
	private int presentedIntervalRingWriteIdx;
	private int presentedIntervalRingCount;
	private long lastPresentedFrameNs;
	private float smoothedPresentedFrameMs;
	private float dynamicRenderScale = 0.77f;
	private int dynamicScaleEvalCounter;
	private int jitterPhase;
	private float currentJitterPxX;
	private float currentJitterPxY;
	private boolean glFailureNotified;
	private boolean mobileGlHintNotified;
	private boolean irisShaderActiveCached;

	// v1.2.0: asynchronous GPU timer queries (GL_TIMESTAMP preferred, GL_TIME_ELAPSED fallback)
	private static final int GPU_QUERY_RING = 4;
	private final int[] gpuQueries = new int[GPU_QUERY_RING];
	private final int[] gpuEndQueries = new int[GPU_QUERY_RING];
	private final boolean[] gpuQueryPending = new boolean[GPU_QUERY_RING];
	private int gpuQueryWriteIdx;
	private int gpuQueryActiveSlot = -1;
	private boolean gpuUseTimestamps;
	private boolean gpuTimerUnsupported;
	private boolean gpuTimerChecked;
	private float smoothedGpuWorkMs;
	private boolean gpuTimeValid;
	private long lastGpuSampleNs;

	// v1.2.0: real sub-pixel projection jitter
	private FramePlan lastPlan = FramePlan.PASSTHROUGH;
	private boolean projectionJitterArmed;
	private boolean projectionJitterAppliedThisFrame;
	private boolean jitterUsedForCurrentFrame;
	private int jitterSuppressDepth;
	private float armedJitterNdcX;
	private float armedJitterNdcY;
	private float currRealJitterUvX;
	private float currRealJitterUvY;
	private float prevRealJitterUvX;
	private float prevRealJitterUvY;

	// v1.2.0: negative mip LOD bias on the block atlas & sampler
	private int mipBiasAppliedTexId;
	private int mipBiasAppliedSamplerId;

	// v1.2.0: pixel-accurate first-person hand mask (pre-hand vs post-hand depth)
	private GlShaderProgram handMaskProgram;
	private GlDepthTarget2D postHandDepth;
	private GlTarget2D handMaskStaging;
	private GlTarget2D handMaskCurr;
	private GlTarget2D handMaskPrev;
	private boolean handMaskStagingValid;
	private boolean handMaskCurrValid;
	private boolean handMaskPrevValid;
	private boolean handMaskUnavailable;
	private final int[] irisHandDepthIds = new int[2];
	private boolean irisOpenGlHandMaskLogged;

	private PixelScaleEngine() {
	}

	public static PixelScaleEngine get() {
		return INSTANCE;
	}

	public void setPlatform(PixelScalePlatform platform) {
		this.platform = platform;
	}

	public void onRenderFrameSafetyCleanup() {
		projectionJitterArmed = false;
		resetBlockAtlasMipBias();
	}

	public void onWindowResized() {
		invalidateHistory();
		if (glFailed && !glFatalInitFailed && autoRecoveryCount < MAX_AUTO_RECOVERIES) {
			autoRecoveryCount++;
			attemptRecovery("window resize");
		}
	}

	private void attemptRecovery(String reason) {
		PixelScaleGpuBackend customBackend = (platform != null) ? platform.getGpuBackend() : null;
		if (customBackend != null && customBackend.hasFailed() && !customBackend.tryRecover()) {
			return;
		}
		glFailed = false;
		glFailureNotified = false;
		mobileGlHintNotified = false;
		consecutiveFailures = 0;
		invalidateHistory();
		PixelScaleLog.LOGGER.info("PixelScale attempting pipeline recovery after {}.", reason);
	}

	private void handleTransientGlFailure(String stage, Throwable t) {
		consecutiveFailures++;
		invalidateHistory();
		if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
			glFailed = true;
			PixelScaleLog.LOGGER.error("PixelScale OpenGL {} failed {} times; falling back to passthrough.", stage, consecutiveFailures, t);
			close();
		} else {
			PixelScaleLog.LOGGER.warn("PixelScale transient OpenGL error during {} ({}/{}); retrying next frame.", stage, consecutiveFailures, MAX_CONSECUTIVE_FAILURES, t);
		}
	}

	public FramePlan beginFrame(boolean shouldRenderLevel, Object currentLevel, Object nativeMainTarget, int nativeW, int nativeH) {
		com.pixelscale.client.diagnostics.PixelScaleBenchmarkController.onRenderFrameStatic(System.nanoTime());
		// Defensive cleanup in case a previous frame aborted between world render begin/end hooks
		projectionJitterArmed = false;
		resetBlockAtlasMipBias();
		endGpuTimer(true);
		FramePlan plan = beginFrameInternal(shouldRenderLevel, currentLevel, nativeMainTarget, nativeW, nativeH);
		lastPlan = plan;
		return plan;
	}

	private FramePlan beginFrameInternal(boolean shouldRenderLevel, Object currentLevel, Object nativeMainTarget, int nativeW, int nativeH) {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		if (!cfg.enabled) {
			if (glFailed && !glFatalInitFailed) {
				userDisabledAfterFailure = true;
			}
			if (wasActiveLastFrame || hasAllocatedGpuTargets()) {
				releaseTransientGpuResources();
				IrisCompatBridge.resetTimingState();
				if (platform != null && nativeMainTarget != null && isTargetSupported(nativeMainTarget)) {
					IrisCompatBridge.syncActiveWorldTarget(
						nativeMainTarget,
						platform.getTargetResourceKey(nativeMainTarget, true),
						platform.getTargetResourceKey(nativeMainTarget, false)
					);
				}
				wasActiveLastFrame = false;
				measuredRealFps = 0;
				measuredTotalFps = 0;
				measuredOnePercentLowFps = 0;
				presentedIntervalRingCount = 0;
				presentedIntervalRingWriteIdx = 0;
				lastPresentedFrameNs = 0L;
				smoothedPresentedFrameMs = 0.0f;
				realFrameCounter = 0;
				totalFrameCounter = 0;
				irisShaderActiveCached = false;
				smoothedPassMs = 0.0f;
				passTimeValid = false;
				lastLoggedBackend = null;
				lastEcoFrameNs = 0L;
			}
			totalHeldSteps = 0;
			currentHeldStep = 0;
			return FramePlan.PASSTHROUGH;
		}

		if (glFailed && userDisabledAfterFailure && !glFatalInitFailed) {
			userDisabledAfterFailure = false;
			attemptRecovery("user re-enable");
		}

		if (platform == null || glFailed || !shouldRenderLevel || nativeW <= 0 || nativeH <= 0) {
			totalHeldSteps = 0;
			currentHeldStep = 0;
			// No Iris targets to restore before the first world frame.
			if (!shouldRenderLevel && wasActiveLastFrame) {
				invalidateHistory();
				IrisCompatBridge.resetTimingState();
				IrisCompatBridge.invalidateWorldTargetSync();
				if (platform != null && nativeMainTarget != null && isTargetSupported(nativeMainTarget)) {
					IrisCompatBridge.syncActiveWorldTarget(
						nativeMainTarget,
						platform.getTargetResourceKey(nativeMainTarget, true),
						platform.getTargetResourceKey(nativeMainTarget, false)
					);
				}
			}
			return FramePlan.PASSTHROUGH;
		}

		PixelScaleGpuBackend customBackend = platform.getGpuBackend();
		boolean useCustomBackend = !platform.isGlRenderTarget(nativeMainTarget)
			&& customBackend != null
			&& customBackend.supportsTarget(nativeMainTarget);
		if (!platform.isGlRenderTarget(nativeMainTarget) && !useCustomBackend) {
			activeCustomBackend = null;
			nonGlBackendDetected = true;
			totalHeldSteps = 0;
			currentHeldStep = 0;
			return FramePlan.PASSTHROUGH;
		}
		if (useCustomBackend && customBackend.hasFailed()) {
			glFailed = true;
			activeCustomBackend = null;
			totalHeldSteps = 0;
			currentHeldStep = 0;
			return FramePlan.PASSTHROUGH;
		}
		activeCustomBackend = useCustomBackend ? customBackend : null;
		nonGlBackendDetected = false;
		if (useCustomBackend) {
			int maxTex = customBackend.getMaxTextureSize();
			if (maxTex >= 2048) {
				cachedMaxTextureSize = maxTex;
			}
		}
		pollGpuTimerResults();

		long now = System.nanoTime();
		boolean enteringActive = !wasActiveLastFrame;
		if (enteringActive) {
			wasActiveLastFrame = true;
			lastMetricsResetNs = now;
			realFrameCounter = 0;
			totalFrameCounter = 0;
			measuredRealFps = 0;
			measuredTotalFps = 0;
			measuredOnePercentLowFps = 0;
			presentedIntervalRingCount = 0;
			presentedIntervalRingWriteIdx = 0;
			lastPresentedFrameNs = 0L;
			smoothedPresentedFrameMs = 0.0f;
			dynamicRenderScale = 0.77f;
			dynamicScaleEvalCounter = 0;
			smoothedRealWorkMs = 6.0f;
			smoothedRealCycleMs = 16.0f;
			smoothedPassMs = 0.0f;
			passTimeValid = false;
			lastLoggedBackend = null;
			lastEcoFrameNs = 0L;
			IrisCompatBridge.resetTimingState();
			invalidateHistory();
		}

		updateFpsCounters(now);
		IrisCompatBridge.ensureNonZeroTimerForUi(now);
		boolean irisNow = IrisCompatBridge.isShaderPackInUse();
		if (irisNow != irisShaderActiveCached) {
			irisShaderActiveCached = irisNow;
			if (!enteringActive) {
				clearTemporalHistory();
			}
		}

		releaseUnusedGpuResources(cfg);

		if (currentLevel != lastLevel) {
			lastLevel = currentLevel;
			IrisCompatBridge.resetTimingState();
			invalidateHistory();
		}

		if (historyValid && lastRealRenderNs > 0L && (now - lastRealRenderNs) > 1_500_000_000L) {
			invalidateHistory();
		}

		float currentScale = cfg.getEffectiveRenderScale();
		if (PixelScaleMath.shouldInvalidateHistory(lastBeginNativeWidth, lastBeginNativeHeight, lastBeginScale, nativeW, nativeH, currentScale)
			|| cfg.upscaleMode != lastBeginUpscaleMode) {
			invalidateHistory();
		}
		lastBeginNativeWidth = nativeW;
		lastBeginNativeHeight = nativeH;
		lastBeginScale = currentScale;
		lastBeginUpscaleMode = cfg.upscaleMode;

		if (SpatialGuiCompatBridge.isScreenInWorld()) {
			lastEcoFrameNs = 0L;
			totalFrameCounter++;
			recordPresentedFrameInterval(now);
			realFrameCounter++;
			currentJitterPxX = 0.0f;
			currentJitterPxY = 0.0f;
			hasCapturedDepthThisFrame = false;
			invalidateHistory();
			IrisCompatBridge.resetTimingState();
			IrisCompatBridge.syncActiveWorldTarget(
				nativeMainTarget,
				platform.getTargetResourceKey(nativeMainTarget, true),
				platform.getTargetResourceKey(nativeMainTarget, false)
			);
			return FramePlan.PASSTHROUGH;
		}

		int targetMult = resolveTargetMultiplier(cfg);
		boolean fgAllowed = targetMult >= 2;
		boolean hasFgBuffers = (activeCustomBackend != null)
			? activeCustomBackend.hasFrameGenHistory()
			: (prevColor != null && currColor != null);
		boolean canContinueCycle = currentHeldStep < totalHeldSteps && fgHistoryValid && hasFgBuffers;
		boolean isHeldFrame = canContinueCycle && (fgAllowed || cfg.isFrameGenActive());

		now = applyEcoDisplayPacing(cfg, isHeldFrame, now);
		totalFrameCounter++;
		recordPresentedFrameInterval(now);

		if (isHeldFrame) {
			currentHeldStep = fgAllowed ? (currentHeldStep + 1) : totalHeldSteps;
			IrisCompatBridge.onHeldFrameSkipped();
			return FramePlan.PRESENT_HELD_REAL_FRAME;
		}

		currentRealBeginNs = now;
		totalHeldSteps = 0;
		currentHeldStep = 0;
		realFrameCounter++;
		hasCapturedDepthThisFrame = false;

		if (cfg.upscaleQuality == PixelScaleConfig.UpscaleQuality.DYNAMIC) {
			dynamicScaleEvalCounter++;
			if (dynamicScaleEvalCounter >= 18) {
				dynamicScaleEvalCounter = 0;
				float fallbackWorkMs = (activeCustomBackend != null) ? smoothedRealCycleMs : smoothedRealWorkMs;
				dynamicRenderScale = PixelScaleMath.computeDynamicScale(
					dynamicRenderScale,
					PixelScaleMath.selectDynamicWorkMs(smoothedGpuWorkMs, fallbackWorkMs, gpuTimeValid),
					cfg.targetDynamicFps
				);
			}
		}

		if (cfg.subPixelJitter && cfg.upscaleMode.isTemporal() && cfg.isUpscalingActive() && currentScale <= 1.005f && !irisShaderActiveCached) {
			jitterPhase = (jitterPhase + 1) & 7;
			float[] j = PixelScaleMath.computeHaltonJitter(jitterPhase);
			currentJitterPxX = j[0];
			currentJitterPxY = j[1];
		} else {
			currentJitterPxX = 0.0f;
			currentJitterPxY = 0.0f;
		}

		if (cfg.isRenderScaleModified()) {
			return FramePlan.REAL_WORLD_SCALED;
		}
		IrisCompatBridge.syncActiveWorldTarget(
			nativeMainTarget,
			platform.getTargetResourceKey(nativeMainTarget, true),
			platform.getTargetResourceKey(nativeMainTarget, false)
		);
		return FramePlan.REAL_WORLD_NATIVE;
	}

	private boolean isTargetSupported(Object renderTarget) {
		if (platform == null || renderTarget == null) {
			return false;
		}
		if (platform.isGlRenderTarget(renderTarget)) {
			return true;
		}
		PixelScaleGpuBackend backend = platform.getGpuBackend();
		return backend != null && backend.supportsTarget(renderTarget);
	}

	private long applyEcoDisplayPacing(PixelScaleConfig cfg, boolean isHeldFrame, long nowNs) {
		if (!cfg.enabled || !cfg.ecoMode || (!isHeldFrame && !isFrameGenAllowedByConfig(cfg))) {
			lastEcoFrameNs = 0L;
			return nowNs;
		}
		if (platform != null && platform.isVsyncEnabled()) {
			lastEcoFrameNs = 0L;
			return nowNs;
		}
		int ecoFps = PixelScaleMath.computeEcoDisplayFps(queryMonitorRefreshRateHz());
		long targetIntervalNs = 1_000_000_000L / Math.max(30, ecoFps);
		// lastEcoFrameNs measures CPU submission. GPU work overlaps the wait.
		long remainingNs = PixelScaleMath.computeEcoPacingWaitNs(
			lastEcoFrameNs,
			nowNs,
			targetIntervalNs,
			isHeldFrame,
			smoothedRealWorkMs
		);
		if (remainingNs > 0L) {
			long deadlineNs = nowNs + remainingNs;
			long parkNs = remainingNs - PACING_SPIN_MARGIN_NS;
			if (parkNs > 250_000L) {
				java.util.concurrent.locks.LockSupport.parkNanos(parkNs);
			}
			while (System.nanoTime() < deadlineNs) {
				Thread.onSpinWait();
			}
			return System.nanoTime();
		}
		return nowNs;
	}

	private void insertRealFrameFence() {
		if (activeCustomBackend != null || realFrameFenceUnsupported || !isOpenGlContextCurrent()
			|| MobileGlCompat.get().glesOrMobileWrapper()) {
			return;
		}
		deleteRealFrameFence();
		try {
			GLCapabilities caps = GL.getCapabilities();
			if (caps == null || !caps.OpenGL32) {
				realFrameFenceUnsupported = true;
				return;
			}
			realFrameFence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
		} catch (Throwable t) {
			realFrameFenceUnsupported = true;
			realFrameFence = 0L;
		}
	}

	private void waitAndDeleteRealFrameFence() {
		long fence = realFrameFence;
		if (fence == 0L) {
			return;
		}
		realFrameFence = 0L;
		if (!isOpenGlContextCurrent()) {
			return;
		}
		try {
			GL32.glClientWaitSync(fence, GL32.GL_SYNC_FLUSH_COMMANDS_BIT, REAL_FRAME_FENCE_TIMEOUT_NS);
		} catch (Throwable t) {
			realFrameFenceUnsupported = true;
		} finally {
			try {
				GL32.glDeleteSync(fence);
			} catch (Throwable ignored) {
			}
		}
	}

	private void deleteRealFrameFence() {
		long fence = realFrameFence;
		if (fence == 0L) {
			return;
		}
		realFrameFence = 0L;
		if (!isOpenGlContextCurrent()) {
			return;
		}
		try {
			GL32.glDeleteSync(fence);
		} catch (Throwable ignored) {
		}
	}

	public void onBeforeRealLevelRender() {
		IrisCompatBridge.onBeforeRealLevelRender(System.nanoTime());
		PixelScaleConfig cfg = PixelScaleConfig.get();
		beginGpuTimer(cfg);
		projectionJitterAppliedThisFrame = false;
		boolean jitterEligiblePlan = (lastPlan == FramePlan.REAL_WORLD_SCALED)
			|| (lastPlan == FramePlan.REAL_WORLD_NATIVE && cfg.isNativeAaActive());
		if (jitterEligiblePlan
			&& (currentJitterPxX != 0.0f || currentJitterPxY != 0.0f)
			&& !irisShaderActiveCached
			&& scaledWorldTargetDimsKnown()) {
			int jitterW;
			int jitterH;
			if (lastPlan == FramePlan.REAL_WORLD_SCALED) {
				int[] dims = PixelScaleMath.computeSafeScaledDimensions(
					lastBeginNativeWidth, lastBeginNativeHeight, lastBeginScale, cachedMaxTextureSize
				);
				jitterW = dims[0];
				jitterH = dims[1];
			} else {
				jitterW = lastBeginNativeWidth;
				jitterH = lastBeginNativeHeight;
			}
			float[] ndc = PixelScaleMath.computeProjectionJitterNdc(
				currentJitterPxX,
				currentJitterPxY,
				jitterW,
				jitterH
			);
			armedJitterNdcX = ndc[0];
			armedJitterNdcY = ndc[1];
			projectionJitterArmed = true;
		} else {
			projectionJitterArmed = false;
		}
		if (lastPlan == FramePlan.REAL_WORLD_SCALED && lastBeginScale < 0.995f) {
			applyBlockAtlasMipBias(cfg);
		}
	}

	private boolean scaledWorldTargetDimsKnown() {
		return lastBeginNativeWidth > 0 && lastBeginNativeHeight > 0 && lastBeginScale > 0.0f;
	}

	/**
	 * Called from the version adapters' {@code GameRenderer.getProjectionMatrix} hook. Pre-multiplies a
	 * sub-pixel NDC translation onto the returned (freshly allocated) perspective matrix while the scaled
	 * world renders, so TSR receives genuinely different sub-pixel samples each frame.
	 */
	public void applyProjectionJitter(Matrix4f proj) {
		if (!projectionJitterArmed || jitterSuppressDepth > 0 || proj == null) {
			return;
		}
		// Perspective matrices only (JOML perspective: m23 = -1, m33 = 0)
		if (Math.abs(proj.m23()) < 0.5f || Math.abs(proj.m33()) > 1e-4f) {
			return;
		}
		proj.translateLocal(armedJitterNdcX, armedJitterNdcY, 0.0f);
		projectionJitterAppliedThisFrame = true;
	}

	/** Brackets PixelScale's own projection queries (camera capture) so they stay unjittered. */
	public void beginUnjitteredProjectionQuery() {
		jitterSuppressDepth++;
	}

	public void endUnjitteredProjectionQuery() {
		jitterSuppressDepth = Math.max(0, jitterSuppressDepth - 1);
	}

	public boolean isProjectionJitterArmed() {
		return projectionJitterArmed;
	}

	private void applyBlockAtlasMipBias(PixelScaleConfig cfg) {
		if (platform == null || glFailed || activeCustomBackend != null || irisShaderActiveCached
			|| !cfg.negativeMipBias || !isOpenGlContextCurrent() || !MobileGlCompat.get().supportsLodBias()) {
			return;
		}
		float bias = PixelScaleMath.computeMipLodBias(cfg.getEffectiveRenderScale(), projectionJitterArmed);
		if (bias > -0.01f) {
			return;
		}
		try {
			int atlasId = platform.getBlockAtlasTextureId();
			if (atlasId > 0) {
				setTextureLodBias(atlasId, bias);
				mipBiasAppliedTexId = atlasId;
			}
			// Do NOT mutate AbstractTexture.getSampler() via glSamplerParameterf: on MC 1.21.11-26.3
			// RenderSystem.getSamplerCache() shares GlSampler objects across block, sign, nametag, and modded font textures.
		} catch (Throwable t) {
			mipBiasAppliedTexId = 0;
			mipBiasAppliedSamplerId = 0;
		}
	}

	private void resetBlockAtlasMipBias() {
		if (mipBiasAppliedTexId == 0 && mipBiasAppliedSamplerId == 0) {
			return;
		}
		if (!isOpenGlContextCurrent()) {
			mipBiasAppliedTexId = 0;
			mipBiasAppliedSamplerId = 0;
			return;
		}
		if (mipBiasAppliedTexId > 0) {
			int texId = mipBiasAppliedTexId;
			mipBiasAppliedTexId = 0;
			try {
				setTextureLodBias(texId, 0.0f);
			} catch (Throwable ignored) {
			}
		}
		if (mipBiasAppliedSamplerId > 0) {
			int samplerId = mipBiasAppliedSamplerId;
			mipBiasAppliedSamplerId = 0;
			try {
				GL33.glSamplerParameterf(samplerId, GL14.GL_TEXTURE_LOD_BIAS, 0.0f);
			} catch (Throwable ignored) {
			}
		}
	}

	private static void setTextureLodBias(int texId, float bias) {
		int prevBinding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
		GL11.glTexParameterf(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_LOD_BIAS, bias);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevBinding);
	}

	private boolean wantsGpuTimer(PixelScaleConfig cfg) {
		if (!cfg.enabled) {
			return false;
		}
		// On Vulkan/RenderPearl, vkCmdWriteTimestamp2KHR(ALL_COMMANDS) introduces two full-pipeline
		// stalls per real frame; Dynamic resolution uses real-cycle wall timing on Vulkan instead.
		if (activeCustomBackend != null) {
			return false;
		}
		return MobileGlCompat.get().supportsAsyncTimerQuery();
	}

	private void beginGpuTimer(PixelScaleConfig cfg) {
		if (!wantsGpuTimer(cfg)) {
			return;
		}
		if (activeCustomBackend != null) {
			activeCustomBackend.beginGpuTimer();
			return;
		}
		if (gpuTimerUnsupported || gpuQueryActiveSlot >= 0) {
			return;
		}
		try {
			if (!gpuTimerChecked) {
				gpuTimerChecked = true;
				GLCapabilities caps = GL.getCapabilities();
				if (caps == null || !(caps.OpenGL33 || caps.GL_ARB_timer_query)) {
					gpuTimerUnsupported = true;
					return;
				}
				int tsBits = 0;
				try {
					tsBits = GL15.glGetQueryi(GL33.GL_TIMESTAMP, GL15.GL_QUERY_COUNTER_BITS);
				} catch (Throwable ignored) {
				}
				gpuUseTimestamps = tsBits > 0;
			}
			int slot = gpuQueryWriteIdx;
			if (gpuQueryPending[slot]) {
				return;
			}
			if (gpuUseTimestamps) {
				if (gpuQueries[slot] == 0) {
					gpuQueries[slot] = GL15.glGenQueries();
				}
				if (gpuEndQueries[slot] == 0) {
					gpuEndQueries[slot] = GL15.glGenQueries();
				}
				GL33.glQueryCounter(gpuQueries[slot], GL33.GL_TIMESTAMP);
				gpuQueryActiveSlot = slot;
				return;
			}
			// Fallback to GL_TIME_ELAPSED only when no other profiler query is active
			if (GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) != 0) {
				return;
			}
			if (gpuQueries[slot] == 0) {
				gpuQueries[slot] = GL15.glGenQueries();
			}
			GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, gpuQueries[slot]);
			gpuQueryActiveSlot = slot;
		} catch (Throwable t) {
			gpuTimerUnsupported = true;
			gpuQueryActiveSlot = -1;
		}
	}

	private void endGpuTimer(boolean discard) {
		if (activeCustomBackend != null) {
			activeCustomBackend.endGpuTimer(discard);
			return;
		}
		if (gpuQueryActiveSlot < 0) {
			return;
		}
		int slot = gpuQueryActiveSlot;
		gpuQueryActiveSlot = -1;
		if (!isOpenGlContextCurrent()) {
			gpuQueryPending[slot] = false;
			return;
		}
		try {
			if (gpuUseTimestamps) {
				if (!discard && gpuEndQueries[slot] != 0) {
					GL33.glQueryCounter(gpuEndQueries[slot], GL33.GL_TIMESTAMP);
					gpuQueryPending[slot] = true;
				} else {
					gpuQueryPending[slot] = false;
				}
			} else {
				if (GL15.glGetQueryi(GL33.GL_TIME_ELAPSED, GL15.GL_CURRENT_QUERY) == gpuQueries[slot]) {
					GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
					gpuQueryPending[slot] = !discard;
				} else {
					gpuQueryPending[slot] = false;
				}
			}
			gpuQueryWriteIdx = (slot + 1) % GPU_QUERY_RING;
		} catch (Throwable t) {
			gpuTimerUnsupported = true;
		}
	}

	private void pollGpuTimerResults() {
		if (activeCustomBackend != null) {
			float ms = activeCustomBackend.pollGpuTimerMs();
			if (ms > 0.01f && ms < 250.0f) {
				smoothedGpuWorkMs = gpuTimeValid ? (smoothedGpuWorkMs * 0.80f + ms * 0.20f) : ms;
				gpuTimeValid = true;
				lastGpuSampleNs = System.nanoTime();
			} else if (gpuTimeValid && (System.nanoTime() - lastGpuSampleNs) > 2_000_000_000L) {
				gpuTimeValid = false;
			}
			return;
		}
		if (gpuTimerUnsupported || !isOpenGlContextCurrent()) {
			return;
		}
		try {
			for (int i = 0; i < GPU_QUERY_RING; i++) {
				int slot = (gpuQueryWriteIdx + i) % GPU_QUERY_RING;
				if (!gpuQueryPending[slot] || gpuQueries[slot] == 0) {
					continue;
				}
				int checkId = gpuUseTimestamps ? gpuEndQueries[slot] : gpuQueries[slot];
				if (checkId == 0 || GL15.glGetQueryObjecti(checkId, GL15.GL_QUERY_RESULT_AVAILABLE) == 0) {
					continue;
				}
				long ns;
				if (gpuUseTimestamps) {
					long startNs = GL33.glGetQueryObjecti64(gpuQueries[slot], GL15.GL_QUERY_RESULT);
					long endNs = GL33.glGetQueryObjecti64(gpuEndQueries[slot], GL15.GL_QUERY_RESULT);
					ns = endNs - startNs;
				} else {
					ns = GL33.glGetQueryObjecti64(gpuQueries[slot], GL15.GL_QUERY_RESULT);
				}
				gpuQueryPending[slot] = false;
				float ms = ns / 1_000_000.0f;
				if (ms > 0.01f && ms < 250.0f) {
					smoothedGpuWorkMs = gpuTimeValid ? (smoothedGpuWorkMs * 0.80f + ms * 0.20f) : ms;
					gpuTimeValid = true;
					lastGpuSampleNs = System.nanoTime();
				}
			}
			if (gpuTimeValid && (System.nanoTime() - lastGpuSampleNs) > 2_000_000_000L) {
				gpuTimeValid = false;
			}
		} catch (Throwable t) {
			gpuTimerUnsupported = true;
		}
	}

	private void deleteGpuQueries() {
		gpuQueryActiveSlot = -1;
		boolean anyAllocated = false;
		for (int i = 0; i < GPU_QUERY_RING; i++) {
			if (gpuQueries[i] != 0 || gpuEndQueries[i] != 0) {
				anyAllocated = true;
				break;
			}
		}
		boolean hasGl = anyAllocated && isOpenGlContextCurrent();
		for (int i = 0; i < GPU_QUERY_RING; i++) {
			if (gpuQueries[i] != 0) {
				if (hasGl) {
					try {
						GL15.glDeleteQueries(gpuQueries[i]);
					} catch (Throwable ignored) {
					}
				}
				gpuQueries[i] = 0;
			}
			if (gpuEndQueries[i] != 0) {
				if (hasGl) {
					try {
						GL15.glDeleteQueries(gpuEndQueries[i]);
					} catch (Throwable ignored) {
					}
				}
				gpuEndQueries[i] = 0;
			}
			gpuQueryPending[i] = false;
		}
		gpuTimeValid = false;
	}

	public boolean isGpuTimeValid() {
		return gpuTimeValid;
	}

	public float getSmoothedGpuWorkMs() {
		return smoothedGpuWorkMs;
	}

	/**
	 * Copies the most recent presented frame intervals (oldest first) into {@code out}; returns the count.
	 */
	public int copyRecentFrameTimes(float[] out) {
		if (out == null || out.length == 0) {
			return 0;
		}
		int count = Math.min(out.length, presentedIntervalRingCount);
		int len = presentedIntervalRingMs.length;
		int start = (presentedIntervalRingWriteIdx - count + len * 2) % len;
		for (int i = 0; i < count; i++) {
			out[i] = presentedIntervalRingMs[(start + i) % len];
		}
		return count;
	}

	private static boolean isOpenGlContextCurrent() {
		try {
			return GL.getCapabilities() != null;
		} catch (Throwable ignored) {
			return false;
		}
	}

	/**
	 * Detects the GPU tier (via RenderPearl DeviceInfo on MC 26.4+ or safe GL_RENDERER when an OpenGL
	 * context is current) and applies the recommended preset. Never calls raw GL11 without a current GL context.
	 */
	public String applyRecommendedPreset() {
		String renderer = "";
		if (platform != null) {
			try {
				String pr = platform.getGpuRendererName();
				if (pr != null && !pr.isBlank()) {
					renderer = pr;
				}
			} catch (Throwable ignored) {
			}
		}
		if (renderer.isEmpty() && !isCustomGpuBackendActive() && isOpenGlContextCurrent()) {
			try {
				String r = GL11.glGetString(GL11.GL_RENDERER);
				if (r != null) {
					renderer = r;
				}
			} catch (Throwable ignored) {
			}
		}
		int w = lastBeginNativeWidth > 0 ? lastBeginNativeWidth : lastNativeWidth;
		int h = lastBeginNativeHeight > 0 ? lastBeginNativeHeight : lastNativeHeight;
		boolean shaders = IrisCompatBridge.isShaderPackInUse();
		PixelScaleMath.HardwareTier tier = PixelScaleMath.classifyHardware(renderer);
		PixelScaleConfig cfg = PixelScaleConfig.get();
		String summary = cfg.applyRecommendedPreset(tier, w, h, shaders);
		cfg.save();
		invalidateHistory();
		PixelScaleLog.LOGGER.info("PixelScale recommended preset for '{}': {}", renderer, summary);
		String shortRenderer = renderer.length() > 40 ? renderer.substring(0, 40) + "..." : renderer;
		String base = (shortRenderer.isEmpty() ? "" : (shortRenderer + ": ")) + summary;
		if (isNonGlBackendActive()) {
			return base + "  [" + getGraphicsBackendName() + ": Switch Graphics Backend -> OpenGL]";
		}
		if (isCustomGpuBackendActive()) {
			return base + "  [" + getGraphicsBackendName() + " Native]";
		}
		return base;
	}

	public boolean isNonGlBackendActive() {
		if (platform != null && platform.getGpuBackend() != null) {
			return false;
		}
		if (nonGlBackendDetected) {
			return true;
		}
		if (platform != null) {
			String backend = platform.getGraphicsBackendName();
			if (backend != null && !backend.isBlank() && !backend.equalsIgnoreCase("OpenGL")) {
				return true;
			}
		}
		return false;
	}

	public boolean isCustomGpuBackendActive() {
		if (activeCustomBackend != null) {
			return true;
		}
		if (platform != null && platform.getGpuBackend() != null) {
			String backend = platform.getGraphicsBackendName();
			return backend != null && !backend.isBlank() && !backend.equalsIgnoreCase("OpenGL");
		}
		return false;
	}

	public String getGraphicsBackendName() {
		if (platform != null) {
			String backend = platform.getGraphicsBackendName();
			if (backend != null && !backend.isBlank()) {
				return backend;
			}
		}
		return "OpenGL";
	}

	private int resolveTargetMultiplier(PixelScaleConfig cfg) {
		if (!cfg.enabled || !cfg.isFrameGenActive() || SpatialGuiCompatBridge.isScreenInWorld()) {
			return 1;
		}
		if (activeCustomBackend == null && initialized && !float16FlowSupported) {
			return 1;
		}
		boolean vsync = platform != null && platform.isVsyncEnabled();
		int fpsLimit = (platform != null) ? platform.getFramerateLimit() : 260;
		boolean displayCapped = vsync || (fpsLimit > 0 && fpsLimit < 260);

		int fpsForAdaptive = PixelScaleMath.resolveAdaptiveBaseFps(
			measuredRealFps,
			smoothedRealWorkMs,
			smoothedGpuWorkMs,
			gpuTimeValid,
			displayCapped
		);
		int refreshHz = queryMonitorRefreshRateHz();
		int mult = PixelScaleMath.resolveEffectiveMultiplier(
			cfg.frameGenMode,
			fpsForAdaptive,
			cfg.adaptiveMinBaseFps,
			refreshHz,
			cfg.ecoMode
		);
		if (displayCapped && mult > 2) {
			mult = PixelScaleMath.clampMultiplierForDisplayCap(mult, vsync, fpsLimit, vsync ? refreshHz : 60);
		}
		return mult;
	}

	private int queryMonitorRefreshRateHz() {
		long now = System.nanoTime();
		if (lastRefreshQueryNs != 0L && (now - lastRefreshQueryNs) < 2_000_000_000L) {
			return cachedRefreshRateHz;
		}
		lastRefreshQueryNs = now;
		try {
			if (platform != null) {
				int hz = platform.getMonitorRefreshRateHz();
				if (hz >= 30 && hz <= 480) {
					cachedRefreshRateHz = hz;
				}
			}
		} catch (Throwable ignored) {
		}
		return cachedRefreshRateHz;
	}

	private boolean isFrameGenAllowedByConfig(PixelScaleConfig cfg) {
		return resolveTargetMultiplier(cfg) >= 2;
	}

	public Object getOrCreateScaledWorldTarget(int nativeW, int nativeH) {
		if (platform == null) {
			return null;
		}
		float scale = PixelScaleConfig.get().getEffectiveRenderScale();
		int[] dims = PixelScaleMath.computeSafeScaledDimensions(nativeW, nativeH, scale, cachedMaxTextureSize);
		int scaledW = dims[0];
		int scaledH = dims[1];

		boolean resized = scaledWorldTarget == null
			|| platform.getTargetWidth(scaledWorldTarget) != scaledW
			|| platform.getTargetHeight(scaledWorldTarget) != scaledH;
		scaledWorldTarget = platform.getOrResizeScaledWorldTarget(scaledWorldTarget, scaledW, scaledH);
		if (resized) {
			invalidateHistory();
		}
		if (scaledWorldTarget != null && isTargetSupported(scaledWorldTarget)) {
			IrisCompatBridge.syncActiveWorldTarget(
				scaledWorldTarget,
				platform.getTargetResourceKey(scaledWorldTarget, true),
				platform.getTargetResourceKey(scaledWorldTarget, false)
			);
		}
		return scaledWorldTarget;
	}

	public void captureCameraState(double camX, double camY, double camZ, Matrix4f projMatrix, Matrix4f viewRotMatrix) {
		if (projMatrix == null || viewRotMatrix == null
			|| !Double.isFinite(camX) || !Double.isFinite(camY) || !Double.isFinite(camZ)) {
			return;
		}
		long nowNs = System.nanoTime();
		boolean hadPrevCamera = historyValid && hasCameraState;
		if (hadPrevCamera) {
			prevCamX = currCamX;
			prevCamY = currCamY;
			prevCamZ = currCamZ;
			prevCamTimeNs = currCamTimeNs;
			prevProj.set(currProj);
			prevViewRot.set(currViewRot);
			prevInvProj.set(currInvProj);
			prevInvViewRot.set(currInvViewRot);
		}
		currCamX = camX;
		currCamY = camY;
		currCamZ = camZ;
		currCamTimeNs = nowNs;
		currProj.set(projMatrix);
		if (irisShaderActiveCached) {
			if (activeCustomBackend == null) {
				// OpenGL Iris: apply exact MatrixUtils.undoRevZ immediately on current-frame projMatrix
				PixelScaleMath.normalizeIrisForwardZProjection(currProj);
			} else {
				// Vulkan RenderPearl Iris (MC 26.4+): GPU depth buffers (depthtex0/1/2) stay Reverse-Z [0,1]
				// (clearDepth = 0.0) while Iris UndoReverseZFour flips Projection to Forward-Z [-1,1].
				PixelScaleMath.normalizeVulkanReverseZProjection(currProj);
			}
		}
		currViewRot.set(viewRotMatrix);
		currInvProj.set(currProj).invert();
		currInvViewRot.set(currViewRot).invert();
		if (!isFiniteMatrix(currInvProj) || !isFiniteMatrix(currInvViewRot)) {
			clearTemporalHistory();
			hasCameraState = false;
			return;
		}
		hasCameraState = true;

		if (hadPrevCamera) {
			double dx = currCamX - prevCamX;
			double dy = currCamY - prevCamY;
			double dz = currCamZ - prevCamZ;
			if (PixelScaleMath.isCameraCut(dx, dy, dz, prevViewRot, currViewRot)) {
				// Teleport / ender pearl / instant rotation snap: drop temporal & FG history for this frame,
				// re-anchor prev camera to the new pose, and keep Iris world-target sync intact.
				clearTemporalHistory();
				syncPrevCameraToCurr();
			} else {
				boolean stationary = PixelScaleMath.isCameraStationary(
					dx, dy, dz, prevViewRot, currViewRot, prevProj, currProj
				);
				stationaryRealFrames = stationary ? Math.min(stationaryRealFrames + 1, 16) : 0;
			}
		} else {
			syncPrevCameraToCurr();
		}
	}

	private void syncPrevCameraToCurr() {
		prevCamX = currCamX;
		prevCamY = currCamY;
		prevCamZ = currCamZ;
		prevCamTimeNs = currCamTimeNs;
		stationaryRealFrames = 0;
		prevProj.set(currProj);
		prevViewRot.set(currViewRot);
		prevInvProj.set(currInvProj);
		prevInvViewRot.set(currInvViewRot);
	}

	private float computeRealCameraDtMs() {
		if (currCamTimeNs > prevCamTimeNs && prevCamTimeNs > 0L) {
			float dtMs = (currCamTimeNs - prevCamTimeNs) * 1.0e-6f;
			if (dtMs >= 1.5f && dtMs <= 120.0f) {
				return dtMs;
			}
		}
		return smoothedRealCycleMs;
	}

	private static boolean isFiniteMatrix(Matrix4f m) {
		return Float.isFinite(m.m00()) && Float.isFinite(m.m11())
			&& Float.isFinite(m.m22()) && Float.isFinite(m.m32()) && Float.isFinite(m.m33());
	}

	public void captureWorldDepth(Object worldTarget) {
		captureWorldDepth(worldTarget, false);
	}

	/**
	 * Refreshes {@code currProj} / {@code currInvProj} from Iris's {@code CapturedRenderingState.getGbufferProjection()}
	 * strictly AFTER {@code LevelRenderer.renderLevel} ({@code iris$setupPipeline}) has updated it for the current frame.
	 */
	private void refreshIrisProjectionAfterLevelRender() {
		if (!irisShaderActiveCached || !hasCameraState || activeCustomBackend != null) {
			return;
		}
		if (IrisCompatBridge.tryGetIrisGbufferProjection(irisProjScratch)) {
			irisProjScratch.invert(currInvProj);
			if (isFiniteMatrix(currInvProj)) {
				boolean firstCameraFrame = !historyValid;
				currProj.set(irisProjScratch);
				if (firstCameraFrame) {
					prevProj.set(currProj);
					prevInvProj.set(currInvProj);
				}
			} else {
				currInvProj.set(currProj).invert();
			}
		}
	}

	public void captureWorldDepth(Object worldTarget, boolean beforeHandClear) {
		if (platform == null || glFailed || worldTarget == null) {
			return;
		}
		refreshIrisProjectionAfterLevelRender();
		if (activeCustomBackend != null) {
			if (activeCustomBackend.captureWorldDepth(worldTarget, beforeHandClear)) {
				hasCapturedDepthThisFrame = true;
				depthClearedBeforeHand = beforeHandClear;
			}
			return;
		}
		currIrisDepthTexId = 0;
		if (irisShaderActiveCached) {
			int irisDepthId = IrisCompatBridge.getOpenGlSceneDepthTexture();
			if (irisDepthId > 0 && GL11.glIsTexture(irisDepthId)) {
				currIrisDepthTexId = irisDepthId;
				hasCapturedDepthThisFrame = true;
				depthClearedBeforeHand = beforeHandClear;
				return;
			}
		}
		int depthTexId = platform.getDepthTextureId(worldTarget);
		if (depthTexId <= 0) {
			return;
		}
		int worldW = platform.getTargetWidth(worldTarget);
		int worldH = platform.getTargetHeight(worldTarget);
		if (worldW <= 0 || worldH <= 0) {
			return;
		}
		int dstW = (lastBeginNativeWidth > 0 && worldW > lastBeginNativeWidth) ? lastBeginNativeWidth : worldW;
		int dstH = (lastBeginNativeHeight > 0 && worldH > lastBeginNativeHeight) ? lastBeginNativeHeight : worldH;
		try (GlStateGuard guard = GlStateGuard.capture(1)) {
			guard.prepareFullscreenPass();
			if (!ensureInitialized()) {
				return;
			}
			currDepth = copyDepthInto(currDepth, depthTexId, worldW, worldH, dstW, dstH);
			if (lastDepthCopyOk) {
				hasCapturedDepthThisFrame = true;
				depthClearedBeforeHand = beforeHandClear;
			}
		}
	}

	private int resolveOpenGlDepthTextureId(int expectedWorldW, int expectedWorldH) {
		if (!hasCapturedDepthThisFrame) {
			return 0;
		}
		if (irisShaderActiveCached && currIrisDepthTexId > 0 && GL11.glIsTexture(currIrisDepthTexId)) {
			return currIrisDepthTexId;
		}
		if (currDepth != null
			&& currDepth.getWidth() > 0
			&& currDepth.getHeight() > 0
			&& (expectedWorldW <= 0 || (currDepth.getWidth() == expectedWorldW && currDepth.getHeight() == expectedWorldH))) {
			return currDepth.getTextureId();
		}
		return 0;
	}

	private static void bindSamplerSafe(int unit, int samplerId) {
		if (!MobileGlCompat.canUseSamplerObjects()) {
			return;
		}
		try {
			GL33.glBindSampler(unit, samplerId);
		} catch (Throwable ignored) {
			MobileGlCompat.markSamplerObjectsBroken();
		}
	}

	private GlDepthTarget2D copyDepthInto(GlDepthTarget2D target, int depthTexId, int srcW, int srcH, int dstW, int dstH) {
		int srcInternalFmt = 0;
		if (MobileGlCompat.get().supportsTexLevelParameter()) {
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexId);
			try {
				srcInternalFmt = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
			} catch (Throwable ignored) {
				srcInternalFmt = 0;
			}
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
			while (GL11.glGetError() != GL11.GL_NO_ERROR) {
				// Drain any GL_INVALID_ENUM from wrappers lacking glGetTexLevelParameteriv
			}
		}

		if (srcInternalFmt != 0) {
			return tryBlitDepthFormat(target, depthTexId, srcW, srcH, dstW, dstH, GlDepthTarget2D.normalizeDepthInternalFormat(srcInternalFmt));
		}

		int[] candidates = (cachedMobileDepthFormat != 0)
			? new int[] { cachedMobileDepthFormat, GL30.GL_DEPTH24_STENCIL8, GL14.GL_DEPTH_COMPONENT24, GL30.GL_DEPTH_COMPONENT32F, GL14.GL_DEPTH_COMPONENT16 }
			: new int[] { GL30.GL_DEPTH24_STENCIL8, GL14.GL_DEPTH_COMPONENT24, GL30.GL_DEPTH_COMPONENT32F, GL14.GL_DEPTH_COMPONENT16 };
		for (int cand : candidates) {
			try {
				target = tryBlitDepthFormat(target, depthTexId, srcW, srcH, dstW, dstH, cand);
				if (lastDepthCopyOk) {
					cachedMobileDepthFormat = cand;
					return target;
				}
			} catch (Throwable ignored) {
				lastDepthCopyOk = false;
			}
		}
		lastDepthCopyOk = false;
		return target;
	}

	private GlDepthTarget2D tryBlitDepthFormat(GlDepthTarget2D target, int depthTexId, int srcW, int srcH, int dstW, int dstH, int normFmt) {
		while (GL11.glGetError() != GL11.GL_NO_ERROR) {
			// Clear stale error flags before probing depth blit compatibility
		}
		if (target == null) {
			target = new GlDepthTarget2D(dstW, dstH, normFmt);
		} else {
			target.ensureSizeAndFormat(dstW, dstH, normFmt);
		}
		int depthAttachment = GlDepthTarget2D.isDepthStencilFormat(normFmt)
			? GL30.GL_DEPTH_STENCIL_ATTACHMENT
			: GL30.GL_DEPTH_ATTACHMENT;
		GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchDepthReadFbo);
		GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, depthAttachment, GL11.GL_TEXTURE_2D, depthTexId, 0);
		int status = GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
		boolean ok = false;
		if (status == GL30.GL_FRAMEBUFFER_COMPLETE) {
			target.copyFromDepthFbo(scratchDepthReadFbo, srcW, srcH);
			ok = (GL11.glGetError() == GL11.GL_NO_ERROR);
		}
		GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchDepthReadFbo);
		GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, depthAttachment, GL11.GL_TEXTURE_2D, 0, 0);
		lastDepthCopyOk = ok;
		return target;
	}

	private boolean lastDepthCopyOk;

	/**
	 * Called at {@code GameRenderer.renderLevel} RETURN after the pre-hand depth snapshot. Pixels whose depth
	 * changed between the pre-hand snapshot and now (and were not cleared) belong to the first-person hand/item,
	 * producing a pixel-accurate hand mask so Frame Generation never warps the held item.
	 */
	public void capturePostHandDepth(Object worldTarget) {
		handMaskStagingValid = false;
		if (platform == null || glFailed || handMaskUnavailable || worldTarget == null || !hasCapturedDepthThisFrame) {
			return;
		}
		PixelScaleConfig cfg = PixelScaleConfig.get();
		if ((!isFrameGenAllowedByConfig(cfg) && !cfg.isMotionBlurActive() && !cfg.isNativeAaActive())
			|| platform.isGuiScreenOpen()) {
			return;
		}
		if (activeCustomBackend != null) {
			boolean isReverseZ = PixelScaleMath.isReverseZProjection(currProj.m32(), platform.isReverseZ());
			activeCustomBackend.capturePostHandDepth(worldTarget, isReverseZ, depthClearedBeforeHand, irisShaderActiveCached);
			return;
		}
		if (irisShaderActiveCached || currDepth == null) {
			return;
		}
		int depthTexId = platform.getDepthTextureId(worldTarget);
		int worldW = platform.getTargetWidth(worldTarget);
		int worldH = platform.getTargetHeight(worldTarget);
		int dstW = (lastBeginNativeWidth > 0 && worldW > lastBeginNativeWidth) ? lastBeginNativeWidth : worldW;
		int dstH = (lastBeginNativeHeight > 0 && worldH > lastBeginNativeHeight) ? lastBeginNativeHeight : worldH;
		if (depthTexId <= 0 || worldW <= 0 || worldH <= 0
			|| currDepth.getWidth() != dstW || currDepth.getHeight() != dstH) {
			return;
		}
		try (GlStateGuard guard = GlStateGuard.capture(2)) {
			guard.prepareFullscreenPass();
			if (!ensureInitialized() || handMaskProgram == null) {
				return;
			}
			postHandDepth = copyDepthInto(postHandDepth, depthTexId, worldW, worldH, dstW, dstH);
			if (!lastDepthCopyOk) {
				return;
			}
			handMaskStaging = ensureTarget(handMaskStaging, dstW, dstH, false);

			boolean isReverseZ = PixelScaleMath.isReverseZProjection(currProj.m32(), platform.isReverseZ());
			GL30.glBindVertexArray(emptyVao);
			handMaskProgram.bind();
			handMaskStaging.bindFramebuffer();
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, currDepth.getTextureId());
			bindSamplerSafe(0, clampNearestSampler);
			GL13.glActiveTexture(GL13.GL_TEXTURE1);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, postHandDepth.getTextureId());
			bindSamplerSafe(1, clampNearestSampler);
			handMaskProgram.setInt("uPreDepthTex", 0);
			handMaskProgram.setInt("uPostDepthTex", 1);
			handMaskProgram.setVec2("uTexelSize", 1.0f / Math.max(1, dstW), 1.0f / Math.max(1, dstH));
			handMaskProgram.setInt("uIsReverseZ", isReverseZ ? 1 : 0);
			handMaskProgram.setInt("uDepthCleared", depthClearedBeforeHand ? 1 : 0);
			GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
			bindSamplerSafe(0, 0);
			bindSamplerSafe(1, 0);
			handMaskStagingValid = true;
		} catch (Throwable t) {
			bindSamplerSafe(0, 0);
			bindSamplerSafe(1, 0);
			handMaskUnavailable = true;
			handMaskStagingValid = false;
			PixelScaleLog.LOGGER.warn("PixelScale hand mask disabled after GL error.", t);
		}
	}

	/**
	 * Generates the pixel-accurate first-person hand mask on OpenGL when Iris / Oculus shaders are active,
	 * comparing Iris's persistent {@code depthtex2} (pre-hand, pre-translucent) vs {@code depthtex1}
	 * (post-solid-hand, pre-translucent) using read-only GL33 nearest samplers so Iris texture state stays untouched.
	 */
	private void runOpenGlIrisHandMask(int dstW, int dstH) {
		if (!irisShaderActiveCached || handMaskUnavailable || handMaskProgram == null
			|| dstW <= 0 || dstH <= 0 || platform == null || platform.isGuiScreenOpen()) {
			return;
		}
		if (!IrisCompatBridge.getOpenGlHandDepthTextures(irisHandDepthIds)) {
			return;
		}
		int preTexId = irisHandDepthIds[0];
		int postTexId = irisHandDepthIds[1];
		if (preTexId <= 0 || postTexId <= 0 || !GL11.glIsTexture(preTexId) || !GL11.glIsTexture(postTexId)) {
			return;
		}
		int preW = dstW;
		int preH = dstH;
		if (MobileGlCompat.get().supportsTexLevelParameter()) {
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, preTexId);
			preW = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
			preH = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, postTexId);
			int postW = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
			int postH = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
			while (GL11.glGetError() != GL11.GL_NO_ERROR) {
				// Drain any wrapper GL_INVALID_ENUM
			}
			if (preW <= 0 || preH <= 0 || preW != postW || preH != postH) {
				return;
			}
		}
		try {
			handMaskStaging = ensureTarget(handMaskStaging, dstW, dstH, false);
			boolean isReverseZ = PixelScaleMath.isReverseZProjection(currProj.m32(), false);
			handMaskProgram.bind();
			handMaskStaging.bindFramebuffer();
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, preTexId);
			bindSamplerSafe(0, clampNearestSampler);
			GL13.glActiveTexture(GL13.GL_TEXTURE1);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, postTexId);
			bindSamplerSafe(1, clampNearestSampler);
			handMaskProgram.setInt("uPreDepthTex", 0);
			handMaskProgram.setInt("uPostDepthTex", 1);
			// Scale dilation step at low internal scales (<67%) so quarter-res flow bleed around held
			// weapons stays masked without eating into the surrounding world at 100% scale.
			float scaleRatio = (lastBeginNativeWidth > 0 && dstW > 0 && dstW < lastBeginNativeWidth)
				? ((float) lastBeginNativeWidth / dstW)
				: 1.0f;
			float stepPx = Math.min(2.0f, Math.max(1.0f, scaleRatio));
			handMaskProgram.setVec2("uTexelSize", stepPx / Math.max(1, dstW), stepPx / Math.max(1, dstH));
			handMaskProgram.setInt("uIsReverseZ", isReverseZ ? 1 : 0);
			handMaskProgram.setInt("uDepthCleared", 0);
			GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
			bindSamplerSafe(0, 0);
			bindSamplerSafe(1, 0);
			handMaskStagingValid = true;
			if (!irisOpenGlHandMaskLogged) {
				irisOpenGlHandMaskLogged = true;
				PixelScaleLog.LOGGER.info("PixelScale OpenGL Iris hand mask active ({}x{} -> {}x{}).", preW, preH, dstW, dstH);
			}
		} catch (Throwable t) {
			bindSamplerSafe(0, 0);
			bindSamplerSafe(1, 0);
			handMaskUnavailable = true;
			handMaskStagingValid = false;
			PixelScaleLog.LOGGER.warn("PixelScale OpenGL Iris hand mask disabled after GL error.", t);
		}
	}

	private void promoteStagedHandMask(int worldW, int worldH) {
		if (handMaskStagingValid && handMaskStaging != null
			&& handMaskStaging.getWidth() == worldW && handMaskStaging.getHeight() == worldH) {
			GlTarget2D tmp = handMaskCurr;
			handMaskCurr = handMaskStaging;
			handMaskStaging = tmp;
			handMaskCurrValid = true;
		} else {
			handMaskCurrValid = false;
		}
		handMaskStagingValid = false;
	}

	public boolean hasCapturedDepthThisFrame() {
		return hasCapturedDepthThisFrame;
	}

	public void onRealWorldRendered(Object worldTarget, Object nativeMainTarget) {
		endGpuTimer(false);
		resetBlockAtlasMipBias();
		jitterUsedForCurrentFrame = projectionJitterAppliedThisFrame && projectionJitterArmed;
		projectionJitterArmed = false;
		projectionJitterAppliedThisFrame = false;
		IrisCompatBridge.onAfterRealLevelRender();
		if (platform == null || glFailed || worldTarget == null || nativeMainTarget == null) {
			return;
		}
		refreshIrisProjectionAfterLevelRender();
		if (activeCustomBackend != null) {
			onRealWorldRenderedCustomBackend(worldTarget, nativeMainTarget);
			return;
		}
		int srcColorId = platform.getColorTextureId(worldTarget);
		int dstColorId = platform.getColorTextureId(nativeMainTarget);
		if (srcColorId <= 0 || dstColorId <= 0) {
			return;
		}

		PixelScaleConfig cfg = PixelScaleConfig.get();
		int worldW = platform.getTargetWidth(worldTarget);
		int worldH = platform.getTargetHeight(worldTarget);
		int nativeW = platform.getTargetWidth(nativeMainTarget);
		int nativeH = platform.getTargetHeight(nativeMainTarget);
		lastWorldWidth = worldW;
		lastWorldHeight = worldH;
		lastNativeWidth = nativeW;
		lastNativeHeight = nativeH;

		int targetMult = resolveTargetMultiplier(cfg);
		boolean fgAllowed = targetMult >= 2;
		boolean needsScale = (worldW != nativeW) || (worldH != nativeH);
		boolean isSupersampling = (worldW > nativeW) || (worldH > nativeH);
		boolean needsNativeAa = !needsScale && cfg.isNativeAaActive();
		boolean needsNativeRcas = cfg.rcasAtNative && cfg.rcasSharpness > 0.001f;
		boolean needsMotionBlur = cfg.isMotionBlurActive();

		if (!fgAllowed && !needsScale && !needsNativeAa && !needsNativeRcas && !needsMotionBlur) {
			clearTemporalHistory();
			hasCameraState = false;
			logPipelineDiagnosticIfChanged(cfg, worldW, worldH, nativeW, nativeH, 1);
			return;
		}

		float newJitterUvX = jitterUsedForCurrentFrame ? (currentJitterPxX / Math.max(1.0f, (float) worldW)) : 0.0f;
		float newJitterUvY = jitterUsedForCurrentFrame ? (currentJitterPxY / Math.max(1.0f, (float) worldH)) : 0.0f;
		long passStartNs = System.nanoTime();

		try (GlStateGuard guard = GlStateGuard.capture(6)) {
			guard.prepareFullscreenPass();
			if (!ensureInitialized()) {
				return;
			}
			if (fgAllowed && !float16FlowSupported) {
				fgAllowed = false;
				targetMult = 1;
				if (!needsScale && !needsNativeAa && !needsNativeRcas && !needsMotionBlur) {
					return;
				}
			}
			ensureNativeTargets(cfg, nativeW, nativeH);
			GL30.glBindVertexArray(emptyVao);

			if (!fgAllowed) {
				deleteRealFrameFence();
				totalHeldSteps = 0;
				currentHeldStep = 0;
				fgHistoryValid = false;
				hasValidFlowThisCycle = false;
				hasValidBackFlowThisCycle = false;
				staticSceneThisCycle = false;
				currRealJitterUvX = newJitterUvX;
				currRealJitterUvY = newJitterUvY;
				int maskW = isSupersampling ? nativeW : worldW;
				int maskH = isSupersampling ? nativeH : worldH;
				if (irisShaderActiveCached && (cfg.isMotionBlurActive() || cfg.isNativeAaActive())) {
					runOpenGlIrisHandMask(maskW, maskH);
				}
				promoteStagedHandMask(maskW, maskH);
				int splitRawTexId = srcColorId;
				if (cfg.splitScreenCompare && srcColorId == dstColorId) {
					splitRawNativeBackup = ensureTarget(splitRawNativeBackup, nativeW, nativeH, false);
					GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchReadFbo);
					GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, srcColorId, 0);
					splitRawNativeBackup.copyFromFbo(scratchReadFbo, nativeW, nativeH);
					GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchReadFbo);
					GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
					splitRawTexId = splitRawNativeBackup.getTextureId();
				}
				presentWorldTextureToNative(cfg, srcColorId, worldW, worldH, dstColorId, nativeW, nativeH, false, 1.0f, splitRawTexId);
				historyValid = true;
				consecutiveFailures = 0;
				long endNs = System.nanoTime();
				recordPassTimeNs(endNs - passStartNs);
				recordRealWorkTime(endNs);
				lastRealRenderNs = endNs;
				logPipelineDiagnosticIfChanged(cfg, worldW, worldH, nativeW, nativeH, 1);
				return;
			}

			// When supersampling (>100%), downsample once into native-res currColor so the entire
			// Frame Gen + optical flow + interpolation + held-frame pipeline runs at native res (up to 4x faster & 4x less VRAM).
			int fgW = isSupersampling ? nativeW : worldW;
			int fgH = isSupersampling ? nativeH : worldH;
			ensureWorldTargets(fgW, fgH);

			if (fgHistoryValid && !historySwappedForNextReal) {
				swapHistoryBuffers();
				historySwappedForNextReal = true;
			}

			if (isSupersampling) {
				fsrEasu.bind();
				currColor.bindFramebuffer();
				GL13.glActiveTexture(GL13.GL_TEXTURE0);
				GL11.glBindTexture(GL11.GL_TEXTURE_2D, srcColorId);
				bindSamplerSafe(0, clampLinearSampler);
				fsrEasu.setInt("uInputTex", 0);
				fsrEasu.setVec2("uInputSize", (float) worldW, (float) worldH);
				fsrEasu.setVec2("uOutputSize", (float) fgW, (float) fgH);
				fsrEasu.setVec2("uJitterOffset", 0.0f, 0.0f);
				GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
				bindSamplerSafe(0, 0);
			} else {
				GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchReadFbo);
				GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, srcColorId, 0);
				currColor.copyFromFbo(scratchReadFbo, fgW, fgH);
				GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchReadFbo);
				GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
			}
			currRealJitterUvX = isSupersampling ? 0.0f : newJitterUvX;
			currRealJitterUvY = isSupersampling ? 0.0f : newJitterUvY;
			if (irisShaderActiveCached) {
				runOpenGlIrisHandMask(fgW, fgH);
			}
			promoteStagedHandMask(fgW, fgH);

			boolean guiScreenOpen = platform.isGuiScreenOpen();
			if (!guiScreenOpen) {
				buildPyramid(currColor, currPyr1, currPyr2);
			}

			activeFgMultiplier = targetMult;
			int displayWorldTexId = currColor.getTextureId();
			boolean canInterpolate = fgHistoryValid
				&& prevColor != null
				&& prevColor.getWidth() == fgW
				&& prevColor.getHeight() == fgH;
			float stepAlpha = 1.0f;
			boolean isInterpolated = false;
			int splitRawTexId = (canInterpolate && prevColor != null) ? prevColor.getTextureId() : currColor.getTextureId();
			if (canInterpolate) {
				if (guiScreenOpen) {
					staticSceneThisCycle = true;
					hasValidFlowThisCycle = false;
					hasValidBackFlowThisCycle = false;
				} else {
					staticSceneThisCycle = false;
					runHybridOpticalFlow(cfg, fgW, fgH);
					hasValidFlowThisCycle = true;
				}
				stepAlpha = PixelScaleMath.computeFrameAlpha(0, targetMult, cfg.lowLatencyFg);
				runInterpolation(cfg, stepAlpha, fgW, fgH);
				displayWorldTexId = midColor.getTextureId();
				isInterpolated = true;
				totalHeldSteps = targetMult - 1;
				currentHeldStep = 0;
				historySwappedForNextReal = false;
			} else {
				staticSceneThisCycle = false;
				hasValidFlowThisCycle = false;
				hasValidBackFlowThisCycle = false;
				totalHeldSteps = 0;
				currentHeldStep = 0;
				swapHistoryBuffers();
				historySwappedForNextReal = true;
			}

			presentWorldTextureToNative(cfg, displayWorldTexId, fgW, fgH, dstColorId, nativeW, nativeH, isInterpolated, stepAlpha, splitRawTexId);

			historyValid = true;
			fgHistoryValid = true;
			consecutiveFailures = 0;
			long endNs = System.nanoTime();
			recordPassTimeNs(endNs - passStartNs);
			recordRealWorkTime(endNs);
			lastRealRenderNs = endNs;
			lastEcoFrameNs = endNs;
			if (canInterpolate && !cfg.ecoMode) {
				insertRealFrameFence();
			} else {
				deleteRealFrameFence();
			}
			logPipelineDiagnosticIfChanged(cfg, worldW, worldH, nativeW, nativeH, targetMult);
		} catch (Throwable t) {
			handleTransientGlFailure("real world pass", t);
		}
	}

	private void recordPassTimeNs(long elapsedNs) {
		if (elapsedNs <= 0L) {
			return;
		}
		float ms = elapsedNs / 1_000_000.0f;
		if (ms < 250.0f) {
			smoothedPassMs = passTimeValid ? (smoothedPassMs * 0.80f + ms * 0.20f) : ms;
			passTimeValid = true;
		}
	}

	private void logPipelineDiagnosticIfChanged(
		PixelScaleConfig cfg,
		int worldW,
		int worldH,
		int nativeW,
		int nativeH,
		int fgMult
	) {
		String backend = getGraphicsBackendName();
		if (backend.equals(lastLoggedBackend)
			&& worldW == lastLoggedWorldW
			&& worldH == lastLoggedWorldH
			&& nativeW == lastLoggedNativeW
			&& nativeH == lastLoggedNativeH
			&& fgMult == lastLoggedFgMult
			&& cfg.upscaleMode == lastLoggedUpscaleMode) {
			return;
		}
		lastLoggedBackend = backend;
		lastLoggedWorldW = worldW;
		lastLoggedWorldH = worldH;
		lastLoggedNativeW = nativeW;
		lastLoggedNativeH = nativeH;
		lastLoggedFgMult = fgMult;
		lastLoggedUpscaleMode = cfg.upscaleMode;
		PixelScaleLog.LOGGER.info(
			"PixelScale pipeline active | backend={} | internal={}x{} -> native={}x{} | mode={} | fg={}x | pass={}ms",
			backend,
			worldW,
			worldH,
			nativeW,
			nativeH,
			cfg.upscaleMode.name(),
			fgMult,
			String.format(java.util.Locale.ROOT, "%.2f", getSmoothedPassMs())
		);
	}

	private void recordPresentedFrameInterval(long nowNs) {
		if (lastPresentedFrameNs > 0L) {
			float intervalMs = (nowNs - lastPresentedFrameNs) / 1_000_000.0f;
			if (intervalMs >= 0.25f && intervalMs <= 500.0f) {
				smoothedPresentedFrameMs = (presentedIntervalRingCount == 0)
					? intervalMs
					: (smoothedPresentedFrameMs * 0.85f + intervalMs * 0.15f);
				presentedIntervalRingMs[presentedIntervalRingWriteIdx] = intervalMs;
				presentedIntervalRingWriteIdx = (presentedIntervalRingWriteIdx + 1) & (presentedIntervalRingMs.length - 1);
				if (presentedIntervalRingCount < presentedIntervalRingMs.length) {
					presentedIntervalRingCount++;
				}
			}
		}
		lastPresentedFrameNs = nowNs;
	}

	private void recordRealWorkTime(long endNs) {
		if (currentRealBeginNs > 0L) {
			float workMs = Math.max(0.2f, (endNs - currentRealBeginNs) / 1_000_000.0f);
			if (workMs < 250.0f) {
				smoothedRealWorkMs = smoothedRealWorkMs * 0.80f + workMs * 0.20f;
			}
		}
		if (lastRealRenderNs > 0L) {
			float intervalMs = (endNs - lastRealRenderNs) / 1_000_000.0f;
			if (intervalMs >= 0.5f && intervalMs <= 500.0f) {
				smoothedRealCycleMs = smoothedRealCycleMs * 0.80f + intervalMs * 0.20f;
			}
		}
	}

	public void presentHeldRealFrame(Object nativeMainTarget) {
		IrisCompatBridge.onHeldFrameAfterStartFrame(System.nanoTime());
		if (platform == null || glFailed || nativeMainTarget == null) {
			return;
		}
		if (activeCustomBackend != null) {
			presentHeldRealFrameCustomBackend(nativeMainTarget);
			return;
		}
		if (prevColor == null || currColor == null) {
			return;
		}
		int dstColorId = platform.getColorTextureId(nativeMainTarget);
		if (dstColorId <= 0) {
			return;
		}

		PixelScaleConfig cfg = PixelScaleConfig.get();
		int nativeW = platform.getTargetWidth(nativeMainTarget);
		int nativeH = platform.getTargetHeight(nativeMainTarget);
		lastNativeWidth = nativeW;
		lastNativeHeight = nativeH;

		long passStartNs = System.nanoTime();
		boolean completedCycle = false;
		try (GlStateGuard guard = GlStateGuard.capture(6)) {
			guard.prepareFullscreenPass();
			if (!ensureInitialized()) {
				return;
			}
			int worldW = currColor.getWidth();
			int worldH = currColor.getHeight();
			ensureNativeTargets(cfg, nativeW, nativeH);
			GL30.glBindVertexArray(emptyVao);
			int displayWorldTexId;
			float stepAlpha = 1.0f;
			boolean isInterpolated = false;
			int splitRawTexId;
			if (currentHeldStep < totalHeldSteps && midColor != null && (flowSmoothed != null || staticSceneThisCycle)) {
				stepAlpha = PixelScaleMath.computeFrameAlpha(currentHeldStep, activeFgMultiplier, cfg.lowLatencyFg);
				runInterpolation(cfg, stepAlpha, worldW, worldH);
				displayWorldTexId = midColor.getTextureId();
				isInterpolated = true;
				splitRawTexId = prevColor.getTextureId();
			} else {
				displayWorldTexId = currColor.getTextureId();
				splitRawTexId = currColor.getTextureId();
			}

			presentWorldTextureToNative(
				cfg,
				displayWorldTexId,
				worldW,
				worldH,
				dstColorId,
				nativeW,
				nativeH,
				isInterpolated,
				stepAlpha,
				splitRawTexId
			);

			if (currentHeldStep >= totalHeldSteps && !historySwappedForNextReal) {
				swapHistoryBuffers();
				historySwappedForNextReal = true;
			}
			completedCycle = currentHeldStep >= totalHeldSteps;
			consecutiveFailures = 0;
			recordPassTimeNs(System.nanoTime() - passStartNs);
		} catch (Throwable t) {
			handleTransientGlFailure("held frame presentation", t);
			return;
		}
		if (completedCycle) {
			// Cap desktop OpenGL driver queue depth to 1 real frame in flight so the next runTick()
			// polls fresh mouse/keyboard input immediately after the previous real frame completes on GPU.
			waitAndDeleteRealFrameFence();
		}
		lastEcoFrameNs = System.nanoTime();
	}

	private void populateBackendInputs(
		PixelScaleConfig cfg,
		Object worldTarget,
		Object nativeMainTarget,
		int worldW,
		int worldH,
		int nativeW,
		int nativeH,
		boolean fgAllowed,
		int targetMult,
		float newJitterUvX,
		float newJitterUvY
	) {
		PixelScaleGpuBackend.FrameInputs in = backendInputs;
		in.cfg = cfg;
		in.worldTarget = worldTarget;
		in.nativeMainTarget = nativeMainTarget;
		in.worldW = worldW;
		in.worldH = worldH;
		in.nativeW = nativeW;
		in.nativeH = nativeH;
		in.fgAllowed = fgAllowed;
		in.targetMult = targetMult;
		in.activeFgMultiplier = activeFgMultiplier;
		in.currentHeldStep = currentHeldStep;
		in.totalHeldSteps = totalHeldSteps;
		in.fgHistoryValid = fgHistoryValid;
		in.historyValid = historyValid;
		in.historySwappedForNextReal = historySwappedForNextReal;
		in.staticSceneThisCycle = staticSceneThisCycle;
		in.hasCameraState = hasCameraState;
		in.hasCapturedDepth = hasCapturedDepthThisFrame;
		in.cameraStationary = hasCameraState && PixelScaleMath.isCameraStationary(
			currCamX - prevCamX,
			currCamY - prevCamY,
			currCamZ - prevCamZ,
			prevViewRot,
			currViewRot,
			prevProj,
			currProj
		);
		in.motionBlurIdle = in.cameraStationary && stationaryRealFrames >= 3;
		in.guiScreenOpen = platform.isGuiScreenOpen();
		boolean fallbackReverseZ = (activeCustomBackend != null || !irisShaderActiveCached) && platform.isReverseZ();
		in.isReverseZ = PixelScaleMath.isReverseZProjection(currProj.m32(), fallbackReverseZ);
		in.isZZeroToOne = PixelScaleMath.isZZeroToOneProjection(
			currProj.m22(),
			currProj.m32(),
			irisShaderActiveCached && activeCustomBackend == null,
			platform.isZZeroToOne()
		);
		in.irisShaderActive = irisShaderActiveCached;
		in.realCycleMs = smoothedRealCycleMs;
		in.motionBlurVelocityScale = PixelScaleMath.computeMotionBlurVelocityScale(
			computeRealCameraDtMs(),
			fgAllowed ? targetMult : activeFgMultiplier,
			fgAllowed
		);
		in.jitterUsed = jitterUsedForCurrentFrame;
		in.newJitterUvX = newJitterUvX;
		in.newJitterUvY = newJitterUvY;
		in.currRealJitterUvX = currRealJitterUvX;
		in.currRealJitterUvY = currRealJitterUvY;
		in.prevRealJitterUvX = prevRealJitterUvX;
		in.prevRealJitterUvY = prevRealJitterUvY;
		in.camDx = (float) (currCamX - prevCamX);
		in.camDy = (float) (currCamY - prevCamY);
		in.camDz = (float) (currCamZ - prevCamZ);
		in.currProj = currProj;
		in.currViewRot = currViewRot;
		in.currInvProj = currInvProj;
		in.currInvViewRot = currInvViewRot;
		in.prevViewRot = prevViewRot;
		in.prevProj = prevProj;
		in.prevInvProj = prevInvProj;
		in.prevInvViewRot = prevInvViewRot;
	}

	private void onRealWorldRenderedCustomBackend(Object worldTarget, Object nativeMainTarget) {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		int worldW = platform.getTargetWidth(worldTarget);
		int worldH = platform.getTargetHeight(worldTarget);
		int nativeW = platform.getTargetWidth(nativeMainTarget);
		int nativeH = platform.getTargetHeight(nativeMainTarget);
		if (worldW <= 0 || worldH <= 0 || nativeW <= 0 || nativeH <= 0) {
			return;
		}
		lastWorldWidth = worldW;
		lastWorldHeight = worldH;
		lastNativeWidth = nativeW;
		lastNativeHeight = nativeH;

		int targetMult = resolveTargetMultiplier(cfg);
		boolean fgAllowed = targetMult >= 2;
		boolean needsScale = (worldW != nativeW) || (worldH != nativeH);
		boolean needsNativeAa = !needsScale && cfg.isNativeAaActive();
		boolean needsNativeRcas = cfg.rcasAtNative && cfg.rcasSharpness > 0.001f;
		boolean needsMotionBlur = cfg.isMotionBlurActive();
		if (!fgAllowed && !needsScale && !needsNativeAa && !needsNativeRcas && !needsMotionBlur) {
			clearTemporalHistory();
			hasCameraState = false;
			logPipelineDiagnosticIfChanged(cfg, worldW, worldH, nativeW, nativeH, 1);
			return;
		}

		float newJitterUvX = jitterUsedForCurrentFrame ? (currentJitterPxX / Math.max(1.0f, (float) worldW)) : 0.0f;
		float newJitterUvY = jitterUsedForCurrentFrame ? (currentJitterPxY / Math.max(1.0f, (float) worldH)) : 0.0f;

		if (fgAllowed) {
			activeFgMultiplier = targetMult;
		}
		populateBackendInputs(cfg, worldTarget, nativeMainTarget, worldW, worldH, nativeW, nativeH, fgAllowed, targetMult, newJitterUvX, newJitterUvY);
		backendOutcome.reset();
		long passStartNs = System.nanoTime();
		activeCustomBackend.onRealWorldRendered(backendInputs, backendOutcome);
		long endNs = System.nanoTime();
		if (activeCustomBackend.hasFailed()) {
			glFailed = true;
			return;
		}
		if (!backendOutcome.succeeded) {
			return;
		}
		recordPassTimeNs(endNs - passStartNs);
		currRealJitterUvX = backendOutcome.currRealJitterUvX;
		currRealJitterUvY = backendOutcome.currRealJitterUvY;
		prevRealJitterUvX = backendOutcome.prevRealJitterUvX;
		prevRealJitterUvY = backendOutcome.prevRealJitterUvY;
		staticSceneThisCycle = backendOutcome.staticSceneThisCycle;
		hasValidFlowThisCycle = backendOutcome.hasValidFlow;
		hasValidBackFlowThisCycle = backendOutcome.hasValidBackFlow;
		if (!fgAllowed) {
			totalHeldSteps = 0;
			currentHeldStep = 0;
			fgHistoryValid = false;
			historySwappedForNextReal = false;
		} else {
			totalHeldSteps = backendOutcome.totalHeldSteps;
			currentHeldStep = 0;
			historySwappedForNextReal = backendOutcome.historySwapped;
			fgHistoryValid = true;
		}
		historyValid = true;
		recordRealWorkTime(endNs);
		lastRealRenderNs = endNs;
		lastEcoFrameNs = endNs;
		logPipelineDiagnosticIfChanged(cfg, worldW, worldH, nativeW, nativeH, fgAllowed ? targetMult : 1);
	}

	private void presentHeldRealFrameCustomBackend(Object nativeMainTarget) {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		int nativeW = platform.getTargetWidth(nativeMainTarget);
		int nativeH = platform.getTargetHeight(nativeMainTarget);
		if (nativeW <= 0 || nativeH <= 0) {
			return;
		}
		lastNativeWidth = nativeW;
		lastNativeHeight = nativeH;
		populateBackendInputs(
			cfg,
			nativeMainTarget,
			nativeMainTarget,
			lastWorldWidth,
			lastWorldHeight,
			nativeW,
			nativeH,
			true,
			activeFgMultiplier,
			currRealJitterUvX,
			currRealJitterUvY
		);
		long passStartNs = System.nanoTime();
		boolean swapped = activeCustomBackend.presentHeldRealFrame(backendInputs);
		long endNs = System.nanoTime();
		if (activeCustomBackend.hasFailed()) {
			glFailed = true;
			return;
		}
		recordPassTimeNs(endNs - passStartNs);
		lastEcoFrameNs = endNs;
		if (swapped) {
			historySwappedForNextReal = true;
			prevRealJitterUvX = currRealJitterUvX;
			prevRealJitterUvY = currRealJitterUvY;
		}
	}

	private void buildPyramid(GlTarget2D l0, GlTarget2D l1, GlTarget2D l2) {
		flowDownsample.bind();
		if (l1 != null) {
			downsamplePass(l0, l1, 1.0f);
			downsamplePass(l1, l2, 1.0f);
		} else {
			// Mobile single-pass 4x4 box downsample: 4 bilinear taps at +/-1 full-res texel cover all 16 texels uniformly.
			downsamplePass(l0, l2, 2.0f);
		}
	}

	private void downsamplePass(GlTarget2D src, GlTarget2D dst, float texelScale) {
		dst.bindFramebuffer();
		GL13.glActiveTexture(GL13.GL_TEXTURE0);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, src.getTextureId());
		flowDownsample.setInt("uInputTex", 0);
		flowDownsample.setVec2("uTexelSize", texelScale / src.getWidth(), texelScale / src.getHeight());
		GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
	}

	private void runHybridOpticalFlow(PixelScaleConfig cfg, int worldW, int worldH) {
		boolean isReverseZ = PixelScaleMath.isReverseZProjection(currProj.m32(), !irisShaderActiveCached && platform.isReverseZ());
		boolean isZZeroToOne = PixelScaleMath.isZZeroToOneProjection(currProj.m22(), currProj.m32(), irisShaderActiveCached, platform.isZZeroToOne());
		float dx = (float) (currCamX - prevCamX);
		float dy = (float) (currCamY - prevCamY);
		float dz = (float) (currCamZ - prevCamZ);

		int depthTexId = cfg.useDepthReprojection && hasCameraState
			? resolveOpenGlDepthTextureId(worldW, worldH)
			: 0;
		boolean depthReady = depthTexId > 0;
		boolean mobile = MobileGlCompat.get().glesOrMobileWrapper();

		boolean cameraStationary = hasCameraState && PixelScaleMath.isCameraStationary(
			currCamX - prevCamX,
			currCamY - prevCamY,
			currCamZ - prevCamZ,
			prevViewRot,
			currViewRot,
			prevProj,
			currProj
		);

		flowEst.bind();
		flowEst.setInt("uUseDepthReproj", depthReady ? 1 : 0);
		flowEst.setInt("uUseOpticalFlow", cfg.opticalFlowRefinement ? 1 : 0);
		flowEst.setInt("uIsZZeroToOne", isZZeroToOne ? 1 : 0);
		flowEst.setInt("uIsReverseZ", isReverseZ ? 1 : 0);
		flowEst.setInt("uHasHandMask", (handMaskCurrValid && handMaskPrevValid) ? 1 : 0);
		flowEst.setVec2("uCurrJitterUv", currRealJitterUvX, currRealJitterUvY);
		flowEst.setVec2("uPrevJitterUv", prevRealJitterUvX, prevRealJitterUvY);
		flowEst.setVec3("uCameraDelta", dx, dy, dz);

		currInvProj.get(matScratch);
		flowEst.setMat4("uCurrInvProj", matScratch);
		currInvViewRot.get(matScratch);
		flowEst.setMat4("uCurrInvViewRot", matScratch);
		prevViewRot.get(matScratch);
		flowEst.setMat4("uPrevViewRot", matScratch);
		prevProj.get(matScratch);
		flowEst.setMat4("uPrevProj", matScratch);

		if (depthReady) {
			GL13.glActiveTexture(GL13.GL_TEXTURE2);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexId);
			bindSamplerSafe(2, clampNearestSampler);
			flowEst.setInt("uDepthTex", 2);
		}

		int l2Radius = (cfg.ecoMode || mobile || cameraStationary) ? 1 : 2;
		flowLevel2.bindFramebuffer();
		GL13.glActiveTexture(GL13.GL_TEXTURE0);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, currPyr2.getTextureId());
		GL13.glActiveTexture(GL13.GL_TEXTURE1);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevPyr2.getTextureId());
		flowEst.setInt("uCurrTex", 0);
		flowEst.setInt("uPrevTex", 1);
		flowEst.setInt("uHasParentFlow", 0);
		flowEst.setInt("uSearchRadius", l2Radius);
		flowEst.setVec2("uTexelSize", 1.0f / flowLevel2.getWidth(), 1.0f / flowLevel2.getHeight());
		GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

		GlTarget2D finestFlow = flowLevel2;
		GlTarget2D finestCurrPyr = currPyr2;
		if (!cfg.fastOpticalFlow && !cfg.ecoMode && !mobile && !cameraStationary
			&& flowLevel1 != null && currPyr1 != null && prevPyr1 != null) {
			flowLevel1.bindFramebuffer();
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, currPyr1.getTextureId());
			GL13.glActiveTexture(GL13.GL_TEXTURE1);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevPyr1.getTextureId());
			GL13.glActiveTexture(GL13.GL_TEXTURE3);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, flowLevel2.getTextureId());
			flowEst.setInt("uParentFlowTex", 3);
			flowEst.setInt("uHasParentFlow", 1);
			flowEst.setInt("uSearchRadius", 1);
			flowEst.setVec2("uTexelSize", 1.0f / flowLevel1.getWidth(), 1.0f / flowLevel1.getHeight());
			GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
			finestFlow = flowLevel1;
			finestCurrPyr = currPyr1;
		}
		if (depthReady) {
			bindSamplerSafe(2, 0);
		}

		// Quarter-resolution backward pass (Prev -> Curr) only on non-shader high-FPS desktop frames
		hasValidBackFlowThisCycle = false;
		boolean runBackFlow = backFlowLevel2 != null
			&& !irisShaderActiveCached
			&& !cfg.fastOpticalFlow
			&& !cfg.ecoMode
			&& !mobile
			&& !cameraStationary
			&& smoothedRealCycleMs <= 14.0f;
		if (runBackFlow) {
			backFlowLevel2.bindFramebuffer();
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevPyr2.getTextureId());
			GL13.glActiveTexture(GL13.GL_TEXTURE1);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, currPyr2.getTextureId());
			flowEst.setInt("uUseDepthReproj", 0);
			flowEst.setInt("uCurrTex", 0);
			flowEst.setInt("uPrevTex", 1);
			flowEst.setInt("uHasParentFlow", 0);
			flowEst.setInt("uSearchRadius", 2);
			flowEst.setVec2("uCurrJitterUv", prevRealJitterUvX, prevRealJitterUvY);
			flowEst.setVec2("uPrevJitterUv", currRealJitterUvX, currRealJitterUvY);
			flowEst.setVec3("uCameraDelta", -dx, -dy, -dz);
			prevInvProj.get(matScratch);
			flowEst.setMat4("uCurrInvProj", matScratch);
			prevInvViewRot.get(matScratch);
			flowEst.setMat4("uCurrInvViewRot", matScratch);
			currViewRot.get(matScratch);
			flowEst.setMat4("uPrevViewRot", matScratch);
			currProj.get(matScratch);
			flowEst.setMat4("uPrevProj", matScratch);
			flowEst.setVec2("uTexelSize", 1.0f / backFlowLevel2.getWidth(), 1.0f / backFlowLevel2.getHeight());
			GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
			hasValidBackFlowThisCycle = true;
		}

		flowSmooth.bind();
		flowSmoothed.bindFramebuffer();
		GL13.glActiveTexture(GL13.GL_TEXTURE0);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, finestFlow.getTextureId());
		GL13.glActiveTexture(GL13.GL_TEXTURE1);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, finestCurrPyr.getTextureId());
		flowSmooth.setInt("uFlowTex", 0);
		flowSmooth.setInt("uCurrTex", 1);
		flowSmooth.setInt("uHasBackFlow", hasValidBackFlowThisCycle ? 1 : 0);
		if (hasValidBackFlowThisCycle) {
			GL13.glActiveTexture(GL13.GL_TEXTURE2);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, backFlowLevel2.getTextureId());
			flowSmooth.setInt("uBackFlowTex", 2);
		}
		flowSmooth.setVec2("uFlowTexelSize", 1.0f / finestFlow.getWidth(), 1.0f / finestFlow.getHeight());
		GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
	}

	private void runInterpolation(PixelScaleConfig cfg, float alpha, int worldW, int worldH) {
		flowInterpolate.bind();
		midColor.bindFramebuffer();

		GL13.glActiveTexture(GL13.GL_TEXTURE0);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevColor.getTextureId());
		GL13.glActiveTexture(GL13.GL_TEXTURE1);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, currColor.getTextureId());

		flowInterpolate.setInt("uPrevTex", 0);
		flowInterpolate.setInt("uCurrTex", 1);
		flowInterpolate.setVec2("uTexelSize", 1.0f / Math.max(1, worldW), 1.0f / Math.max(1, worldH));
		flowInterpolate.setVec2("uCurrJitterUv", currRealJitterUvX, currRealJitterUvY);
		flowInterpolate.setVec2("uPrevJitterUv", prevRealJitterUvX, prevRealJitterUvY);
		flowInterpolate.setFloat("uAlpha", alpha);
		flowInterpolate.setFloat("uConfidenceStrength", cfg.flowConfidenceStrength);
		flowInterpolate.setInt("uStaticSceneBlend", staticSceneThisCycle ? 1 : 0);
		flowInterpolate.setInt("uDebugFlow", cfg.debugShowMotionVectors ? 1 : 0);
		boolean skipSubTexelSharpen = cfg.isRenderScaleModified()
			|| cfg.isNativeAaActive()
			|| (cfg.rcasAtNative && cfg.rcasSharpness > 0.001f);
		flowInterpolate.setInt("uSkipSubTexelSharpen", skipSubTexelSharpen ? 1 : 0);

		if (!staticSceneThisCycle && flowSmoothed != null) {
			GL13.glActiveTexture(GL13.GL_TEXTURE2);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, flowSmoothed.getTextureId());
			flowInterpolate.setInt("uFlowTex", 2);
		}
		boolean bindBack = !staticSceneThisCycle && hasValidBackFlowThisCycle && backFlowLevel2 != null;
		flowInterpolate.setInt("uHasBackFlow", bindBack ? 1 : 0);
		if (bindBack) {
			GL13.glActiveTexture(GL13.GL_TEXTURE3);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, backFlowLevel2.getTextureId());
			flowInterpolate.setInt("uBackFlowTex", 3);
		}
		boolean bindHand = !staticSceneThisCycle && handMaskCurrValid && handMaskPrevValid
			&& handMaskCurr != null && handMaskPrev != null;
		flowInterpolate.setInt("uHasHandMask", bindHand ? 1 : 0);
		if (bindHand) {
			GL13.glActiveTexture(GL13.GL_TEXTURE4);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, handMaskCurr.getTextureId());
			GL13.glActiveTexture(GL13.GL_TEXTURE5);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, handMaskPrev.getTextureId());
			flowInterpolate.setInt("uHandMaskCurrTex", 4);
			flowInterpolate.setInt("uHandMaskPrevTex", 5);
		}

		GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
	}

	private void presentWorldTextureToNative(
		PixelScaleConfig cfg,
		int worldTexId,
		int worldW,
		int worldH,
		int nativeColorTexId,
		int nativeW,
		int nativeH,
		boolean isInterpolatedStep,
		float stepAlpha,
		int splitRawTexId
	) {
		boolean needsScale = (worldW != nativeW) || (worldH != nativeH);
		boolean isSupersampling = (worldW > nativeW) || (worldH > nativeH);
		boolean needsNativeAa = !needsScale && cfg.isNativeAaActive();
		boolean needsNativeRcas = (cfg.rcasAtNative || cfg.isRenderScaleModified()) && cfg.rcasSharpness > 0.001f;
		boolean guiOpen = platform != null && platform.isGuiScreenOpen();
		boolean needsMotionBlur = cfg.isMotionBlurActive()
			&& !guiOpen
			&& !staticSceneThisCycle
			&& stationaryRealFrames < 3
			&& motionBlurProgram != null
			&& motionBlurTarget != null;
		boolean runRcas = (needsScale || needsNativeAa)
			? (cfg.rcasSharpness > 0.001f)
			: needsNativeRcas;
		if (!needsScale && !needsNativeAa && !needsNativeRcas && !needsMotionBlur
			&& worldTexId == nativeColorTexId && !cfg.splitScreenCompare) {
			return;
		}

		boolean scratchDrawAttached = false;

		float easuJitterUvX = (isInterpolatedStep || isSupersampling) ? 0.0f : currRealJitterUvX;
		float easuJitterUvY = (isInterpolatedStep || isSupersampling) ? 0.0f : currRealJitterUvY;

		int stageTexId = worldTexId;
		int stageW = worldW;
		int stageH = worldH;

		// Stage 1: Spatial Resampling / Sub-Pixel Unjitter (Upscale < 100%, Supersample > 100%, or Native AA 100%)
		if (needsScale || needsNativeAa) {
			fsrEasu.bind();
			fsrIntermediate.bindFramebuffer();
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, stageTexId);
			bindSamplerSafe(0, isSupersampling ? clampLinearSampler : clampNearestSampler);
			fsrEasu.setInt("uInputTex", 0);
			fsrEasu.setVec2("uInputSize", (float) worldW, (float) worldH);
			fsrEasu.setVec2("uOutputSize", (float) nativeW, (float) nativeH);
			fsrEasu.setVec2("uJitterOffset", easuJitterUvX, easuJitterUvY);
			GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
			bindSamplerSafe(0, 0);

			stageTexId = fsrIntermediate.getTextureId();
			stageW = nativeW;
			stageH = nativeH;

			// Stage 2: Temporal Super-Resolution / Native AA Accumulation (skip on SSAA >100% to preserve razor-sharp spatial samples)
			if (!isSupersampling
				&& cfg.upscaleMode.isTemporal()
				&& fsrHistoryPrev != null
				&& fsrHistoryCurr != null) {
				runTemporalUpscaler(cfg, stageTexId, worldTexId, nativeW, nativeH, worldW, worldH, isInterpolatedStep, stepAlpha);
				GlTarget2D tmp = fsrHistoryPrev;
				fsrHistoryPrev = fsrHistoryCurr;
				fsrHistoryCurr = tmp;
				fsrHistoryValid = true;
				stageTexId = fsrHistoryPrev.getTextureId();
			} else {
				fsrHistoryValid = false;
			}
		}

		// Stage 3: Per-Pixel Hand-Protected Motion Blur (writes directly to native FBO when RCAS is off)
		if (needsMotionBlur) {
			boolean mbDirectToNative = !runRcas && stageTexId != nativeColorTexId;
			if (mbDirectToNative) {
				attachScratchDrawColor(nativeColorTexId);
				scratchDrawAttached = true;
			}
			runMotionBlurPass(
				cfg,
				stageTexId,
				mbDirectToNative ? scratchDrawFbo : motionBlurTarget.getFboId(),
				nativeW,
				nativeH
			);
			stageTexId = mbDirectToNative ? nativeColorTexId : motionBlurTarget.getTextureId();
			stageW = nativeW;
			stageH = nativeH;
		}

		// Stage 4: Final RCAS Sharpening or Direct Blit into Native World Target
		if (runRcas) {
			if (stageTexId == nativeColorTexId && fsrIntermediate != null) {
				GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchReadFbo);
				GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, stageTexId, 0);
				fsrIntermediate.copyFromFbo(scratchReadFbo, nativeW, nativeH);
				GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchReadFbo);
				GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
				stageTexId = fsrIntermediate.getTextureId();
			}
			if (!scratchDrawAttached) {
				attachScratchDrawColor(nativeColorTexId);
				scratchDrawAttached = true;
			} else {
				GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, scratchDrawFbo);
			}
			GL11.glViewport(0, 0, nativeW, nativeH);
			fsrRcas.bind();
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, stageTexId);
			bindSamplerSafe(0, clampNearestSampler);
			fsrRcas.setInt("uInputTex", 0);
			fsrRcas.setFloat("uSharpness", cfg.rcasSharpness);
			GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
		} else if (stageTexId != nativeColorTexId) {
			if (!scratchDrawAttached) {
				attachScratchDrawColor(nativeColorTexId);
				scratchDrawAttached = true;
			}
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchReadFbo);
			GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, stageTexId, 0);
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, scratchDrawFbo);
			GL30.glBlitFramebuffer(0, 0, stageW, stageH, 0, 0, nativeW, nativeH, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchReadFbo);
			GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
		}

		// Live Split-Screen Comparison: Left = Raw Native OFF (1x FPS, unscaled/unsharpened/no blur), Right = PixelScale ON
		if (cfg.splitScreenCompare && splitRawTexId > 0 && splitRawTexId != nativeColorTexId) {
			if (!scratchDrawAttached) {
				attachScratchDrawColor(nativeColorTexId);
				scratchDrawAttached = true;
			}
			int splitNativeX = PixelScaleMath.computeSplitPixelX(nativeW, cfg.splitScreenPosition);
			int splitSrcW = (splitRawNativeBackup != null && splitRawTexId == splitRawNativeBackup.getTextureId()) ? nativeW : worldW;
			int splitSrcH = (splitRawNativeBackup != null && splitRawTexId == splitRawNativeBackup.getTextureId()) ? nativeH : worldH;
			int splitSrcX = PixelScaleMath.computeSplitPixelX(splitSrcW, cfg.splitScreenPosition);
			bindSamplerSafe(0, 0);
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchReadFbo);
			GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, splitRawTexId, 0);
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, scratchDrawFbo);
			GL30.glBlitFramebuffer(0, 0, splitSrcX, splitSrcH, 0, 0, splitNativeX, nativeH, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, scratchReadFbo);
			GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
		}

		bindSamplerSafe(0, 0);
		if (scratchDrawAttached) {
			GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, scratchDrawFbo);
			GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
		}
	}

	private void attachScratchDrawColor(int nativeColorTexId) {
		GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, scratchDrawFbo);
		GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, nativeColorTexId, 0);
	}

	private void runMotionBlurPass(PixelScaleConfig cfg, int inputTexId, int dstFboId, int nativeW, int nativeH) {
		boolean hasFlow = hasValidFlowThisCycle && flowSmoothed != null && !staticSceneThisCycle;
		int depthTexId = (historyValid && hasCameraState) ? resolveOpenGlDepthTextureId(0, 0) : 0;
		boolean depthReady = depthTexId > 0;
		boolean bindHand = handMaskCurrValid && handMaskCurr != null;
		float velocityScale = PixelScaleMath.computeMotionBlurVelocityScale(
			computeRealCameraDtMs(),
			activeFgMultiplier,
			fgHistoryValid && activeFgMultiplier >= 2
		);

		motionBlurProgram.bind();
		GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, dstFboId);
		GL11.glViewport(0, 0, nativeW, nativeH);

		GL13.glActiveTexture(GL13.GL_TEXTURE0);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, inputTexId);
		bindSamplerSafe(0, clampLinearSampler);
		motionBlurProgram.setInt("uInputTex", 0);
		motionBlurProgram.setFloat("uStrength", cfg.motionBlurStrength);
		motionBlurProgram.setFloat("uVelocityScale", velocityScale);
		motionBlurProgram.setInt("uHasFlowTex", hasFlow ? 1 : 0);
		motionBlurProgram.setInt("uUseDepthReproj", depthReady ? 1 : 0);
		motionBlurProgram.setInt("uHasHandMask", bindHand ? 1 : 0);

		if (hasFlow) {
			GL13.glActiveTexture(GL13.GL_TEXTURE1);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, flowSmoothed.getTextureId());
			bindSamplerSafe(1, clampLinearSampler);
			motionBlurProgram.setInt("uFlowTex", 1);
		}
		if (depthReady) {
			boolean isReverseZ = PixelScaleMath.isReverseZProjection(currProj.m32(), !irisShaderActiveCached && platform.isReverseZ());
			boolean isZZeroToOne = PixelScaleMath.isZZeroToOneProjection(currProj.m22(), currProj.m32(), irisShaderActiveCached, platform.isZZeroToOne());
			GL13.glActiveTexture(GL13.GL_TEXTURE2);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexId);
			bindSamplerSafe(2, clampNearestSampler);
			motionBlurProgram.setInt("uDepthTex", 2);
			motionBlurProgram.setInt("uIsZZeroToOne", isZZeroToOne ? 1 : 0);
			motionBlurProgram.setInt("uIsReverseZ", isReverseZ ? 1 : 0);
			motionBlurProgram.setVec3(
				"uCameraDelta",
				(float) (currCamX - prevCamX),
				(float) (currCamY - prevCamY),
				(float) (currCamZ - prevCamZ)
			);
			currInvProj.get(matScratch);
			motionBlurProgram.setMat4("uCurrInvProj", matScratch);
			currInvViewRot.get(matScratch);
			motionBlurProgram.setMat4("uCurrInvViewRot", matScratch);
			prevViewRot.get(matScratch);
			motionBlurProgram.setMat4("uPrevViewRot", matScratch);
			prevProj.get(matScratch);
			motionBlurProgram.setMat4("uPrevProj", matScratch);
		}
		if (bindHand) {
			GL13.glActiveTexture(GL13.GL_TEXTURE3);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, handMaskCurr.getTextureId());
			bindSamplerSafe(3, clampLinearSampler);
			motionBlurProgram.setInt("uHandMaskTex", 3);
		}
		GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
		bindSamplerSafe(0, 0);
		bindSamplerSafe(1, 0);
		bindSamplerSafe(2, 0);
		bindSamplerSafe(3, 0);
	}

	private void runTemporalUpscaler(
		PixelScaleConfig cfg,
		int currentEasuTexId,
		int rawWorldTexId,
		int nativeW,
		int nativeH,
		int worldW,
		int worldH,
		boolean isInterpolatedStep,
		float stepAlpha
	) {
		boolean isXess = (cfg.upscaleMode == PixelScaleConfig.UpscaleMode.XESS_TEMPORAL) && (xessTemporal != null);
		GlShaderProgram prog = isXess ? xessTemporal : fsrTemporal;
		boolean hasFlow = hasValidFlowThisCycle && flowSmoothed != null;
		int depthTexId = (cfg.useDepthReprojection && historyValid && hasCameraState)
			? resolveOpenGlDepthTextureId(0, 0)
			: 0;
		boolean depthReady = depthTexId > 0;

		prog.bind();
		fsrHistoryCurr.bindFramebuffer();

		GL13.glActiveTexture(GL13.GL_TEXTURE0);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, currentEasuTexId);
		GL13.glActiveTexture(GL13.GL_TEXTURE1);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, fsrHistoryPrev.getTextureId());

		prog.setInt("uCurrentEasuTex", 0);
		prog.setInt("uHistoryTex", 1);
		prog.setVec2("uOutputSize", (float) nativeW, (float) nativeH);
		if (isXess) {
			GL13.glActiveTexture(GL13.GL_TEXTURE4);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, rawWorldTexId);
			bindSamplerSafe(4, clampNearestSampler);
			prog.setInt("uRawWorldTex", 4);
			prog.setVec2("uInputSize", (float) worldW, (float) worldH);
		}
		prog.setInt("uHasHistory", fsrHistoryValid ? 1 : 0);
		prog.setInt("uHasFlowTex", hasFlow ? 1 : 0);
		prog.setInt("uUseDepthReproj", depthReady ? 1 : 0);
		prog.setInt("uIsInterpolatedStep", isInterpolatedStep ? 1 : 0);
		prog.setInt("uJitterActive", jitterUsedForCurrentFrame ? 1 : 0);
		prog.setFloat("uAlpha", stepAlpha);
		float stepDelta = hasValidFlowThisCycle ? (1.0f / Math.max(1, activeFgMultiplier)) : 1.0f;
		prog.setFloat("uStepDelta", stepDelta);
		// uCurrentEasuTex is already unjittered inside fsrEasu; xessTemporal also samples uRawWorldTex directly
		float rawJitterUvX = (isXess && !isInterpolatedStep) ? currRealJitterUvX : 0.0f;
		float rawJitterUvY = (isXess && !isInterpolatedStep) ? currRealJitterUvY : 0.0f;
		prog.setVec2("uJitterOffset", rawJitterUvX, rawJitterUvY);
		prog.setFloat("uReactiveStrength", cfg.flowConfidenceStrength);

		boolean bindHand = handMaskCurrValid && handMaskCurr != null;
		prog.setInt("uHasHandMask", bindHand ? 1 : 0);
		if (bindHand) {
			GL13.glActiveTexture(GL13.GL_TEXTURE5);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, handMaskCurr.getTextureId());
			prog.setInt("uHandMaskTex", 5);
		}

		if (hasFlow) {
			GL13.glActiveTexture(GL13.GL_TEXTURE2);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, flowSmoothed.getTextureId());
			prog.setInt("uFlowTex", 2);
		}
		if (depthReady) {
			boolean isReverseZ = PixelScaleMath.isReverseZProjection(currProj.m32(), !irisShaderActiveCached && platform.isReverseZ());
			boolean isZZeroToOne = PixelScaleMath.isZZeroToOneProjection(currProj.m22(), currProj.m32(), irisShaderActiveCached, platform.isZZeroToOne());
			GL13.glActiveTexture(GL13.GL_TEXTURE3);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexId);
			bindSamplerSafe(3, clampNearestSampler);
			prog.setInt("uDepthTex", 3);
			prog.setInt("uIsZZeroToOne", isZZeroToOne ? 1 : 0);
			prog.setInt("uIsReverseZ", isReverseZ ? 1 : 0);
			prog.setVec3(
				"uCameraDelta",
				(float) (currCamX - prevCamX),
				(float) (currCamY - prevCamY),
				(float) (currCamZ - prevCamZ)
			);
			currInvProj.get(matScratch);
			prog.setMat4("uCurrInvProj", matScratch);
			currInvViewRot.get(matScratch);
			prog.setMat4("uCurrInvViewRot", matScratch);
			prevViewRot.get(matScratch);
			prog.setMat4("uPrevViewRot", matScratch);
			prevProj.get(matScratch);
			prog.setMat4("uPrevProj", matScratch);
		}

		GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
		if (depthReady) {
			bindSamplerSafe(3, 0);
		}
		if (isXess) {
			bindSamplerSafe(4, 0);
		}
	}

	private void swapHistoryBuffers() {
		GlTarget2D tmp = prevColor; prevColor = currColor; currColor = tmp;
		tmp = prevPyr1; prevPyr1 = currPyr1; currPyr1 = tmp;
		tmp = prevPyr2; prevPyr2 = currPyr2; currPyr2 = tmp;
		tmp = handMaskPrev; handMaskPrev = handMaskCurr; handMaskCurr = tmp;
		handMaskPrevValid = handMaskCurrValid;
		handMaskCurrValid = false;
		prevRealJitterUvX = currRealJitterUvX;
		prevRealJitterUvY = currRealJitterUvY;
	}

	private boolean ensureInitialized() {
		if (initialized) {
			return true;
		}
		if (glFailed) {
			return false;
		}
		if (!isOpenGlContextCurrent()) {
			glFailed = true;
			return false;
		}
		try {
			MobileGlCompat.Profile compat = MobileGlCompat.get();
			if (compat.gl4es()) {
				glFatalInitFailed = true;
				glFailed = true;
				PixelScaleLog.LOGGER.warn("PixelScale detected GL4ES (OpenGL ES 2.0 / fake GL 2.1); safely running in passthrough. Switch renderer to MobileGlues or LTW.");
				return false;
			}
			String vert = "/assets/pixelscale/shaders/fullscreen.vert";
			fsrEasu = GlShaderProgram.loadFromResources(vert, "/assets/pixelscale/shaders/fsr_easu.frag");
			fsrTemporal = GlShaderProgram.loadFromResources(vert, "/assets/pixelscale/shaders/fsr_temporal.frag");
			xessTemporal = GlShaderProgram.loadFromResources(vert, "/assets/pixelscale/shaders/xess_temporal.frag");
			fsrRcas = GlShaderProgram.loadFromResources(vert, "/assets/pixelscale/shaders/fsr_rcas.frag");
			flowDownsample = GlShaderProgram.loadFromResources(vert, "/assets/pixelscale/shaders/flow_downsample.frag");
			flowEst = GlShaderProgram.loadFromResources(vert, "/assets/pixelscale/shaders/flow_est.frag");
			flowSmooth = GlShaderProgram.loadFromResources(vert, "/assets/pixelscale/shaders/flow_smooth.frag");
			flowInterpolate = GlShaderProgram.loadFromResources(vert, "/assets/pixelscale/shaders/flow_interpolate.frag");
			handMaskProgram = GlShaderProgram.loadFromResources(vert, "/assets/pixelscale/shaders/hand_mask.frag");
			motionBlurProgram = GlShaderProgram.loadFromResources(vert, "/assets/pixelscale/shaders/motion_blur.frag");
			int maxTex = GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE);
			if (maxTex >= 2048) {
				cachedMaxTextureSize = maxTex;
			}

			emptyVao = GL30.glGenVertexArrays();
			fullscreenVbo = GL15.glGenBuffers();
			GL30.glBindVertexArray(emptyVao);
			GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, fullscreenVbo);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				FloatBuffer tri = stack.floats(-1.0f, -1.0f, 3.0f, -1.0f, -1.0f, 3.0f);
				GL15.glBufferData(GL15.GL_ARRAY_BUFFER, tri, GL15.GL_STATIC_DRAW);
			}
			GL20.glEnableVertexAttribArray(0);
			GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 0, 0L);
			GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
			GL30.glBindVertexArray(0);

			scratchReadFbo = GL30.glGenFramebuffers();
			scratchDepthReadFbo = GL30.glGenFramebuffers();
			if (!compat.glesOrMobileWrapper()) {
				GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, scratchDepthReadFbo);
				GL11.glDrawBuffer(GL11.GL_NONE);
				GL11.glReadBuffer(GL11.GL_NONE);
				GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
			}
			scratchDrawFbo = GL30.glGenFramebuffers();
			if (MobileGlCompat.canUseSamplerObjects()) {
				try {
					clampNearestSampler = GL33.glGenSamplers();
					GL33.glSamplerParameteri(clampNearestSampler, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
					GL33.glSamplerParameteri(clampNearestSampler, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
					GL33.glSamplerParameteri(clampNearestSampler, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
					GL33.glSamplerParameteri(clampNearestSampler, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
					clampLinearSampler = GL33.glGenSamplers();
					GL33.glSamplerParameteri(clampLinearSampler, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
					GL33.glSamplerParameteri(clampLinearSampler, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
					GL33.glSamplerParameteri(clampLinearSampler, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
					GL33.glSamplerParameteri(clampLinearSampler, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
				} catch (Throwable samplerErr) {
					MobileGlCompat.markSamplerObjectsBroken();
					clampNearestSampler = 0;
					clampLinearSampler = 0;
				}
			}
			if (!runInitRenderSelfTest()) {
				glFatalInitFailed = true;
				glFailed = true;
				PixelScaleLog.LOGGER.error("PixelScale OpenGL render self-test produced black/invalid output; safely falling back to passthrough.");
				close();
				return false;
			}
			float16FlowSupported = probeRgba16fRenderable();
			if (!float16FlowSupported) {
				PixelScaleLog.LOGGER.warn("PixelScale GPU/wrapper does not support RGBA16F FBO rendering; Frame Generation disabled, upscaling/RCAS remain active.");
			}
			initialized = true;
			PixelScaleLog.LOGGER.info(
				"PixelScale OpenGL shaders initialized (mobileWrapper={}, samplers={}, rgba16f={}).",
				compat.glesOrMobileWrapper(),
				MobileGlCompat.canUseSamplerObjects(),
				float16FlowSupported
			);
			return true;
		} catch (Exception e) {
			glFatalInitFailed = true;
			glFailed = true;
			PixelScaleLog.LOGGER.error("PixelScale failed to initialize OpenGL shaders; falling back to passthrough.", e);
			close();
			return false;
		}
	}

	/**
	 * One-time 4x4 render + blit + pixel readback self-test executed strictly during initialization (zero per-frame cost).
	 * Guarantees that broken mobile wrappers (LTW / GL4ES / driver bugs) never trap the player on a black 3D viewport.
	 */
	private boolean runInitRenderSelfTest() {
		GlTarget2D src = null;
		GlTarget2D dst = null;
		float prevR = 0.0f, prevG = 0.0f, prevB = 0.0f, prevA = 0.0f;
		int prevPackAlign = 4;
		int prevPackBuf = 0;
		boolean restoredClear = false;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			while (GL11.glGetError() != GL11.GL_NO_ERROR) {
				// Clear stale GL errors from Minecraft / other mods before probing
			}
			FloatBuffer prevClear = stack.mallocFloat(4);
			GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, prevClear);
			prevR = prevClear.get(0);
			prevG = prevClear.get(1);
			prevB = prevClear.get(2);
			prevA = prevClear.get(3);
			restoredClear = true;
			prevPackAlign = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
			try {
				prevPackBuf = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
			} catch (Throwable ignored) {
				prevPackBuf = 0;
			}

			src = GlTarget2D.createRgba8(4, 4);
			dst = GlTarget2D.createRgba8(4, 4);

			src.bindFramebuffer();
			GL11.glClearColor(64.0f / 255.0f, 128.0f / 255.0f, 192.0f / 255.0f, 1.0f);
			GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);

			GL30.glBindVertexArray(emptyVao);
			dst.bindFramebuffer();
			fsrRcas.bind();
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, src.getTextureId());
			bindSamplerSafe(0, clampNearestSampler);
			fsrRcas.setInt("uInputTex", 0);
			fsrRcas.setFloat("uSharpness", 0.0f);
			GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
			bindSamplerSafe(0, 0);

			// Also validate glBlitFramebuffer on RGBA8 FBOs (used to capture currColor and present when RCAS is off)
			src.bindFramebuffer();
			GL11.glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
			GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
			src.copyFromFbo(dst.getFboId(), 4, 4);

			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, src.getFboId());
			GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
			if (prevPackBuf != 0) {
				GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
			}
			ByteBuffer px = stack.malloc(4);
			GL11.glReadPixels(2, 2, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
			int err = GL11.glGetError();
			int r = px.get(0) & 0xFF;
			int g = px.get(1) & 0xFF;
			int b = px.get(2) & 0xFF;
			boolean ok = MobileGlCompat.isSelfTestPixelValid(r, g, b, err);
			if (!ok) {
				PixelScaleLog.LOGGER.error(
					"PixelScale OpenGL init self-test failed: expected RGB~(64,128,192), got ({},{},{}) glError=0x{}.",
					r, g, b, Integer.toHexString(err)
				);
			}
			return ok;
		} catch (Throwable t) {
			PixelScaleLog.LOGGER.error("PixelScale OpenGL init self-test threw an exception.", t);
			return false;
		} finally {
			if (restoredClear) {
				GL11.glClearColor(prevR, prevG, prevB, prevA);
			}
			GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, prevPackAlign);
			if (prevPackBuf != 0) {
				try {
					GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPackBuf);
				} catch (Throwable ignored) {
				}
			}
			GL30.glBindVertexArray(0);
			GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
			closeQuietly(src);
			closeQuietly(dst);
			while (GL11.glGetError() != GL11.GL_NO_ERROR) {
				// Leave clean GL error state
			}
		}
	}

	private boolean probeRgba16fRenderable() {
		GlTarget2D probe = null;
		try {
			while (GL11.glGetError() != GL11.GL_NO_ERROR) {
			}
			probe = GlTarget2D.createRgba16f(4, 4);
			probe.bindFramebuffer();
			int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
			int err = GL11.glGetError();
			return status == GL30.GL_FRAMEBUFFER_COMPLETE && err == GL11.GL_NO_ERROR;
		} catch (Throwable t) {
			return false;
		} finally {
			GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
			closeQuietly(probe);
			while (GL11.glGetError() != GL11.GL_NO_ERROR) {
			}
		}
	}

	private void ensureWorldTargets(int w, int h) {
		if (!PixelScaleMath.needsTargetResize(allocWorldWidth, allocWorldHeight, w, h, prevColor != null && currDepth != null)) {
			return;
		}

		int w2 = Math.max(1, w / 2);
		int h2 = Math.max(1, h / 2);
		int w4 = Math.max(1, w / 4);
		int h4 = Math.max(1, h / 4);
		boolean mobile = MobileGlCompat.get().glesOrMobileWrapper();

		prevColor = ensureTarget(prevColor, w, h, false);
		currColor = ensureTarget(currColor, w, h, false);
		midColor = ensureTarget(midColor, w, h, false);
		if (currDepth == null) {
			currDepth = new GlDepthTarget2D(w, h);
		} else {
			currDepth.ensureSize(w, h);
		}

		if (mobile) {
			closeQuietly(prevPyr1); prevPyr1 = null;
			closeQuietly(currPyr1); currPyr1 = null;
		} else {
			prevPyr1 = ensureTarget(prevPyr1, w2, h2, false);
			currPyr1 = ensureTarget(currPyr1, w2, h2, false);
		}
		prevPyr2 = ensureTarget(prevPyr2, w4, h4, false);
		currPyr2 = ensureTarget(currPyr2, w4, h4, false);

		flowLevel2 = ensureTarget(flowLevel2, w4, h4, true);
		if (mobile) {
			closeQuietly(flowLevel1); flowLevel1 = null;
			closeQuietly(backFlowLevel2); backFlowLevel2 = null;
		} else {
			flowLevel1 = ensureTarget(flowLevel1, w2, h2, true);
			backFlowLevel2 = ensureTarget(backFlowLevel2, w4, h4, true);
		}
		flowSmoothed = ensureTarget(flowSmoothed, mobile ? w4 : w2, mobile ? h4 : h2, true);
		handMaskPrev = ensureTarget(handMaskPrev, w, h, false);
		handMaskCurr = ensureTarget(handMaskCurr, w, h, false);

		allocWorldWidth = w;
		allocWorldHeight = h;
		deleteRealFrameFence();
		lastEcoFrameNs = 0L;
		historyValid = false;
		fgHistoryValid = false;
		historySwappedForNextReal = false;
		hasValidFlowThisCycle = false;
		hasValidBackFlowThisCycle = false;
		staticSceneThisCycle = false;
		handMaskCurrValid = false;
		handMaskPrevValid = false;
		totalHeldSteps = 0;
		currentHeldStep = 0;
	}

	private void ensureNativeTargets(PixelScaleConfig cfg, int nativeW, int nativeH) {
		float scale = cfg.getEffectiveRenderScale();
		boolean isDownscale = cfg.isUpscalingActive() && scale < 0.995f;
		boolean isSupersample = cfg.isUpscalingActive() && scale > 1.005f;
		boolean needTemporal = (isDownscale || cfg.isNativeAaActive()) && cfg.upscaleMode.isTemporal();
		boolean needIntermediate = isDownscale || isSupersample || needTemporal
			|| ((cfg.rcasAtNative || cfg.isRenderScaleModified()) && cfg.rcasSharpness > 0.001f);
		boolean needMotionBlur = cfg.isMotionBlurActive();

		if (!needIntermediate && !needMotionBlur) {
			closeQuietly(fsrIntermediate); fsrIntermediate = null;
			closeQuietly(fsrHistoryPrev); fsrHistoryPrev = null;
			closeQuietly(fsrHistoryCurr); fsrHistoryCurr = null;
			closeQuietly(motionBlurTarget); motionBlurTarget = null;
			fsrHistoryValid = false;
			allocNativeWidth = 0;
			allocNativeHeight = 0;
			return;
		}
		if (!needIntermediate) {
			closeQuietly(fsrIntermediate); fsrIntermediate = null;
		}
		if (!needTemporal) {
			closeQuietly(fsrHistoryPrev); fsrHistoryPrev = null;
			closeQuietly(fsrHistoryCurr); fsrHistoryCurr = null;
			fsrHistoryValid = false;
		}
		if (!needMotionBlur) {
			closeQuietly(motionBlurTarget); motionBlurTarget = null;
		}

		boolean sizeChanged = (allocNativeWidth != nativeW || allocNativeHeight != nativeH);
		if (needIntermediate && (fsrIntermediate == null || sizeChanged)) {
			fsrIntermediate = ensureTarget(fsrIntermediate, nativeW, nativeH, false);
		}
		if (needTemporal && (fsrHistoryPrev == null || fsrHistoryCurr == null || sizeChanged)) {
			fsrHistoryPrev = ensureTarget(fsrHistoryPrev, nativeW, nativeH, false);
			fsrHistoryCurr = ensureTarget(fsrHistoryCurr, nativeW, nativeH, false);
			fsrHistoryValid = false;
		}
		if (needMotionBlur && (motionBlurTarget == null || sizeChanged)) {
			motionBlurTarget = ensureTarget(motionBlurTarget, nativeW, nativeH, false);
		}
		allocNativeWidth = nativeW;
		allocNativeHeight = nativeH;
	}

	private boolean hasAllocatedGpuTargets() {
		if (activeCustomBackend != null && activeCustomBackend.hasAllocatedTargets()) {
			return true;
		}
		if (platform != null && platform.getGpuBackend() != null && platform.getGpuBackend().hasAllocatedTargets()) {
			return true;
		}
		return scaledWorldTarget != null
			|| prevColor != null
			|| currColor != null
			|| midColor != null
			|| currDepth != null
			|| fsrIntermediate != null
			|| fsrHistoryPrev != null
			|| fsrHistoryCurr != null
			|| motionBlurTarget != null;
	}

	private void releaseUnusedGpuResources(PixelScaleConfig cfg) {
		if (activeCustomBackend != null) {
			activeCustomBackend.releaseUnusedResources(cfg);
		} else if (platform != null && platform.getGpuBackend() != null) {
			platform.getGpuBackend().releaseUnusedResources(cfg);
		}
		if (!cfg.isRenderScaleModified() && scaledWorldTarget != null && platform != null) {
			platform.destroyScaledWorldTarget(scaledWorldTarget);
			scaledWorldTarget = null;
		}
		if (!cfg.isUpscalingActive()) {
			if (fsrHistoryPrev != null || fsrHistoryCurr != null) {
				closeQuietly(fsrHistoryPrev); fsrHistoryPrev = null;
				closeQuietly(fsrHistoryCurr); fsrHistoryCurr = null;
				fsrHistoryValid = false;
			}
			if (!(cfg.rcasAtNative && cfg.rcasSharpness > 0.001f) && fsrIntermediate != null) {
				closeQuietly(fsrIntermediate); fsrIntermediate = null;
				if (motionBlurTarget == null) {
					allocNativeWidth = 0;
					allocNativeHeight = 0;
				}
			}
		} else if (!cfg.upscaleMode.isTemporal()
			&& (fsrHistoryPrev != null || fsrHistoryCurr != null)) {
			closeQuietly(fsrHistoryPrev); fsrHistoryPrev = null;
			closeQuietly(fsrHistoryCurr); fsrHistoryCurr = null;
			fsrHistoryValid = false;
		}

		if (!cfg.isMotionBlurActive() && motionBlurTarget != null) {
			closeQuietly(motionBlurTarget);
			motionBlurTarget = null;
		}
		if (!cfg.splitScreenCompare && splitRawNativeBackup != null) {
			closeQuietly(splitRawNativeBackup);
			splitRawNativeBackup = null;
		}
		if (!cfg.isFrameGenActive() && prevColor != null) {
			releaseFrameGenTargets();
		}
	}

	private void releaseFrameGenTargets() {
		deleteRealFrameFence();
		lastEcoFrameNs = 0L;
		closeQuietly(prevColor); prevColor = null;
		closeQuietly(currColor); currColor = null;
		closeQuietly(midColor); midColor = null;
		closeQuietly(prevPyr1); prevPyr1 = null;
		closeQuietly(prevPyr2); prevPyr2 = null;
		closeQuietly(currPyr1); currPyr1 = null;
		closeQuietly(currPyr2); currPyr2 = null;
		closeQuietly(flowLevel2); flowLevel2 = null;
		closeQuietly(flowLevel1); flowLevel1 = null;
		closeQuietly(backFlowLevel2); backFlowLevel2 = null;
		closeQuietly(flowSmoothed); flowSmoothed = null;
		closeQuietly(postHandDepth); postHandDepth = null;
		closeQuietly(handMaskStaging); handMaskStaging = null;
		closeQuietly(handMaskCurr); handMaskCurr = null;
		closeQuietly(handMaskPrev); handMaskPrev = null;
		allocWorldWidth = 0;
		allocWorldHeight = 0;
		fgHistoryValid = false;
		hasValidFlowThisCycle = false;
		hasValidBackFlowThisCycle = false;
		staticSceneThisCycle = false;
		handMaskStagingValid = false;
		handMaskCurrValid = false;
		handMaskPrevValid = false;
		totalHeldSteps = 0;
		currentHeldStep = 0;
	}

	/**
	 * Immediately releases all intermediate GPU textures & FBOs (including scaledWorldTarget)
	 * when PixelScale is disabled so idle VRAM footprint drops to 0 MB.
	 */
	public void releaseTransientGpuResources() {
		if (activeCustomBackend != null) {
			activeCustomBackend.releaseTransientResources();
		} else if (platform != null && platform.getGpuBackend() != null) {
			platform.getGpuBackend().releaseTransientResources();
		}
		releaseFrameGenTargets();
		closeQuietly(currDepth); currDepth = null;
		closeQuietly(fsrIntermediate); fsrIntermediate = null;
		closeQuietly(fsrHistoryPrev); fsrHistoryPrev = null;
		closeQuietly(fsrHistoryCurr); fsrHistoryCurr = null;
		closeQuietly(motionBlurTarget); motionBlurTarget = null;
		closeQuietly(splitRawNativeBackup); splitRawNativeBackup = null;
		if (scaledWorldTarget != null && platform != null) {
			platform.destroyScaledWorldTarget(scaledWorldTarget);
			scaledWorldTarget = null;
		}
		allocNativeWidth = 0;
		allocNativeHeight = 0;
		lastBeginNativeWidth = 0;
		lastBeginNativeHeight = 0;
		lastBeginScale = -1.0f;
		invalidateHistory();
	}

	private static GlTarget2D ensureTarget(GlTarget2D existing, int w, int h, boolean float16) {
		if (existing == null) {
			return float16 ? GlTarget2D.createRgba16f(w, h) : GlTarget2D.createRgba8(w, h);
		}
		existing.ensureSize(w, h);
		return existing;
	}

	private void updateFpsCounters(long now) {
		long elapsed = now - lastMetricsResetNs;
		if (elapsed >= 1_000_000_000L) {
			double secs = elapsed / 1_000_000_000.0;
			measuredRealFps = (int) Math.round(realFrameCounter / secs);
			measuredTotalFps = (int) Math.round(totalFrameCounter / secs);
			int fpsCap = measuredTotalFps > 0 ? measuredTotalFps : measuredRealFps;
			measuredOnePercentLowFps = PixelScaleMath.computeOnePercentLowFps(
				presentedIntervalRingMs,
				presentedIntervalRingCount,
				fpsCap
			);
			realFrameCounter = 0;
			totalFrameCounter = 0;
			lastMetricsResetNs = now;
		}
	}

	private void clearTemporalHistory() {
		deleteRealFrameFence();
		lastEcoFrameNs = 0L;
		historyValid = false;
		fgHistoryValid = false;
		historySwappedForNextReal = false;
		currentRealBeginNs = 0L;
		fsrHistoryValid = false;
		hasValidFlowThisCycle = false;
		hasValidBackFlowThisCycle = false;
		staticSceneThisCycle = false;
		totalHeldSteps = 0;
		currentHeldStep = 0;
		currIrisDepthTexId = 0;
		hasCapturedDepthThisFrame = false;
		depthClearedBeforeHand = false;
		handMaskStagingValid = false;
		handMaskCurrValid = false;
		handMaskPrevValid = false;
		prevCamTimeNs = 0L;
		currCamTimeNs = 0L;
		stationaryRealFrames = 0;
		currRealJitterUvX = 0.0f;
		currRealJitterUvY = 0.0f;
		prevRealJitterUvX = 0.0f;
		prevRealJitterUvY = 0.0f;
		if (activeCustomBackend != null) {
			activeCustomBackend.clearTemporalHistory();
		} else if (platform != null && platform.getGpuBackend() != null) {
			platform.getGpuBackend().clearTemporalHistory();
		}
	}

	public void invalidateHistory() {
		clearTemporalHistory();
		hasCameraState = false;
		IrisCompatBridge.invalidateWorldTargetSync();
	}

	public boolean isFrameGenActiveForDisplay() {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		return cfg.enabled && isFrameGenAllowedByConfig(cfg);
	}

	public boolean isFrameGenActiveForTelemetry() {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		return cfg.enabled && (isFrameGenAllowedByConfig(cfg)
			|| (cfg.upscaleMode.isTemporal() && cfg.isUpscalingActive())
			|| cfg.isMotionBlurActive());
	}

	public int getActiveFgMultiplier() {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		int resolved = resolveTargetMultiplier(cfg);
		return resolved >= 2 ? resolved : Math.max(2, activeFgMultiplier);
	}

	public int getMeasuredRealFps() {
		return measuredRealFps;
	}

	public int getMeasuredTotalFps() {
		return measuredTotalFps;
	}

	public int getMeasuredOnePercentLowFps() {
		return measuredOnePercentLowFps;
	}

	public float getSmoothedRealWorkMs() {
		return smoothedRealWorkMs;
	}

	public float getSmoothedPresentedFrameMs() {
		return smoothedPresentedFrameMs;
	}

	public float getSmoothedPassMs() {
		return passTimeValid ? smoothedPassMs : 0.0f;
	}

	public float getDynamicRenderScale() {
		return dynamicRenderScale;
	}

	public float getActiveMipLodBias() {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		if (!cfg.enabled || !cfg.negativeMipBias || !cfg.isUpscalingActive() || irisShaderActiveCached) {
			return 0.0f;
		}
		boolean jitterOn = cfg.subPixelJitter && cfg.upscaleMode.isTemporal();
		return PixelScaleMath.computeMipLodBias(cfg.getEffectiveRenderScale(), jitterOn);
	}

	public boolean consumeGlFailureNotice() {
		if (glFailed && !glFailureNotified) {
			glFailureNotified = true;
			return true;
		}
		return false;
	}

	public boolean consumeMobileGlHintNotice() {
		if (glFailed && !mobileGlHintNotified && MobileGlCompat.get().glesOrMobileWrapper()) {
			mobileGlHintNotified = true;
			return true;
		}
		return false;
	}

	public int getLastWorldWidth() {
		return lastWorldWidth;
	}

	public int getLastWorldHeight() {
		return lastWorldHeight;
	}

	public int getLastNativeWidth() {
		return lastNativeWidth;
	}

	public int getLastNativeHeight() {
		return lastNativeHeight;
	}

	public boolean isIrisShaderActiveCached() {
		return irisShaderActiveCached;
	}

	@Override
	public void close() {
		resetBlockAtlasMipBias();
		endGpuTimer(true);
		deleteGpuQueries();
		deleteRealFrameFence();
		lastEcoFrameNs = 0L;
		if (activeCustomBackend != null) {
			closeQuietly(activeCustomBackend);
			activeCustomBackend = null;
		} else if (platform != null && platform.getGpuBackend() != null) {
			closeQuietly(platform.getGpuBackend());
		}

		closeQuietly(fsrEasu); fsrEasu = null;
		closeQuietly(fsrTemporal); fsrTemporal = null;
		closeQuietly(xessTemporal); xessTemporal = null;
		closeQuietly(fsrRcas); fsrRcas = null;
		closeQuietly(flowDownsample); flowDownsample = null;
		closeQuietly(flowEst); flowEst = null;
		closeQuietly(flowSmooth); flowSmooth = null;
		closeQuietly(flowInterpolate); flowInterpolate = null;
		closeQuietly(handMaskProgram); handMaskProgram = null;
		closeQuietly(motionBlurProgram); motionBlurProgram = null;

		closeQuietly(prevColor); prevColor = null;
		closeQuietly(currColor); currColor = null;
		closeQuietly(midColor); midColor = null;
		closeQuietly(currDepth); currDepth = null;
		closeQuietly(postHandDepth); postHandDepth = null;
		closeQuietly(handMaskStaging); handMaskStaging = null;
		closeQuietly(handMaskCurr); handMaskCurr = null;
		closeQuietly(handMaskPrev); handMaskPrev = null;
		closeQuietly(prevPyr1); prevPyr1 = null;
		closeQuietly(prevPyr2); prevPyr2 = null;
		closeQuietly(currPyr1); currPyr1 = null;
		closeQuietly(currPyr2); currPyr2 = null;
		closeQuietly(flowLevel2); flowLevel2 = null;
		closeQuietly(flowLevel1); flowLevel1 = null;
		closeQuietly(backFlowLevel2); backFlowLevel2 = null;
		closeQuietly(flowSmoothed); flowSmoothed = null;
		closeQuietly(fsrIntermediate); fsrIntermediate = null;
		closeQuietly(fsrHistoryPrev); fsrHistoryPrev = null;
		closeQuietly(fsrHistoryCurr); fsrHistoryCurr = null;
		closeQuietly(motionBlurTarget); motionBlurTarget = null;
		closeQuietly(splitRawNativeBackup); splitRawNativeBackup = null;

		if (scaledWorldTarget != null && platform != null) {
			platform.destroyScaledWorldTarget(scaledWorldTarget);
			scaledWorldTarget = null;
		}
		if (scratchReadFbo != 0) {
			if (isOpenGlContextCurrent()) {
				GL30.glDeleteFramebuffers(scratchReadFbo);
			}
			scratchReadFbo = 0;
		}
		if (scratchDepthReadFbo != 0) {
			if (isOpenGlContextCurrent()) {
				GL30.glDeleteFramebuffers(scratchDepthReadFbo);
			}
			scratchDepthReadFbo = 0;
		}
		if (scratchDrawFbo != 0) {
			if (isOpenGlContextCurrent()) {
				GL30.glDeleteFramebuffers(scratchDrawFbo);
			}
			scratchDrawFbo = 0;
		}
		if (fullscreenVbo != 0) {
			if (isOpenGlContextCurrent()) {
				GL15.glDeleteBuffers(fullscreenVbo);
			}
			fullscreenVbo = 0;
		}
		if (emptyVao != 0) {
			if (isOpenGlContextCurrent()) {
				GL30.glDeleteVertexArrays(emptyVao);
			}
			emptyVao = 0;
		}
		if (clampNearestSampler != 0) {
			if (isOpenGlContextCurrent() && MobileGlCompat.canUseSamplerObjects()) {
				try {
					GL33.glDeleteSamplers(clampNearestSampler);
				} catch (Throwable ignored) {
					MobileGlCompat.markSamplerObjectsBroken();
				}
			}
			clampNearestSampler = 0;
		}
		if (clampLinearSampler != 0) {
			if (isOpenGlContextCurrent() && MobileGlCompat.canUseSamplerObjects()) {
				try {
					GL33.glDeleteSamplers(clampLinearSampler);
				} catch (Throwable ignored) {
					MobileGlCompat.markSamplerObjectsBroken();
				}
			}
			clampLinearSampler = 0;
		}
		allocWorldWidth = 0;
		allocWorldHeight = 0;
		allocNativeWidth = 0;
		allocNativeHeight = 0;
		lastBeginNativeWidth = 0;
		lastBeginNativeHeight = 0;
		lastBeginScale = -1.0f;
		initialized = false;
		float16FlowSupported = true;
		invalidateHistory();
	}

	private static void closeQuietly(AutoCloseable c) {
		if (c != null) {
			try {
				c.close();
			} catch (Exception ignored) {
			}
		}
	}
}
