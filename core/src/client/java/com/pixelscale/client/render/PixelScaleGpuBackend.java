package com.pixelscale.client.render;

import com.pixelscale.client.config.PixelScaleConfig;
import org.joml.Matrix4f;

/**
 * Optional backend-agnostic GPU execution engine (used by MC 26.4+ RenderPearl for native Vulkan support).
 * Older MC versions return {@code null} from {@link PixelScalePlatform#getGpuBackend()} and run the GL33 path.
 */
public interface PixelScaleGpuBackend extends AutoCloseable {
	final class FrameInputs {
		public PixelScaleConfig cfg;
		public Object worldTarget;
		public Object nativeMainTarget;
		public int worldW;
		public int worldH;
		public int nativeW;
		public int nativeH;
		public boolean fgAllowed;
		public int targetMult;
		public int activeFgMultiplier;
		public int currentHeldStep;
		public int totalHeldSteps;
		public boolean fgHistoryValid;
		public boolean historyValid;
		public boolean historySwappedForNextReal;
		public boolean staticSceneThisCycle;
		public boolean hasCameraState;
		public boolean hasCapturedDepth;
		public boolean cameraStationary;
		public boolean motionBlurIdle;
		public boolean guiScreenOpen;
		public boolean isReverseZ;
		public boolean isZZeroToOne;
		public boolean irisShaderActive;
		public float realCycleMs;
		public float motionBlurVelocityScale;
		public boolean jitterUsed;
		public float newJitterUvX;
		public float newJitterUvY;
		public float currRealJitterUvX;
		public float currRealJitterUvY;
		public float prevRealJitterUvX;
		public float prevRealJitterUvY;
		public float camDx;
		public float camDy;
		public float camDz;
		public Matrix4f currProj;
		public Matrix4f currViewRot;
		public Matrix4f currInvProj;
		public Matrix4f currInvViewRot;
		public Matrix4f prevViewRot;
		public Matrix4f prevProj;
		public Matrix4f prevInvProj;
		public Matrix4f prevInvViewRot;
	}

	final class RealFrameOutcome {
		public boolean succeeded;
		public boolean canInterpolate;
		public boolean staticSceneThisCycle;
		public boolean hasValidFlow;
		public boolean hasValidBackFlow;
		public boolean historySwapped;
		public int totalHeldSteps;
		public float prevRealJitterUvX;
		public float prevRealJitterUvY;
		public float currRealJitterUvX;
		public float currRealJitterUvY;

		public void reset() {
			succeeded = false;
			canInterpolate = false;
			staticSceneThisCycle = false;
			hasValidFlow = false;
			hasValidBackFlow = false;
			historySwapped = false;
			totalHeldSteps = 0;
			prevRealJitterUvX = 0.0f;
			prevRealJitterUvY = 0.0f;
			currRealJitterUvX = 0.0f;
			currRealJitterUvY = 0.0f;
		}
	}

	boolean supportsTarget(Object renderTarget);

	boolean hasFailed();

	/**
	 * Attempts to clear a transient failure state (e.g. after resize or user toggle OFF->ON).
	 * Returns {@code true} if the backend is ready to retry; {@code false} for fatal init errors.
	 */
	default boolean tryRecover() {
		return false;
	}

	int getMaxTextureSize();

	boolean hasFrameGenHistory();

	boolean hasAllocatedTargets();

	void beginGpuTimer();

	void endGpuTimer(boolean discard);

	/** Returns a newly completed GPU frame time in milliseconds, or {@code -1.0f} when none is ready. */
	float pollGpuTimerMs();

	boolean captureWorldDepth(Object worldTarget, boolean beforeHandClear);

	void capturePostHandDepth(Object worldTarget, boolean isReverseZ, boolean depthClearedBeforeHand, boolean irisShaderActive);

	void onRealWorldRendered(FrameInputs in, RealFrameOutcome out);

	/** Returns {@code true} if history buffers were swapped at the end of the held-frame cycle. */
	boolean presentHeldRealFrame(FrameInputs in);

	void releaseUnusedResources(PixelScaleConfig cfg);

	void releaseTransientResources();

	void clearTemporalHistory();

	@Override
	void close();
}
