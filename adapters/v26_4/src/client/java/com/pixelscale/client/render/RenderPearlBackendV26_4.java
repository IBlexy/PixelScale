package com.pixelscale.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.SamplerCache;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.pixelscale.client.PixelScaleLog;
import com.pixelscale.client.config.PixelScaleConfig;
import org.joml.Vector4f;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/**
 * Native MC 26.4 RenderPearl GPU backend for PixelScale.
 * Executes all upscaling (FSR 1.0, TSR-FSR, TSR-XeSS, Native AA, Supersampling, RCAS),
 * Frame Generation (2x/3x/4x/Adaptive/Match-Hz/Eco, hybrid optical flow, forward-backward disocclusion),
 * pixel-accurate hand mask, hand-protected motion blur, split-screen compare, and async GPU timestamping
 * natively on Vulkan (and any other non-GL RenderPearl backend).
 */
public final class RenderPearlBackendV26_4 implements PixelScaleGpuBackend {
	private static final int COLOR_USAGE =
		GpuTexture.USAGE_COPY_DST
			| GpuTexture.USAGE_COPY_SRC
			| GpuTexture.USAGE_TEXTURE_BINDING
			| GpuTexture.USAGE_RENDER_ATTACHMENT;
	private static final int DEPTH_COPY_USAGE =
		GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING;
	private static final int DEPTH_DUMMY_USAGE =
		GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;
	private static final int GPU_QUERY_RING = 4;
	private static final int MAX_CONSECUTIVE_FAILURES = 3;
	private static final boolean NO_GPU_TIMER = Boolean.getBoolean("pixelscale.noGpuTimer");
	private static final String DEPTH_SRC_IRIS = "iris";
	private static final String DEPTH_SRC_VANILLA = "vanilla";
	private static final String DEPTH_SRC_NONE = "none";

	private boolean initialized;
	private boolean failed;
	private boolean fatalInitFailed;
	private int consecutiveFailures;
	private boolean handMaskUnavailable;

	// Cached reflection handles to read Iris 1.12.4's pre-hand depth texture view (RenderTargets.getDepthTextureView(2))
	private boolean irisDepthReflectionChecked;
	private Method irisGetPipelineManagerMethod;
	private Method irisGetPipelineNullableMethod;
	private Field irisRenderTargetsField;
	private Method irisGetDepthTextureViewMethod;

	private final Map<GpuFormat, RenderPassLayout> layoutsByFormat = new EnumMap<>(GpuFormat.class);
	private final RenderPearlShaderCompiler.UboScratch uboScratch = new RenderPearlShaderCompiler.UboScratch();
	private final Map<String, TextureBind> bindScratch = new HashMap<>(16);

	private ShaderProgram fsrEasu;
	private ShaderProgram fsrTemporal;
	private ShaderProgram xessTemporal;
	private ShaderProgram fsrRcas;
	private ShaderProgram flowDownsample;
	private ShaderProgram flowEst;
	private ShaderProgram flowSmooth;
	private ShaderProgram flowInterpolate;
	private ShaderProgram handMaskProgram;
	private ShaderProgram motionBlurProgram;
	private ShaderProgram blitProgram;

	private RpTarget dummyColor;
	private RpTarget dummyDepth;

	private RpTarget prevColor;
	private RpTarget currColor;
	private RpTarget midColor;
	private RpTarget stagedDepth;
	private RpTarget currDepth;
	private RpTarget prevDepth;
	private RpTarget postHandDepth;
	private RpTarget handMaskStaging;
	private RpTarget handMaskCurr;
	private RpTarget handMaskPrev;

	private RpTarget prevPyr2;
	private RpTarget currPyr2;

	private RpTarget flowLevel2;
	private RpTarget backFlowLevel2;
	private RpTarget flowSmoothedL2;
	private RpTarget activeFlowSmoothed;

	private RpTarget fsrIntermediate;
	private RpTarget fsrHistoryPrev;
	private RpTarget fsrHistoryCurr;
	private RpTarget motionBlurTarget;
	private RpTarget splitRawNativeBackup;

	private int allocWorldWidth;
	private int allocWorldHeight;
	private GpuFormat allocWorldFormat;
	private int allocDepthWidth;
	private int allocDepthHeight;
	private int lastDepthWorldW;
	private int lastDepthWorldH;
	private int allocNativeWidth;
	private int allocNativeHeight;
	private GpuFormat allocNativeFormat;

	private boolean fsrHistoryValid;
	private boolean hasValidFlowThisCycle;
	private boolean hasValidBackFlowThisCycle;
	private boolean stagedDepthValid;
	private boolean stagedUsingIrisDepth;
	private GpuTextureView stagedIrisDepthView;
	private boolean currDepthValid;
	private boolean currUsingIrisDepth;
	private GpuTextureView currIrisDepthView;
	private boolean prevDepthValid;
	private boolean pendingIrisHandMask;
	private boolean irisDepthOverwrittenByHand;
	private boolean loggedIrisDepthFallback;
	private boolean pendingIrisHandReverseZ;
	private boolean pendingVanillaHandMask;
	private boolean pendingVanillaHandReverseZ;
	private boolean pendingVanillaHandDepthCleared;
	private boolean handMaskStagingValid;
	private boolean handMaskCurrValid;
	private boolean handMaskPrevValid;
	private boolean currStagedFinal;
	private boolean prevStagedFinal;

	// Async RenderPearl timestamp query ring (4 pairs = 8 slots)
	private GpuQueryPool timestampPool;
	private final boolean[] queryPending = new boolean[GPU_QUERY_RING];
	private int queryWriteIdx;
	private int queryActiveSlot = -1;
	private boolean gpuTimerUnsupported;
	private float timestampPeriodNs;
	private String lastLoggedDepthSource;
	private GpuFormat lastLoggedDepthFormat;

	@Override
	public boolean supportsTarget(Object renderTarget) {
		if (!(renderTarget instanceof RenderTarget rt)) {
			return false;
		}
		GpuTexture color = rt.getColorTexture();
		GpuTextureView view = rt.getColorTextureView();
		return color != null && !color.isClosed() && view != null && !view.isClosed()
			&& RenderSystem.tryGetDevice() != null;
	}

	@Override
	public boolean hasFailed() {
		return failed;
	}

	@Override
	public boolean tryRecover() {
		if (fatalInitFailed || !failed) {
			return !failed;
		}
		failed = false;
		consecutiveFailures = 0;
		return true;
	}

	private void handleTransientFailure(String stage, Throwable t) {
		consecutiveFailures++;
		releaseTransientResources();
		if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
			failed = true;
			PixelScaleLog.LOGGER.error("PixelScale RenderPearl {} failed {} times; falling back to passthrough.", stage, consecutiveFailures, t);
			close();
		} else {
			PixelScaleLog.LOGGER.warn("PixelScale transient RenderPearl error during {} ({}/{}); retrying next frame.", stage, consecutiveFailures, MAX_CONSECUTIVE_FAILURES, t);
		}
	}

	@Override
	public int getMaxTextureSize() {
		try {
			GpuDevice dev = RenderSystem.tryGetDevice();
			if (dev != null && dev.getDeviceInfo() != null && dev.getDeviceInfo().limits() != null) {
				int maxTex = dev.getDeviceInfo().limits().maxTextureSize();
				if (maxTex >= 2048) {
					return maxTex;
				}
			}
		} catch (Throwable ignored) {
		}
		return 4096;
	}

	@Override
	public boolean hasFrameGenHistory() {
		return prevColor != null && currColor != null && !prevColor.isClosed() && !currColor.isClosed();
	}

	@Override
	public boolean hasAllocatedTargets() {
		return prevColor != null
			|| currColor != null
			|| midColor != null
			|| stagedDepth != null
			|| currDepth != null
			|| prevDepth != null
			|| fsrIntermediate != null
			|| fsrHistoryPrev != null
			|| fsrHistoryCurr != null
			|| motionBlurTarget != null
			|| splitRawNativeBackup != null;
	}

	@Override
	public void beginGpuTimer() {
		if (NO_GPU_TIMER || gpuTimerUnsupported || queryActiveSlot >= 0 || failed) {
			return;
		}
		try {
			GpuDevice dev = RenderSystem.tryGetDevice();
			if (dev == null) {
				return;
			}
			if (timestampPool == null) {
				float period = dev.getDeviceInfo().timestampPeriod();
				if (!Float.isFinite(period) || period <= 0.0f) {
					gpuTimerUnsupported = true;
					return;
				}
				timestampPeriodNs = period;
				timestampPool = dev.createTimestampQueryPool(GPU_QUERY_RING * 2);
			}
			int slot = queryWriteIdx;
			if (queryPending[slot]) {
				return;
			}
			dev.createCommandEncoder().writeTimestamp(timestampPool, slot * 2);
			queryActiveSlot = slot;
		} catch (Throwable t) {
			gpuTimerUnsupported = true;
			queryActiveSlot = -1;
		}
	}

	@Override
	public void endGpuTimer(boolean discard) {
		if (queryActiveSlot < 0) {
			return;
		}
		int slot = queryActiveSlot;
		queryActiveSlot = -1;
		if (gpuTimerUnsupported || timestampPool == null) {
			queryPending[slot] = false;
			return;
		}
		try {
			GpuDevice dev = RenderSystem.tryGetDevice();
			if (!discard && dev != null) {
				dev.createCommandEncoder().writeTimestamp(timestampPool, slot * 2 + 1);
				queryPending[slot] = true;
			} else {
				queryPending[slot] = false;
			}
			queryWriteIdx = (slot + 1) % GPU_QUERY_RING;
		} catch (Throwable t) {
			gpuTimerUnsupported = true;
			queryPending[slot] = false;
		}
	}

	@Override
	public float pollGpuTimerMs() {
		if (NO_GPU_TIMER || gpuTimerUnsupported || timestampPool == null) {
			return -1.0f;
		}
		float latestMs = -1.0f;
		try {
			for (int i = 0; i < GPU_QUERY_RING; i++) {
				int slot = (queryWriteIdx + i) % GPU_QUERY_RING;
				if (!queryPending[slot]) {
					continue;
				}
				OptionalLong[] vals = timestampPool.getValues(slot * 2, 2);
				if (vals == null || vals.length < 2 || vals[0].isEmpty() || vals[1].isEmpty()) {
					continue;
				}
				queryPending[slot] = false;
				long deltaTicks = vals[1].getAsLong() - vals[0].getAsLong();
				if (deltaTicks > 0L) {
					float ms = (float) ((deltaTicks * (double) timestampPeriodNs) / 1_000_000.0);
					if (ms > 0.01f && ms < 250.0f) {
						latestMs = ms;
					}
				}
			}
		} catch (Throwable t) {
			gpuTimerUnsupported = true;
		}
		return latestMs;
	}

	@Override
	public boolean captureWorldDepth(Object worldTarget, boolean beforeHandClear) {
		stagedDepthValid = false;
		stagedUsingIrisDepth = false;
		stagedIrisDepthView = null;
		irisDepthOverwrittenByHand = false;
		if (failed || !(worldTarget instanceof RenderTarget rt)) {
			return false;
		}
		int w = rt.width;
		int h = rt.height;
		if (w <= 0 || h <= 0) {
			return false;
		}
		// Prefer post-translucent depth unless the HUD clears this attachment before FG.
		if (IrisCompatBridge.isShaderPackInUse()) {
			GpuTextureView irisDepth = getIrisDepthView(0, w, h);
			if (irisDepth != null) {
				stagedUsingIrisDepth = true;
				stagedIrisDepthView = irisDepth;
				stagedDepthValid = true;
				logDepthSourceIfChanged(DEPTH_SRC_IRIS, irisDepth.texture().getFormat());
				return true;
			}
		}
		GpuTexture srcDepth = rt.getDepthTexture();
		if (!isCopyableDepthTexture(srcDepth)) {
			logDepthSourceIfChanged(DEPTH_SRC_NONE, srcDepth != null ? srcDepth.getFormat() : null);
			return false;
		}
		int dw = srcDepth.getWidth(0);
		int dh = srcDepth.getHeight(0);
		if (dw <= 0 || dh <= 0) {
			logDepthSourceIfChanged(DEPTH_SRC_NONE, srcDepth.getFormat());
			return false;
		}
		try {
			GpuDevice dev = RenderSystem.getDevice();
			if (!ensureInitialized(dev)) {
				logDepthSourceIfChanged(DEPTH_SRC_NONE, srcDepth.getFormat());
				return false;
			}
			stagedDepth = ensureDepthTarget(dev, "PixelScale stagedDepth", stagedDepth, dw, dh, srcDepth.getFormat());
			dev.createCommandEncoder().copyTextureToTexture(srcDepth, stagedDepth.tex, 0, 0, 0, 0, 0, dw, dh);
			stagedDepthValid = true;
			logDepthSourceIfChanged(DEPTH_SRC_VANILLA, srcDepth.getFormat());
			return true;
		} catch (Throwable t) {
			logDepthSourceIfChanged(DEPTH_SRC_NONE, srcDepth.getFormat());
			PixelScaleLog.LOGGER.warn("PixelScale RenderPearl depth capture skipped.", t);
			return false;
		}
	}

	private void logDepthSourceIfChanged(String source, GpuFormat format) {
		if (source == lastLoggedDepthSource && format == lastLoggedDepthFormat) {
			return;
		}
		lastLoggedDepthSource = source;
		lastLoggedDepthFormat = format;
		PixelScaleLog.LOGGER.info(
			"PixelScale depth source: {} (format={})",
			source,
			format != null ? format.name() : "none"
		);
	}

	@Override
	public void capturePostHandDepth(Object worldTarget, boolean isReverseZ, boolean depthClearedBeforeHand, boolean irisShaderActive) {
		handMaskStagingValid = false;
		pendingVanillaHandMask = false;
		if (failed || handMaskUnavailable || !(worldTarget instanceof RenderTarget rt)) {
			return;
		}
		try {
			GpuDevice dev = RenderSystem.getDevice();
			if (!ensureInitialized(dev) || handMaskProgram == null) {
				return;
			}
			if (irisShaderActive) {
				irisDepthOverwrittenByHand = stagedUsingIrisDepth && stagedIrisDepthView != null
					&& !stagedIrisDepthView.isClosed() && stagedIrisDepthView.texture() == rt.getDepthTexture();
				// Defer Iris hand-mask RenderPass (depthtex2 vs depthtex1) until onRealWorldRendered so we never
				// interrupt GameRenderer.renderLevel mid-stream with an extra Vulkan barrier flush.
				pendingIrisHandMask = true;
				pendingIrisHandReverseZ = isReverseZ;
				return;
			}

			if (!stagedDepthValid || stagedDepth == null || stagedDepth.isClosed()) {
				return;
			}
			GpuTexture srcDepth = rt.getDepthTexture();
			if (!isCopyableDepthTexture(srcDepth)) {
				return;
			}
			int w = srcDepth.getWidth(0);
			int h = srcDepth.getHeight(0);
			if (w <= 0 || h <= 0 || stagedDepth.width != w || stagedDepth.height != h) {
				return;
			}
			postHandDepth = ensureDepthTarget(dev, "PixelScale postHandDepth", postHandDepth, w, h, srcDepth.getFormat());
			dev.createCommandEncoder().copyTextureToTexture(srcDepth, postHandDepth.tex, 0, 0, 0, 0, 0, w, h);
			// Defer the HandMask RenderPass itself until onRealWorldRendered so render3dHud never triggers an extra mid-frame Vulkan RenderPass barrier drain.
			pendingVanillaHandMask = true;
			pendingVanillaHandReverseZ = isReverseZ;
			pendingVanillaHandDepthCleared = depthClearedBeforeHand;
		} catch (Throwable t) {
			handMaskUnavailable = true;
			handMaskStagingValid = false;
			pendingVanillaHandMask = false;
			PixelScaleLog.LOGGER.warn("PixelScale RenderPearl hand mask disabled after error.", t);
		}
	}

	private GpuTextureView getIrisDepthView(int depthIndex, int expectedW, int expectedH) {
		try {
			if (!irisDepthReflectionChecked) {
				irisDepthReflectionChecked = true;
				Class<?> irisClass = Class.forName("net.irisshaders.iris.Iris");
				irisGetPipelineManagerMethod = irisClass.getMethod("getPipelineManager");
				Class<?> pmClass = Class.forName("net.irisshaders.iris.pipeline.PipelineManager");
				irisGetPipelineNullableMethod = pmClass.getMethod("getPipelineNullable");
				Class<?> irpClass = Class.forName("net.irisshaders.iris.pipeline.IrisRenderingPipeline");
				irisRenderTargetsField = irpClass.getDeclaredField("renderTargets");
				irisRenderTargetsField.setAccessible(true);
				Class<?> rtClass = Class.forName("net.irisshaders.iris.targets.RenderTargets");
				irisGetDepthTextureViewMethod = rtClass.getMethod("getDepthTextureView", int.class);
			}
			if (irisGetPipelineManagerMethod == null || irisGetDepthTextureViewMethod == null) {
				return null;
			}
			Object pm = irisGetPipelineManagerMethod.invoke(null);
			if (pm == null) {
				return null;
			}
			Object pipeline = irisGetPipelineNullableMethod.invoke(pm);
			if (pipeline == null || !irisRenderTargetsField.getDeclaringClass().isInstance(pipeline)) {
				return null;
			}
			Object targets = irisRenderTargetsField.get(pipeline);
			if (targets == null) {
				return null;
			}
			Object viewObj = irisGetDepthTextureViewMethod.invoke(targets, depthIndex);
			if (viewObj instanceof GpuTextureView view && !view.isClosed()
				&& view.texture() != null && !view.texture().isClosed()
				&& !view.texture().getFormat().hasStencilAspect()
				&& view.getWidth(0) == expectedW && view.getHeight(0) == expectedH) {
				return view;
			}
		} catch (Throwable ignored) {
		}
		return null;
	}

	private void runDeferredHandMaskIfPending(GpuDevice dev, CommandEncoder encoder, int worldW, int worldH) {
		if (pendingVanillaHandMask) {
			boolean revZ = pendingVanillaHandReverseZ;
			boolean cleared = pendingVanillaHandDepthCleared;
			pendingVanillaHandMask = false;
			if (!handMaskUnavailable && handMaskProgram != null
				&& stagedDepthValid && stagedDepth != null && !stagedDepth.isClosed()
				&& postHandDepth != null && !postHandDepth.isClosed()
				&& stagedDepth.width == worldW && stagedDepth.height == worldH
				&& postHandDepth.width == worldW && postHandDepth.height == worldH) {
				try {
					int maskW = Math.max(1, worldW);
					int maskH = Math.max(1, worldH);
					handMaskStaging = ensureColorTarget(dev, "PixelScale handMaskStaging", handMaskStaging, maskW, maskH, GpuFormat.RG8_UNORM);
					uboScratch.begin(handMaskProgram.spec);
					uboScratch.setVec2("uTexelSize", 1.0f / maskW, 1.0f / maskH);
					uboScratch.setInt("uIsReverseZ", revZ ? 1 : 0);
					uboScratch.setInt("uDepthCleared", cleared ? 1 : 0);

					GpuSampler nearest = getNearestSampler();
					bindScratch.clear();
					bindScratch.put("uPreDepthTex", new TextureBind(stagedDepth.view, nearest));
					bindScratch.put("uPostDepthTex", new TextureBind(postHandDepth.view, nearest));
					drawFullscreen(dev, encoder, "PixelScale HandMask", handMaskProgram, handMaskStaging.view, false, 0, 0, 0, 0);
					handMaskStagingValid = true;
				} catch (Throwable t) {
					handMaskUnavailable = true;
					handMaskStagingValid = false;
					PixelScaleLog.LOGGER.warn("PixelScale RenderPearl hand mask disabled after error.", t);
				}
			}
		}
		if (!pendingIrisHandMask) {
			return;
		}
		boolean revZ = pendingIrisHandReverseZ;
		pendingIrisHandMask = false;
		if (handMaskUnavailable || handMaskProgram == null || worldW <= 0 || worldH <= 0) {
			return;
		}
		try {
			GpuTextureView irisPreHandView = getIrisDepthView(2, worldW, worldH);
			GpuTextureView irisPostHandView = getIrisDepthView(1, worldW, worldH);
			// The main depth view may now contain only HUD depth. Reuse the already
			// resolved pre-hand snapshot, without an extra copy or GPU barrier.
			if (irisDepthOverwrittenByHand && irisPreHandView != null
					&& irisPreHandView.texture() != stagedIrisDepthView.texture()) {
				stagedIrisDepthView = irisPreHandView;
				if (!loggedIrisDepthFallback) {
					PixelScaleLog.LOGGER.info("PixelScale FG using Iris pre-hand depth for shared HUD attachment.");
					loggedIrisDepthFallback = true;
				}
			}
			if (irisPreHandView == null || irisPostHandView == null) {
				return;
			}
			int maskW = Math.max(1, worldW);
			int maskH = Math.max(1, worldH);
			handMaskStaging = ensureColorTarget(dev, "PixelScale handMaskStaging", handMaskStaging, maskW, maskH, GpuFormat.RG8_UNORM);
			uboScratch.begin(handMaskProgram.spec);
			uboScratch.setVec2("uTexelSize", 1.0f / maskW, 1.0f / maskH);
			uboScratch.setInt("uIsReverseZ", revZ ? 1 : 0);
			uboScratch.setInt("uDepthCleared", 0);

			GpuSampler nearest = getNearestSampler();
			bindScratch.clear();
			bindScratch.put("uPreDepthTex", new TextureBind(irisPreHandView, nearest));
			bindScratch.put("uPostDepthTex", new TextureBind(irisPostHandView, nearest));
			drawFullscreen(dev, encoder, "PixelScale IrisHandMask", handMaskProgram, handMaskStaging.view, false, 0, 0, 0, 0);
			handMaskStagingValid = true;
		} catch (Throwable t) {
			handMaskUnavailable = true;
			handMaskStagingValid = false;
			PixelScaleLog.LOGGER.warn("PixelScale RenderPearl Iris hand mask disabled after error.", t);
		}
	}

	private boolean isMotionBlurEffective(FrameInputs in) {
		return in.cfg.isMotionBlurActive()
			&& !in.guiScreenOpen
			&& !in.motionBlurIdle
			&& !in.staticSceneThisCycle
			&& motionBlurProgram != null
			&& motionBlurTarget != null;
	}

	@Override
	public void onRealWorldRendered(FrameInputs in, RealFrameOutcome out) {
		out.reset();
		if (failed || !(in.worldTarget instanceof RenderTarget worldRt) || !(in.nativeMainTarget instanceof RenderTarget nativeRt)) {
			return;
		}
		GpuTexture srcColorTex = worldRt.getColorTexture();
		GpuTextureView srcColorView = worldRt.getColorTextureView();
		GpuTexture dstColorTex = nativeRt.getColorTexture();
		GpuTextureView dstColorView = nativeRt.getColorTextureView();
		if (srcColorTex == null || srcColorTex.isClosed() || srcColorView == null || srcColorView.isClosed()
			|| dstColorTex == null || dstColorTex.isClosed() || dstColorView == null || dstColorView.isClosed()) {
			return;
		}

		try {
			GpuDevice dev = RenderSystem.getDevice();
			if (!ensureInitialized(dev)) {
				return;
			}
			CommandEncoder encoder = dev.createCommandEncoder();
			PixelScaleConfig cfg = in.cfg;
			int worldW = in.worldW;
			int worldH = in.worldH;
			int nativeW = in.nativeW;
			int nativeH = in.nativeH;
			boolean needsScale = (worldW != nativeW) || (worldH != nativeH);
			boolean isSupersampling = (worldW > nativeW) || (worldH > nativeH);
			boolean needsNativeAa = !needsScale && cfg.isNativeAaActive();

			ensureNativeTargets(dev, cfg, nativeW, nativeH, dstColorTex.getFormat());

			if (!in.fgAllowed) {
				hasValidFlowThisCycle = false;
				hasValidBackFlowThisCycle = false;
				currStagedFinal = false;
				prevStagedFinal = false;
				if (!in.guiScreenOpen) {
					if (in.irisShaderActive && !pendingIrisHandMask && !handMaskStagingValid
						&& (cfg.isMotionBlurActive() || cfg.isNativeAaActive())) {
						pendingIrisHandMask = true;
						pendingIrisHandReverseZ = in.isReverseZ;
					}
					runDeferredHandMaskIfPending(dev, encoder, worldW, worldH);
				} else {
					pendingIrisHandMask = false;
					pendingVanillaHandMask = false;
					handMaskStagingValid = false;
				}
				promoteStagedDepth(worldW, worldH);
				promoteStagedHandMask(worldW, worldH);
				lastDepthWorldW = worldW;
				lastDepthWorldH = worldH;

				GpuTextureView stageSrcView = srcColorView;
				GpuTextureView splitRawView = srcColorView;
				if (cfg.splitScreenCompare && srcColorTex == dstColorTex) {
					splitRawNativeBackup = ensureColorTarget(
						dev, "PixelScale splitBackup", splitRawNativeBackup, nativeW, nativeH, dstColorTex.getFormat()
					);
					encoder.copyTextureToTexture(srcColorTex, splitRawNativeBackup.tex, 0, 0, 0, 0, 0, nativeW, nativeH);
					splitRawView = splitRawNativeBackup.view;
					stageSrcView = splitRawNativeBackup.view;
				}

				out.currRealJitterUvX = isSupersampling ? 0.0f : in.newJitterUvX;
				out.currRealJitterUvY = isSupersampling ? 0.0f : in.newJitterUvY;
				out.prevRealJitterUvX = in.prevRealJitterUvX;
				out.prevRealJitterUvY = in.prevRealJitterUvY;

				presentWorldTextureToNative(
					dev, encoder, in,
					stageSrcView, worldW, worldH,
					dstColorView, nativeW, nativeH,
					false, 1.0f,
					splitRawView,
					out.currRealJitterUvX, out.currRealJitterUvY,
					false
				);
				out.succeeded = true;
				return;
			}

			// Unified Native-Res FG Staging on Vulkan:
			// Upscale/TSR/SSAA/NativeAA/RCAS run ONCE per real frame into native-res currColor so
			// intermediate FG frames drop from 3 full-res Vulkan passes (+3 ALL_COMMANDS drains) to 1 pass
			// and the final held step becomes a single zero-shader transfer copy.
			int fgW = nativeW;
			int fgH = nativeH;
			boolean worldTargetsResized = ensureWorldTargets(dev, fgW, fgH, worldW, worldH, dstColorTex.getFormat());
			boolean fgHistoryValidNow = in.fgHistoryValid && !worldTargetsResized;

			float currJitterX = in.currRealJitterUvX;
			float currJitterY = in.currRealJitterUvY;
			float prevJitterX = in.prevRealJitterUvX;
			float prevJitterY = in.prevRealJitterUvY;
			boolean historySwapped = in.historySwappedForNextReal && !worldTargetsResized;

			if (fgHistoryValidNow && !historySwapped) {
				swapHistoryBuffers();
				prevJitterX = currJitterX;
				prevJitterY = currJitterY;
				historySwapped = true;
			}

			if (!in.guiScreenOpen) {
				if (in.irisShaderActive && !pendingIrisHandMask && !handMaskStagingValid) {
					pendingIrisHandMask = true;
					pendingIrisHandReverseZ = in.isReverseZ;
				}
				runDeferredHandMaskIfPending(dev, encoder, worldW, worldH);
			} else {
				pendingIrisHandMask = false;
				pendingVanillaHandMask = false;
				handMaskStagingValid = false;
			}
			promoteStagedDepth(worldW, worldH);
			promoteStagedHandMask(worldW, worldH);
			lastDepthWorldW = worldW;
			lastDepthWorldH = worldH;

			// Clear previous-cycle flow flag before staging so TSR uses exact per-pixel depth reprojection.
			hasValidFlowThisCycle = false;
			hasValidBackFlowThisCycle = false;

			if (cfg.splitScreenCompare && (needsScale || needsNativeAa)) {
				splitRawNativeBackup = ensureColorTarget(
					dev, "PixelScale splitBackup", splitRawNativeBackup, worldW, worldH, srcColorTex.getFormat()
				);
				encoder.copyTextureToTexture(srcColorTex, splitRawNativeBackup.tex, 0, 0, 0, 0, 0, worldW, worldH);
			}

			boolean preSharpenNative = !needsScale
				&& !needsNativeAa
				&& cfg.rcasAtNative
				&& cfg.rcasSharpness > 0.001f
				&& !cfg.splitScreenCompare
				&& dstColorTex.getFormat() == currColor.format;

			if (needsScale || needsNativeAa) {
				stageScaledOrAaIntoCurrColor(dev, encoder, in, srcColorView, worldW, worldH, nativeW, nativeH, isSupersampling);
				currStagedFinal = true;
				currJitterX = 0.0f;
				currJitterY = 0.0f;
			} else if (preSharpenNative) {
				uboScratch.begin(fsrRcas.spec);
				uboScratch.setFloat("uSharpness", cfg.rcasSharpness);
				bindScratch.clear();
				bindScratch.put("uInputTex", new TextureBind(srcColorView, getNearestSampler()));
				drawFullscreen(dev, encoder, "PixelScale PreRCAS", fsrRcas, currColor.view, false, 0, 0, 0, 0);
				currStagedFinal = true;
				currJitterX = in.newJitterUvX;
				currJitterY = in.newJitterUvY;
			} else {
				encoder.copyTextureToTexture(srcColorTex, currColor.tex, 0, 0, 0, 0, 0, fgW, fgH);
				currStagedFinal = false;
				currJitterX = in.newJitterUvX;
				currJitterY = in.newJitterUvY;
			}

			if (!in.guiScreenOpen) {
				downsampleQuarterPass(dev, encoder, currColor, currPyr2);
			}

			GpuTextureView displayWorldView = currColor.view;
			boolean displayStagedFinal = currStagedFinal;
			boolean canInterpolate = fgHistoryValidNow
				&& prevColor != null
				&& prevColor.width == fgW
				&& prevColor.height == fgH;
			float stepAlpha = 1.0f;
			boolean isInterpolated = false;
			boolean staticScene = false;
			boolean wroteNativeDirect = false;
			GpuTextureView splitRawView = (cfg.splitScreenCompare && (needsScale || needsNativeAa) && splitRawNativeBackup != null && !splitRawNativeBackup.isClosed())
				? splitRawNativeBackup.view
				: ((canInterpolate && prevColor != null) ? prevColor.view : currColor.view);

			if (canInterpolate) {
				if (in.guiScreenOpen) {
					staticScene = true;
					hasValidFlowThisCycle = false;
					hasValidBackFlowThisCycle = false;
				} else {
					staticScene = false;
					runHybridOpticalFlow(dev, encoder, in, worldW, worldH, currJitterX, currJitterY, prevJitterX, prevJitterY);
					hasValidFlowThisCycle = true;
				}
				boolean bothStagedFinal = currStagedFinal && prevStagedFinal;
				stepAlpha = PixelScaleMath.computeFrameAlpha(0, in.targetMult, cfg.lowLatencyFg);
				boolean directToNative = !needsPostProcessAfterWorld(in, fgW, fgH, nativeW, nativeH, staticScene, bothStagedFinal)
					&& dstColorTex.getFormat() == currColor.format;
				GpuTextureView interpDst = directToNative ? dstColorView : midColor.view;
				boolean skipSubTexelSharpen = bothStagedFinal
					|| fgW != nativeW || fgH != nativeH
					|| cfg.isNativeAaActive()
					|| ((cfg.rcasAtNative || cfg.isRenderScaleModified()) && cfg.rcasSharpness > 0.001f);
				runInterpolation(
					dev, encoder, cfg, stepAlpha, fgW, fgH, staticScene,
					currJitterX, currJitterY, prevJitterX, prevJitterY,
					skipSubTexelSharpen, interpDst
				);
				wroteNativeDirect = directToNative;
				displayWorldView = interpDst;
				displayStagedFinal = bothStagedFinal;
				isInterpolated = true;
				out.canInterpolate = true;
				out.totalHeldSteps = in.targetMult - 1;
				out.historySwapped = false;
			} else {
				staticScene = false;
				hasValidFlowThisCycle = false;
				hasValidBackFlowThisCycle = false;
				out.canInterpolate = false;
				out.totalHeldSteps = 0;
				swapHistoryBuffers();
				prevJitterX = currJitterX;
				prevJitterY = currJitterY;
				out.historySwapped = true;
			}

			if (wroteNativeDirect) {
				applySplitCompareIfEnabled(dev, encoder, cfg, splitRawView, dstColorView, nativeW, nativeH);
			} else {
				presentWorldTextureToNative(
					dev, encoder, in,
					displayWorldView, fgW, fgH,
					dstColorView, nativeW, nativeH,
					isInterpolated, stepAlpha,
					splitRawView,
					currJitterX, currJitterY,
					displayStagedFinal
				);
			}

			out.staticSceneThisCycle = staticScene;
			out.hasValidFlow = hasValidFlowThisCycle;
			out.hasValidBackFlow = hasValidBackFlowThisCycle;
			out.currRealJitterUvX = currJitterX;
			out.currRealJitterUvY = currJitterY;
			out.prevRealJitterUvX = prevJitterX;
			out.prevRealJitterUvY = prevJitterY;
			out.succeeded = true;
			consecutiveFailures = 0;
		} catch (Throwable t) {
			handleTransientFailure("Vulkan real-frame pass", t);
		}
	}

	@Override
	public boolean presentHeldRealFrame(FrameInputs in) {
		if (failed || prevColor == null || currColor == null || !(in.nativeMainTarget instanceof RenderTarget nativeRt)) {
			return false;
		}
		GpuTexture dstColorTex = nativeRt.getColorTexture();
		GpuTextureView dstColorView = nativeRt.getColorTextureView();
		if (dstColorTex == null || dstColorTex.isClosed() || dstColorView == null || dstColorView.isClosed()) {
			return false;
		}
		try {
			GpuDevice dev = RenderSystem.getDevice();
			if (!ensureInitialized(dev)) {
				return false;
			}
			CommandEncoder encoder = dev.createCommandEncoder();
			int worldW = currColor.width;
			int worldH = currColor.height;
			int nativeW = in.nativeW;
			int nativeH = in.nativeH;
			ensureNativeTargets(dev, in.cfg, nativeW, nativeH, dstColorTex.getFormat());

			boolean useSplitBackup = in.cfg.splitScreenCompare
				&& splitRawNativeBackup != null
				&& !splitRawNativeBackup.isClosed();
			GpuTextureView displayWorldView;
			GpuTextureView splitRawView;
			float stepAlpha = 1.0f;
			boolean isInterpolated = false;
			boolean wroteNativeDirect = false;
			boolean displayStagedFinal;
			if (in.currentHeldStep < in.totalHeldSteps && (activeFlowSmoothed != null || in.staticSceneThisCycle)) {
				boolean bothStagedFinal = currStagedFinal && prevStagedFinal;
				stepAlpha = PixelScaleMath.computeFrameAlpha(in.currentHeldStep, in.activeFgMultiplier, in.cfg.lowLatencyFg);
				boolean directToNative = !needsPostProcessAfterWorld(in, worldW, worldH, nativeW, nativeH, in.staticSceneThisCycle, bothStagedFinal)
					&& dstColorTex.getFormat() == currColor.format;
				GpuTextureView interpDst = directToNative ? dstColorView : midColor.view;
				boolean skipSubTexelSharpen = bothStagedFinal
					|| worldW != nativeW || worldH != nativeH
					|| in.cfg.isNativeAaActive()
					|| ((in.cfg.rcasAtNative || in.cfg.isRenderScaleModified()) && in.cfg.rcasSharpness > 0.001f);
				runInterpolation(
					dev, encoder, in.cfg, stepAlpha, worldW, worldH, in.staticSceneThisCycle,
					in.currRealJitterUvX, in.currRealJitterUvY, in.prevRealJitterUvX, in.prevRealJitterUvY,
					skipSubTexelSharpen, interpDst
				);
				wroteNativeDirect = directToNative;
				displayWorldView = interpDst;
				displayStagedFinal = bothStagedFinal;
				splitRawView = useSplitBackup ? splitRawNativeBackup.view : prevColor.view;
				isInterpolated = true;
			} else {
				displayWorldView = currColor.view;
				displayStagedFinal = currStagedFinal;
				splitRawView = useSplitBackup ? splitRawNativeBackup.view : currColor.view;
			}

			if (wroteNativeDirect) {
				applySplitCompareIfEnabled(dev, encoder, in.cfg, splitRawView, dstColorView, nativeW, nativeH);
			} else {
				presentWorldTextureToNative(
					dev, encoder, in,
					displayWorldView, worldW, worldH,
					dstColorView, nativeW, nativeH,
					isInterpolated, stepAlpha,
					splitRawView,
					in.currRealJitterUvX, in.currRealJitterUvY,
					displayStagedFinal
				);
			}

			consecutiveFailures = 0;
			if (in.currentHeldStep >= in.totalHeldSteps && !in.historySwappedForNextReal) {
				swapHistoryBuffers();
				return true;
			}
			return false;
		} catch (Throwable t) {
			handleTransientFailure("Vulkan held-frame presentation", t);
			return false;
		}
	}

	private void stageScaledOrAaIntoCurrColor(
		GpuDevice dev,
		CommandEncoder encoder,
		FrameInputs in,
		GpuTextureView srcColorView,
		int worldW,
		int worldH,
		int nativeW,
		int nativeH,
		boolean isSupersampling
	) {
		PixelScaleConfig cfg = in.cfg;
		boolean runTemporal = !isSupersampling && cfg.upscaleMode.isTemporal() && fsrHistoryPrev != null && fsrHistoryCurr != null;
		boolean runRcas = cfg.rcasSharpness > 0.001f;
		GpuSampler nearest = getNearestSampler();
		GpuSampler easuSampler = isSupersampling ? getLinearSampler() : nearest;
		float easuJitterX = isSupersampling ? 0.0f : in.newJitterUvX;
		float easuJitterY = isSupersampling ? 0.0f : in.newJitterUvY;

		GpuTextureView easuDst = (!runTemporal && !runRcas) ? currColor.view : fsrIntermediate.view;
		uboScratch.begin(fsrEasu.spec);
		uboScratch.setVec2("uInputSize", (float) worldW, (float) worldH);
		uboScratch.setVec2("uOutputSize", (float) nativeW, (float) nativeH);
		uboScratch.setVec2("uJitterOffset", easuJitterX, easuJitterY);
		bindScratch.clear();
		bindScratch.put("uInputTex", new TextureBind(srcColorView, easuSampler));
		drawFullscreen(dev, encoder, isSupersampling ? "PixelScale SSAA" : "PixelScale EASU", fsrEasu, easuDst, false, 0, 0, 0, 0);

		GpuTextureView stageView = easuDst;
		if (runTemporal) {
			runTemporalUpscaler(
				dev, encoder, in, stageView, srcColorView,
				nativeW, nativeH, worldW, worldH,
				false, 1.0f, easuJitterX, easuJitterY
			);
			RpTarget tmp = fsrHistoryPrev;
			fsrHistoryPrev = fsrHistoryCurr;
			fsrHistoryCurr = tmp;
			fsrHistoryValid = true;
			stageView = fsrHistoryPrev.view;
		} else {
			fsrHistoryValid = false;
		}

		if (runRcas) {
			uboScratch.begin(fsrRcas.spec);
			uboScratch.setFloat("uSharpness", cfg.rcasSharpness);
			bindScratch.clear();
			bindScratch.put("uInputTex", new TextureBind(stageView, nearest));
			drawFullscreen(dev, encoder, "PixelScale PreRCAS", fsrRcas, currColor.view, false, 0, 0, 0, 0);
		} else if (stageView.texture() != currColor.tex) {
			encoder.copyTextureToTexture(stageView.texture(), currColor.tex, 0, 0, 0, 0, 0, nativeW, nativeH);
		}
	}

	private void downsampleQuarterPass(GpuDevice dev, CommandEncoder encoder, RpTarget src, RpTarget dst) {
		// Direct 4x4 box average in a single Vulkan RenderPass using 4 bilinear taps spaced by 2 src texels.
		// Eliminates the intermediate L0->L1 RenderPass and its two ALL_COMMANDS Vulkan pipeline drains.
		uboScratch.begin(flowDownsample.spec);
		uboScratch.setVec2("uTexelSize", 2.0f / Math.max(1, src.width), 2.0f / Math.max(1, src.height));
		bindScratch.clear();
		bindScratch.put("uInputTex", new TextureBind(src.view, getLinearSampler()));
		drawFullscreen(dev, encoder, "PixelScale Downsample L2", flowDownsample, dst.view, false, 0, 0, 0, 0);
	}

	private GpuTextureView resolveCurrDepthView(int worldW, int worldH) {
		if (!currDepthValid) {
			return null;
		}
		if (currUsingIrisDepth) {
			GpuTextureView view = currIrisDepthView;
			if (view != null && !view.isClosed()
				&& view.texture() != null && !view.texture().isClosed()
				&& view.getWidth(0) == worldW && view.getHeight(0) == worldH) {
				return view;
			}
			currIrisDepthView = getIrisDepthView(0, worldW, worldH);
			return currIrisDepthView;
		}
		if (currDepth != null && !currDepth.isClosed()
			&& currDepth.width == worldW && currDepth.height == worldH) {
			return currDepth.view;
		}
		return null;
	}

	private boolean needsPostProcessAfterWorld(
		FrameInputs in,
		int worldW,
		int worldH,
		int nativeW,
		int nativeH,
		boolean staticScene,
		boolean inputStagedFinal
	) {
		if (inputStagedFinal) {
			return !staticScene && isMotionBlurEffective(in);
		}
		PixelScaleConfig cfg = in.cfg;
		boolean needsScale = (worldW != nativeW) || (worldH != nativeH);
		boolean needsNativeAa = !needsScale && cfg.isNativeAaActive();
		boolean needsNativeRcas = (cfg.rcasAtNative || cfg.isRenderScaleModified()) && cfg.rcasSharpness > 0.001f;
		boolean needsMotionBlur = !staticScene && isMotionBlurEffective(in);
		return needsScale || needsNativeAa || needsNativeRcas || needsMotionBlur;
	}

	private void applySplitCompareIfEnabled(
		GpuDevice dev,
		CommandEncoder encoder,
		PixelScaleConfig cfg,
		GpuTextureView splitRawView,
		GpuTextureView nativeView,
		int nativeW,
		int nativeH
	) {
		if (cfg.splitScreenCompare && splitRawView != null && splitRawView.texture() != nativeView.texture()) {
			int splitNativeX = PixelScaleMath.computeSplitPixelX(nativeW, cfg.splitScreenPosition);
			if (splitNativeX > 0 && nativeH > 0) {
				bindScratch.clear();
				bindScratch.put("uInputTex", new TextureBind(splitRawView, getNearestSampler()));
				drawFullscreen(dev, encoder, "PixelScale SplitCompare", blitProgram, nativeView, true, 0, 0, splitNativeX, nativeH);
			}
		}
	}

	private void runHybridOpticalFlow(
		GpuDevice dev,
		CommandEncoder encoder,
		FrameInputs in,
		int worldW,
		int worldH,
		float currJitterX,
		float currJitterY,
		float prevJitterX,
		float prevJitterY
	) {
		PixelScaleConfig cfg = in.cfg;
		GpuTextureView resolvedCurrDepth = (cfg.useDepthReprojection && in.hasCameraState)
			? resolveCurrDepthView(worldW, worldH)
			: null;
		boolean depthReady = resolvedCurrDepth != null;

		GpuSampler linear = getLinearSampler();
		GpuSampler nearest = getNearestSampler();
		GpuTextureView depthView = depthReady ? resolvedCurrDepth : dummyDepth.view;
		int hasHandMask = (handMaskCurrValid && handMaskPrevValid) ? 1 : 0;

		int searchRadius = (cfg.ecoMode || in.cameraStationary) ? 1 : 2;

		// Quarter-resolution forward optical flow (Curr -> Prev) backed by exact 3D depth reprojection
		uboScratch.begin(flowEst.spec);
		uboScratch.setInt("uUseDepthReproj", depthReady ? 1 : 0);
		uboScratch.setInt("uUseOpticalFlow", cfg.opticalFlowRefinement ? 1 : 0);
		uboScratch.setInt("uIsZZeroToOne", in.isZZeroToOne ? 1 : 0);
		uboScratch.setInt("uIsReverseZ", in.isReverseZ ? 1 : 0);
		uboScratch.setInt("uHasParentFlow", 0);
		uboScratch.setInt("uSearchRadius", searchRadius);
		uboScratch.setInt("uHasHandMask", hasHandMask);
		uboScratch.setVec2("uTexelSize", 1.0f / Math.max(1, flowLevel2.width), 1.0f / Math.max(1, flowLevel2.height));
		uboScratch.setVec2("uCurrJitterUv", currJitterX, currJitterY);
		uboScratch.setVec2("uPrevJitterUv", prevJitterX, prevJitterY);
		uboScratch.setVec3("uCameraDelta", in.camDx, in.camDy, in.camDz);
		uboScratch.setMat4("uCurrInvProj", in.currInvProj);
		uboScratch.setMat4("uCurrInvViewRot", in.currInvViewRot);
		uboScratch.setMat4("uPrevViewRot", in.prevViewRot);
		uboScratch.setMat4("uPrevProj", in.prevProj);

		bindScratch.clear();
		bindScratch.put("uCurrTex", new TextureBind(currPyr2.view, linear));
		bindScratch.put("uPrevTex", new TextureBind(prevPyr2.view, linear));
		bindScratch.put("uDepthTex", new TextureBind(depthView, nearest));
		bindScratch.put("uParentFlowTex", new TextureBind(dummyColor.view, linear));
		drawFullscreen(dev, encoder, "PixelScale Flow L2", flowEst, flowLevel2.view, false, 0, 0, 0, 0);

		// Quarter-resolution backward pass (Prev -> Curr) only on non-shader high-FPS frames with true copied prevDepth
		hasValidBackFlowThisCycle = false;
		boolean prevDepthReady = depthReady
			&& !currUsingIrisDepth
			&& prevDepthValid
			&& prevDepth != null
			&& !prevDepth.isClosed()
			&& prevDepth.width == worldW
			&& prevDepth.height == worldH;
		boolean runBackFlow = prevDepthReady
			&& !in.irisShaderActive
			&& !cfg.fastOpticalFlow
			&& !cfg.ecoMode
			&& !in.cameraStationary
			&& in.realCycleMs <= 10.0f;
		if (runBackFlow) {
			backFlowLevel2 = ensureColorTarget(dev, "PixelScale backFlowL2", backFlowLevel2, flowLevel2.width, flowLevel2.height, GpuFormat.RGBA16_FLOAT);
			uboScratch.begin(flowEst.spec);
			uboScratch.setInt("uUseDepthReproj", 1);
			uboScratch.setInt("uUseOpticalFlow", cfg.opticalFlowRefinement ? 1 : 0);
			uboScratch.setInt("uIsZZeroToOne", in.isZZeroToOne ? 1 : 0);
			uboScratch.setInt("uIsReverseZ", in.isReverseZ ? 1 : 0);
			uboScratch.setInt("uHasParentFlow", 0);
			uboScratch.setInt("uSearchRadius", 2);
			uboScratch.setInt("uHasHandMask", hasHandMask);
			uboScratch.setVec2("uTexelSize", 1.0f / Math.max(1, backFlowLevel2.width), 1.0f / Math.max(1, backFlowLevel2.height));
			uboScratch.setVec2("uCurrJitterUv", prevJitterX, prevJitterY);
			uboScratch.setVec2("uPrevJitterUv", currJitterX, currJitterY);
			uboScratch.setVec3("uCameraDelta", -in.camDx, -in.camDy, -in.camDz);
			uboScratch.setMat4("uCurrInvProj", in.prevInvProj);
			uboScratch.setMat4("uCurrInvViewRot", in.prevInvViewRot);
			uboScratch.setMat4("uPrevViewRot", in.currViewRot);
			uboScratch.setMat4("uPrevProj", in.currProj);
			bindScratch.clear();
			bindScratch.put("uCurrTex", new TextureBind(prevPyr2.view, linear));
			bindScratch.put("uPrevTex", new TextureBind(currPyr2.view, linear));
			bindScratch.put("uDepthTex", new TextureBind(prevDepth.view, nearest));
			bindScratch.put("uParentFlowTex", new TextureBind(dummyColor.view, linear));
			drawFullscreen(dev, encoder, "PixelScale BackFlow", flowEst, backFlowLevel2.view, false, 0, 0, 0, 0);
			hasValidBackFlowThisCycle = true;
		}

		// Bilateral edge-aware flow smoothing at quarter resolution
		uboScratch.begin(flowSmooth.spec);
		uboScratch.setInt("uHasBackFlow", hasValidBackFlowThisCycle ? 1 : 0);
		uboScratch.setVec2("uFlowTexelSize", 1.0f / Math.max(1, flowLevel2.width), 1.0f / Math.max(1, flowLevel2.height));
		bindScratch.clear();
		bindScratch.put("uFlowTex", new TextureBind(flowLevel2.view, linear));
		bindScratch.put("uCurrTex", new TextureBind(currPyr2.view, linear));
		bindScratch.put("uBackFlowTex", new TextureBind(hasValidBackFlowThisCycle ? backFlowLevel2.view : dummyColor.view, linear));
		drawFullscreen(dev, encoder, "PixelScale FlowSmooth", flowSmooth, flowSmoothedL2.view, false, 0, 0, 0, 0);
		activeFlowSmoothed = flowSmoothedL2;
	}

	private void runInterpolation(
		GpuDevice dev,
		CommandEncoder encoder,
		PixelScaleConfig cfg,
		float alpha,
		int worldW,
		int worldH,
		boolean staticScene,
		float currJitterX,
		float currJitterY,
		float prevJitterX,
		float prevJitterY,
		boolean skipSubTexelSharpen,
		GpuTextureView dstView
	) {
		GpuSampler linear = getLinearSampler();
		boolean bindFlow = !staticScene && activeFlowSmoothed != null;
		boolean bindBack = !staticScene && hasValidBackFlowThisCycle && backFlowLevel2 != null;
		boolean bindHand = !staticScene && handMaskCurrValid && handMaskPrevValid && handMaskCurr != null && handMaskPrev != null;

		uboScratch.begin(flowInterpolate.spec);
		uboScratch.setVec2("uTexelSize", 1.0f / Math.max(1, worldW), 1.0f / Math.max(1, worldH));
		uboScratch.setVec2("uCurrJitterUv", currJitterX, currJitterY);
		uboScratch.setVec2("uPrevJitterUv", prevJitterX, prevJitterY);
		uboScratch.setFloat("uAlpha", alpha);
		uboScratch.setFloat("uConfidenceStrength", cfg.flowConfidenceStrength);
		uboScratch.setInt("uHasBackFlow", bindBack ? 1 : 0);
		uboScratch.setInt("uHasHandMask", bindHand ? 1 : 0);
		uboScratch.setInt("uStaticSceneBlend", staticScene ? 1 : 0);
		uboScratch.setInt("uDebugFlow", cfg.debugShowMotionVectors ? 1 : 0);
		uboScratch.setInt("uSkipSubTexelSharpen", skipSubTexelSharpen ? 1 : 0);

		bindScratch.clear();
		bindScratch.put("uPrevTex", new TextureBind(prevColor.view, linear));
		bindScratch.put("uCurrTex", new TextureBind(currColor.view, linear));
		bindScratch.put("uFlowTex", new TextureBind(bindFlow ? activeFlowSmoothed.view : dummyColor.view, linear));
		bindScratch.put("uBackFlowTex", new TextureBind(bindBack ? backFlowLevel2.view : dummyColor.view, linear));
		bindScratch.put("uHandMaskCurrTex", new TextureBind(bindHand ? handMaskCurr.view : dummyColor.view, linear));
		bindScratch.put("uHandMaskPrevTex", new TextureBind(bindHand ? handMaskPrev.view : dummyColor.view, linear));
		drawFullscreen(dev, encoder, "PixelScale Interpolate", flowInterpolate, dstView, false, 0, 0, 0, 0);
	}

	private void presentWorldTextureToNative(
		GpuDevice dev,
		CommandEncoder encoder,
		FrameInputs in,
		GpuTextureView worldView,
		int worldW,
		int worldH,
		GpuTextureView nativeView,
		int nativeW,
		int nativeH,
		boolean isInterpolatedStep,
		float stepAlpha,
		GpuTextureView splitRawView,
		float currJitterX,
		float currJitterY,
		boolean inputStagedFinal
	) {
		PixelScaleConfig cfg = in.cfg;
		boolean needsScale = !inputStagedFinal && ((worldW != nativeW) || (worldH != nativeH));
		boolean isSupersampling = !inputStagedFinal && ((worldW > nativeW) || (worldH > nativeH));
		boolean needsNativeAa = !inputStagedFinal && !needsScale && cfg.isNativeAaActive();
		boolean needsNativeRcas = !inputStagedFinal && (cfg.rcasAtNative || cfg.isRenderScaleModified()) && cfg.rcasSharpness > 0.001f;
		boolean needsMotionBlur = isMotionBlurEffective(in);
		if (!needsScale && !needsNativeAa && !needsNativeRcas && !needsMotionBlur
			&& worldView.texture() == nativeView.texture() && !cfg.splitScreenCompare) {
			return;
		}

		GpuSampler nearest = getNearestSampler();
		GpuSampler easuSampler = isSupersampling ? getLinearSampler() : nearest;
		float easuJitterX = (isInterpolatedStep || isSupersampling) ? 0.0f : currJitterX;
		float easuJitterY = (isInterpolatedStep || isSupersampling) ? 0.0f : currJitterY;

		GpuTextureView stageView = worldView;
		int stageW = worldW;
		int stageH = worldH;

		boolean runRcas = (needsScale || needsNativeAa)
			? (cfg.rcasSharpness > 0.001f)
			: needsNativeRcas;
		boolean temporalMode = !isSupersampling && cfg.upscaleMode.isTemporal() && fsrHistoryPrev != null && fsrHistoryCurr != null;
		// Skip temporal accumulation on interpolated FG sub-frames: eliminates a full native-res Vulkan pass
		// + two ALL_COMMANDS barriers per interpolated frame and keeps temporal history free of warped frames.
		boolean runTemporal = temporalMode && !isInterpolatedStep;

		// Stage 1: Spatial Resampling / Sub-Pixel Unjitter (Upscale, SSAA Lanczos2, or Native AA 100%)
		if (needsScale || needsNativeAa) {
			boolean easuDirectToNative = !runTemporal && !needsMotionBlur && !runRcas
				&& stageView.texture() != nativeView.texture();
			GpuTextureView easuDst = easuDirectToNative ? nativeView : fsrIntermediate.view;
			uboScratch.begin(fsrEasu.spec);
			uboScratch.setVec2("uInputSize", (float) worldW, (float) worldH);
			uboScratch.setVec2("uOutputSize", (float) nativeW, (float) nativeH);
			uboScratch.setVec2("uJitterOffset", easuJitterX, easuJitterY);
			bindScratch.clear();
			bindScratch.put("uInputTex", new TextureBind(stageView, easuSampler));
			drawFullscreen(dev, encoder, "PixelScale EASU", fsrEasu, easuDst, false, 0, 0, 0, 0);

			stageView = easuDst;
			stageW = nativeW;
			stageH = nativeH;

			// Stage 2: Temporal Super-Resolution / Native AA Accumulation (real frames only; preserve history across FG sub-frames)
			if (temporalMode) {
				if (runTemporal) {
					runTemporalUpscaler(
						dev, encoder, in, stageView, worldView,
						nativeW, nativeH, worldW, worldH,
						false, stepAlpha, currJitterX, currJitterY
					);
					RpTarget tmp = fsrHistoryPrev;
					fsrHistoryPrev = fsrHistoryCurr;
					fsrHistoryCurr = tmp;
					fsrHistoryValid = true;
					stageView = fsrHistoryPrev.view;
				}
			} else {
				fsrHistoryValid = false;
			}
		}

		// Stage 3: Per-Pixel Hand-Protected Motion Blur (skipped when stationary; writes directly to nativeView when RCAS is off)
		if (needsMotionBlur) {
			boolean mbDirectToNative = !runRcas && stageView.texture() != nativeView.texture();
			GpuTextureView mbDst = mbDirectToNative ? nativeView : motionBlurTarget.view;
			int depthW = (lastDepthWorldW > 0) ? lastDepthWorldW : worldW;
			int depthH = (lastDepthWorldH > 0) ? lastDepthWorldH : worldH;
			runMotionBlurPass(dev, encoder, in, stageView, mbDst, depthW, depthH);
			stageView = mbDst;
			stageW = nativeW;
			stageH = nativeH;
		}

		// Stage 4: Final RCAS Sharpening or Direct Copy/Blit into Native World Target
		if (runRcas) {
			if (stageView.texture() == nativeView.texture() && fsrIntermediate != null) {
				encoder.copyTextureToTexture(nativeView.texture(), fsrIntermediate.tex, 0, 0, 0, 0, 0, nativeW, nativeH);
				stageView = fsrIntermediate.view;
			}
			uboScratch.begin(fsrRcas.spec);
			uboScratch.setFloat("uSharpness", cfg.rcasSharpness);
			bindScratch.clear();
			bindScratch.put("uInputTex", new TextureBind(stageView, nearest));
			drawFullscreen(dev, encoder, "PixelScale RCAS", fsrRcas, nativeView, false, 0, 0, 0, 0);
		} else if (stageView.texture() != nativeView.texture()) {
			if (stageW == nativeW && stageH == nativeH && stageView.texture().getFormat() == nativeView.texture().getFormat()) {
				encoder.copyTextureToTexture(stageView.texture(), nativeView.texture(), 0, 0, 0, 0, 0, nativeW, nativeH);
			} else {
				bindScratch.clear();
				bindScratch.put("uInputTex", new TextureBind(stageView, nearest));
				drawFullscreen(dev, encoder, "PixelScale Blit", blitProgram, nativeView, false, 0, 0, 0, 0);
			}
		}

		// Live Split-Screen Comparison: Left = Raw Native OFF, Right = PixelScale ON
		applySplitCompareIfEnabled(dev, encoder, cfg, splitRawView, nativeView, nativeW, nativeH);
	}

	private void runMotionBlurPass(
		GpuDevice dev,
		CommandEncoder encoder,
		FrameInputs in,
		GpuTextureView inputView,
		GpuTextureView dstView,
		int worldW,
		int worldH
	) {
		boolean hasFlow = hasValidFlowThisCycle && activeFlowSmoothed != null && !in.staticSceneThisCycle;
		GpuTextureView resolvedDepth = (in.historyValid && in.hasCameraState)
			? resolveCurrDepthView(worldW, worldH)
			: null;
		boolean depthReady = resolvedDepth != null;
		boolean bindHand = handMaskCurrValid && handMaskCurr != null;

		GpuSampler linear = getLinearSampler();
		GpuSampler nearest = getNearestSampler();

		uboScratch.begin(motionBlurProgram.spec);
		uboScratch.setFloat("uStrength", in.cfg.motionBlurStrength);
		uboScratch.setFloat("uVelocityScale", in.motionBlurVelocityScale);
		uboScratch.setInt("uHasFlowTex", hasFlow ? 1 : 0);
		uboScratch.setInt("uUseDepthReproj", depthReady ? 1 : 0);
		uboScratch.setInt("uHasHandMask", bindHand ? 1 : 0);
		uboScratch.setInt("uIsZZeroToOne", in.isZZeroToOne ? 1 : 0);
		uboScratch.setInt("uIsReverseZ", in.isReverseZ ? 1 : 0);
		if (depthReady) {
			uboScratch.setVec3("uCameraDelta", in.camDx, in.camDy, in.camDz);
			uboScratch.setMat4("uCurrInvProj", in.currInvProj);
			uboScratch.setMat4("uCurrInvViewRot", in.currInvViewRot);
			uboScratch.setMat4("uPrevViewRot", in.prevViewRot);
			uboScratch.setMat4("uPrevProj", in.prevProj);
		}

		GpuTextureView depthView = depthReady ? resolvedDepth : dummyDepth.view;

		bindScratch.clear();
		bindScratch.put("uInputTex", new TextureBind(inputView, linear));
		bindScratch.put("uFlowTex", new TextureBind(hasFlow ? activeFlowSmoothed.view : dummyColor.view, linear));
		bindScratch.put("uDepthTex", new TextureBind(depthView, nearest));
		bindScratch.put("uHandMaskTex", new TextureBind(bindHand ? handMaskCurr.view : dummyColor.view, linear));
		drawFullscreen(dev, encoder, "PixelScale MotionBlur", motionBlurProgram, dstView, false, 0, 0, 0, 0);
	}

	private void runTemporalUpscaler(
		GpuDevice dev,
		CommandEncoder encoder,
		FrameInputs in,
		GpuTextureView currentEasuView,
		GpuTextureView rawWorldView,
		int nativeW,
		int nativeH,
		int worldW,
		int worldH,
		boolean isInterpolatedStep,
		float stepAlpha,
		float currJitterX,
		float currJitterY
	) {
		PixelScaleConfig cfg = in.cfg;
		boolean isXess = (cfg.upscaleMode == PixelScaleConfig.UpscaleMode.XESS_TEMPORAL) && (xessTemporal != null);
		ShaderProgram prog = isXess ? xessTemporal : fsrTemporal;
		boolean hasFlow = hasValidFlowThisCycle && activeFlowSmoothed != null;
		GpuTextureView resolvedDepth = (cfg.useDepthReprojection && in.historyValid && in.hasCameraState)
			? resolveCurrDepthView(worldW, worldH)
			: null;
		boolean depthReady = resolvedDepth != null;
		boolean bindHand = handMaskCurrValid && handMaskCurr != null;

		GpuSampler linear = getLinearSampler();
		GpuSampler nearest = getNearestSampler();

		uboScratch.begin(prog.spec);
		uboScratch.setVec2("uOutputSize", (float) nativeW, (float) nativeH);
		if (isXess) {
			uboScratch.setVec2("uInputSize", (float) worldW, (float) worldH);
		}
		uboScratch.setInt("uHasHistory", fsrHistoryValid ? 1 : 0);
		uboScratch.setInt("uHasFlowTex", hasFlow ? 1 : 0);
		uboScratch.setInt("uUseDepthReproj", depthReady ? 1 : 0);
		uboScratch.setInt("uIsZZeroToOne", in.isZZeroToOne ? 1 : 0);
		uboScratch.setInt("uIsReverseZ", in.isReverseZ ? 1 : 0);
		uboScratch.setInt("uIsInterpolatedStep", isInterpolatedStep ? 1 : 0);
		uboScratch.setInt("uJitterActive", in.jitterUsed ? 1 : 0);
		uboScratch.setInt("uHasHandMask", bindHand ? 1 : 0);
		uboScratch.setFloat("uAlpha", stepAlpha);
		// TSR runs exclusively on real frames, so fsrHistoryPrev is always 1 full real frame behind currColor.
		uboScratch.setFloat("uStepDelta", 1.0f);
		float rawJitterX = (isXess && !isInterpolatedStep) ? currJitterX : 0.0f;
		float rawJitterY = (isXess && !isInterpolatedStep) ? currJitterY : 0.0f;
		uboScratch.setVec2("uJitterOffset", rawJitterX, rawJitterY);
		uboScratch.setFloat("uReactiveStrength", cfg.flowConfidenceStrength);
		if (depthReady) {
			uboScratch.setVec3("uCameraDelta", in.camDx, in.camDy, in.camDz);
			uboScratch.setMat4("uCurrInvProj", in.currInvProj);
			uboScratch.setMat4("uCurrInvViewRot", in.currInvViewRot);
			uboScratch.setMat4("uPrevViewRot", in.prevViewRot);
			uboScratch.setMat4("uPrevProj", in.prevProj);
		}

		GpuTextureView depthView = depthReady ? resolvedDepth : dummyDepth.view;

		bindScratch.clear();
		bindScratch.put("uCurrentEasuTex", new TextureBind(currentEasuView, linear));
		bindScratch.put("uHistoryTex", new TextureBind(fsrHistoryPrev.view, linear));
		bindScratch.put("uFlowTex", new TextureBind(hasFlow ? activeFlowSmoothed.view : dummyColor.view, linear));
		bindScratch.put("uDepthTex", new TextureBind(depthView, nearest));
		bindScratch.put("uHandMaskTex", new TextureBind(bindHand ? handMaskCurr.view : dummyColor.view, linear));
		if (isXess) {
			bindScratch.put("uRawWorldTex", new TextureBind(rawWorldView, nearest));
		}
		drawFullscreen(dev, encoder, isXess ? "PixelScale XeSS" : "PixelScale TSR", prog, fsrHistoryCurr.view, false, 0, 0, 0, 0);
	}

	private void drawFullscreen(
		GpuDevice dev,
		CommandEncoder encoder,
		String label,
		ShaderProgram program,
		GpuTextureView dstView,
		boolean preserveDst,
		int scissorX,
		int scissorY,
		int scissorW,
		int scissorH
	) {
		GpuFormat dstFormat = dstView.texture().getFormat();
		RenderPassLayout layout = getOrCreateLayout(dstFormat);
		CompiledRenderPipeline pipeline = program.getOrCompile(dev, layout, dstFormat);

		GpuBufferSlice uboSlice = null;
		if (program.spec.uboSize() > 0) {
			int minAlign = Math.max(16, dev.getDeviceInfo().limits().minUniformOffsetAlignment());
			uboSlice = encoder.transientMemory().uploadGpu(uboScratch.sliceForUpload(), minAlign, GpuBuffer.USAGE_UNIFORM);
		}

		RenderPassDescriptor.Builder descBuilder = RenderPassDescriptor.builder(() -> label, layout);
		if (preserveDst) {
			descBuilder.withAttachment(dstView);
		} else {
			descBuilder.withAttachmentDontLoad(dstView);
		}

		try (RenderPass pass = encoder.createRenderPass(descBuilder.build())) {
			pass.setPipeline(pipeline);
			if (scissorW > 0 && scissorH > 0) {
				pass.enableScissor(scissorX, scissorY, scissorW, scissorH);
			}
			if (uboSlice != null && program.uboUniformName != null) {
				pass.setUniform(program.uboUniformName, uboSlice);
			}
			for (RenderPearlShaderCompiler.SamplerSpec s : program.spec.samplers()) {
				TextureBind bind = bindScratch.get(s.name());
				if (bind != null) {
					pass.setUniform(s.name(), bind.view, bind.sampler);
				} else {
					boolean isDepth = s.name().toLowerCase().contains("depth");
					pass.setUniform(s.name(), isDepth ? dummyDepth.view : dummyColor.view, isDepth ? getNearestSampler() : getLinearSampler());
				}
			}
			pass.draw(3, 1, 0, 0);
		}
	}

	private RenderPassLayout getOrCreateLayout(GpuFormat format) {
		return layoutsByFormat.computeIfAbsent(format, fmt -> RenderPassLayout.simple("PixelScale " + fmt.name(), fmt));
	}

	private static GpuSampler getLinearSampler() {
		SamplerCache cache = RenderSystem.getSamplerCache();
		return cache.getClampToEdge(FilterMode.LINEAR);
	}

	private static GpuSampler getNearestSampler() {
		SamplerCache cache = RenderSystem.getSamplerCache();
		return cache.getClampToEdge(FilterMode.NEAREST);
	}

	private boolean ensureInitialized(GpuDevice dev) {
		if (initialized) {
			return true;
		}
		if (failed) {
			return false;
		}
		try {
			fsrEasu = loadProgram("/assets/pixelscale/shaders/fsr_easu.frag");
			fsrTemporal = loadProgram("/assets/pixelscale/shaders/fsr_temporal.frag");
			xessTemporal = loadProgram("/assets/pixelscale/shaders/xess_temporal.frag");
			fsrRcas = loadProgram("/assets/pixelscale/shaders/fsr_rcas.frag");
			flowDownsample = loadProgram("/assets/pixelscale/shaders/flow_downsample.frag");
			flowEst = loadProgram("/assets/pixelscale/shaders/flow_est.frag");
			flowSmooth = loadProgram("/assets/pixelscale/shaders/flow_smooth.frag");
			flowInterpolate = loadProgram("/assets/pixelscale/shaders/flow_interpolate.frag");
			handMaskProgram = loadProgram("/assets/pixelscale/shaders/hand_mask.frag");
			motionBlurProgram = loadProgram("/assets/pixelscale/shaders/motion_blur.frag");
			blitProgram = new ShaderProgram(RenderPearlShaderCompiler.translateFragment330To450("pixelscale:blit", RenderPearlShaderCompiler.BLIT_FRAG_330));

			dummyColor = ensureColorTarget(dev, "PixelScale dummyColor", dummyColor, 1, 1, GpuFormat.RGBA8_UNORM);
			dummyDepth = createTarget(dev, "PixelScale dummyDepth", DEPTH_DUMMY_USAGE, 1, 1, GpuFormat.D32_FLOAT);
			CommandEncoder enc = dev.createCommandEncoder();
			enc.clearColorTexture(dummyColor.tex, new Vector4f(0.0f, 0.0f, 0.0f, 1.0f));
			enc.clearDepthTexture(dummyDepth.tex, 0.0);

			// Pre-compile core RGBA8 / RGBA16F pipelines up front so shader compilation never hitches mid-fight
			RenderPassLayout rgba8 = getOrCreateLayout(GpuFormat.RGBA8_UNORM);
			RenderPassLayout rgba16f = getOrCreateLayout(GpuFormat.RGBA16_FLOAT);
			fsrEasu.getOrCompile(dev, rgba8, GpuFormat.RGBA8_UNORM);
			fsrTemporal.getOrCompile(dev, rgba8, GpuFormat.RGBA8_UNORM);
			xessTemporal.getOrCompile(dev, rgba8, GpuFormat.RGBA8_UNORM);
			fsrRcas.getOrCompile(dev, rgba8, GpuFormat.RGBA8_UNORM);
			flowDownsample.getOrCompile(dev, rgba8, GpuFormat.RGBA8_UNORM);
			flowEst.getOrCompile(dev, rgba16f, GpuFormat.RGBA16_FLOAT);
			flowSmooth.getOrCompile(dev, rgba16f, GpuFormat.RGBA16_FLOAT);
			flowInterpolate.getOrCompile(dev, rgba8, GpuFormat.RGBA8_UNORM);
			handMaskProgram.getOrCompile(dev, getOrCreateLayout(GpuFormat.RG8_UNORM), GpuFormat.RG8_UNORM);
			motionBlurProgram.getOrCompile(dev, rgba8, GpuFormat.RGBA8_UNORM);
			blitProgram.getOrCompile(dev, rgba8, GpuFormat.RGBA8_UNORM);

			initialized = true;
			PixelScaleLog.LOGGER.info(
				"PixelScale RenderPearl native backend initialized ({} / {}).",
				dev.getDeviceInfo().backendName(),
				dev.getDeviceInfo().name()
			);
			return true;
		} catch (Throwable t) {
			fatalInitFailed = true;
			failed = true;
			PixelScaleLog.LOGGER.error("PixelScale RenderPearl backend initialization failed; falling back to passthrough.", t);
			close();
			return false;
		}
	}

	private static ShaderProgram loadProgram(String path) throws Exception {
		return new ShaderProgram(RenderPearlShaderCompiler.loadAndTranslateFragment(path));
	}

	private boolean ensureWorldTargets(GpuDevice dev, int w, int h, int depthW, int depthH, GpuFormat colorFmt) {
		boolean colorResized = allocWorldFormat != colorFmt
			|| PixelScaleMath.needsTargetResize(allocWorldWidth, allocWorldHeight, w, h, prevColor != null && currColor != null);
		if (colorResized) {
			int w4 = Math.max(1, w / 4);
			int h4 = Math.max(1, h / 4);

			prevColor = ensureColorTarget(dev, "PixelScale prevColor", prevColor, w, h, colorFmt);
			currColor = ensureColorTarget(dev, "PixelScale currColor", currColor, w, h, colorFmt);
			midColor = ensureColorTarget(dev, "PixelScale midColor", midColor, w, h, colorFmt);

			prevPyr2 = ensureColorTarget(dev, "PixelScale prevPyr2", prevPyr2, w4, h4, GpuFormat.RGBA8_UNORM);
			currPyr2 = ensureColorTarget(dev, "PixelScale currPyr2", currPyr2, w4, h4, GpuFormat.RGBA8_UNORM);

			flowLevel2 = ensureColorTarget(dev, "PixelScale flowL2", flowLevel2, w4, h4, GpuFormat.RGBA16_FLOAT);
			if (backFlowLevel2 != null && (backFlowLevel2.width != w4 || backFlowLevel2.height != h4)) {
				closeTarget(backFlowLevel2);
				backFlowLevel2 = null;
			}
			flowSmoothedL2 = ensureColorTarget(dev, "PixelScale flowSmoothL2", flowSmoothedL2, w4, h4, GpuFormat.RGBA16_FLOAT);
			activeFlowSmoothed = null;

			allocWorldWidth = w;
			allocWorldHeight = h;
			allocWorldFormat = colorFmt;
			hasValidFlowThisCycle = false;
			hasValidBackFlowThisCycle = false;
			currStagedFinal = false;
			prevStagedFinal = false;
		}
		int maskW = Math.max(1, depthW);
		int maskH = Math.max(1, depthH);
		if (colorResized || allocDepthWidth != depthW || allocDepthHeight != depthH
			|| handMaskPrev == null || handMaskCurr == null || handMaskPrev.isClosed() || handMaskCurr.isClosed()) {
			handMaskPrev = ensureColorTarget(dev, "PixelScale handMaskPrev", handMaskPrev, maskW, maskH, GpuFormat.RG8_UNORM);
			handMaskCurr = ensureColorTarget(dev, "PixelScale handMaskCurr", handMaskCurr, maskW, maskH, GpuFormat.RG8_UNORM);
			allocDepthWidth = depthW;
			allocDepthHeight = depthH;
			currDepthValid = false;
			currUsingIrisDepth = false;
			currIrisDepthView = null;
			prevDepthValid = false;
			handMaskCurrValid = false;
			handMaskPrevValid = false;
		}
		return colorResized;
	}

	private void ensureNativeTargets(GpuDevice dev, PixelScaleConfig cfg, int nativeW, int nativeH, GpuFormat colorFmt) {
		float scale = cfg.getEffectiveRenderScale();
		boolean isDownscale = cfg.isUpscalingActive() && scale < 0.995f;
		boolean isSupersample = cfg.isUpscalingActive() && scale > 1.005f;
		boolean needTemporal = (isDownscale || cfg.isNativeAaActive()) && cfg.upscaleMode.isTemporal();
		boolean needIntermediate = isDownscale || isSupersample || needTemporal
			|| ((cfg.rcasAtNative || cfg.isRenderScaleModified()) && cfg.rcasSharpness > 0.001f);
		boolean needMotionBlur = cfg.isMotionBlurActive();

		if (!needIntermediate && !needMotionBlur) {
			closeTarget(fsrIntermediate); fsrIntermediate = null;
			closeTarget(fsrHistoryPrev); fsrHistoryPrev = null;
			closeTarget(fsrHistoryCurr); fsrHistoryCurr = null;
			closeTarget(motionBlurTarget); motionBlurTarget = null;
			fsrHistoryValid = false;
			allocNativeWidth = 0;
			allocNativeHeight = 0;
			allocNativeFormat = null;
			return;
		}
		if (!needIntermediate) {
			closeTarget(fsrIntermediate); fsrIntermediate = null;
		}
		if (!needTemporal) {
			closeTarget(fsrHistoryPrev); fsrHistoryPrev = null;
			closeTarget(fsrHistoryCurr); fsrHistoryCurr = null;
			fsrHistoryValid = false;
		}
		if (!needMotionBlur) {
			closeTarget(motionBlurTarget); motionBlurTarget = null;
		}

		boolean changed = (allocNativeWidth != nativeW || allocNativeHeight != nativeH || allocNativeFormat != colorFmt);
		if (needIntermediate && (fsrIntermediate == null || changed)) {
			fsrIntermediate = ensureColorTarget(dev, "PixelScale fsrIntermediate", fsrIntermediate, nativeW, nativeH, colorFmt);
		}
		if (needTemporal && (fsrHistoryPrev == null || fsrHistoryCurr == null || changed)) {
			fsrHistoryPrev = ensureColorTarget(dev, "PixelScale fsrHistPrev", fsrHistoryPrev, nativeW, nativeH, colorFmt);
			fsrHistoryCurr = ensureColorTarget(dev, "PixelScale fsrHistCurr", fsrHistoryCurr, nativeW, nativeH, colorFmt);
			fsrHistoryValid = false;
		}
		if (needMotionBlur && (motionBlurTarget == null || changed)) {
			motionBlurTarget = ensureColorTarget(dev, "PixelScale motionBlur", motionBlurTarget, nativeW, nativeH, colorFmt);
		}
		allocNativeWidth = nativeW;
		allocNativeHeight = nativeH;
		allocNativeFormat = colorFmt;
	}

	private void promoteStagedDepth(int worldW, int worldH) {
		if (stagedDepthValid && stagedUsingIrisDepth) {
			GpuTextureView irisView = (stagedIrisDepthView != null && !stagedIrisDepthView.isClosed()
				&& stagedIrisDepthView.texture() != null && !stagedIrisDepthView.texture().isClosed()
				&& stagedIrisDepthView.getWidth(0) == worldW && stagedIrisDepthView.getHeight(0) == worldH)
				? stagedIrisDepthView
				: getIrisDepthView(0, worldW, worldH);
			currIrisDepthView = irisView;
			currUsingIrisDepth = (irisView != null);
			currDepthValid = currUsingIrisDepth;
		} else if (stagedDepthValid && stagedDepth != null && !stagedDepth.isClosed()
			&& stagedDepth.width == worldW && stagedDepth.height == worldH) {
			RpTarget tmp = currDepth;
			currDepth = stagedDepth;
			stagedDepth = tmp;
			currUsingIrisDepth = false;
			currIrisDepthView = null;
			currDepthValid = true;
		} else {
			currUsingIrisDepth = false;
			currIrisDepthView = null;
			currDepthValid = false;
		}
		stagedUsingIrisDepth = false;
		stagedIrisDepthView = null;
		stagedDepthValid = false;
	}

	private void promoteStagedHandMask(int worldW, int worldH) {
		int maskW = Math.max(1, worldW);
		int maskH = Math.max(1, worldH);
		if (handMaskStagingValid && handMaskStaging != null && !handMaskStaging.isClosed()
			&& handMaskStaging.width == maskW && handMaskStaging.height == maskH) {
			RpTarget tmp = handMaskCurr;
			handMaskCurr = handMaskStaging;
			handMaskStaging = tmp;
			handMaskCurrValid = true;
		} else {
			handMaskCurrValid = false;
		}
		handMaskStagingValid = false;
	}

	private void swapHistoryBuffers() {
		RpTarget tmp = prevColor; prevColor = currColor; currColor = tmp;
		tmp = prevPyr2; prevPyr2 = currPyr2; currPyr2 = tmp;
		if (currUsingIrisDepth) {
			prevDepthValid = false;
		} else {
			tmp = prevDepth; prevDepth = currDepth; currDepth = tmp;
			prevDepthValid = currDepthValid;
		}
		currUsingIrisDepth = false;
		currIrisDepthView = null;
		currDepthValid = false;
		tmp = handMaskPrev; handMaskPrev = handMaskCurr; handMaskCurr = tmp;
		handMaskPrevValid = handMaskCurrValid;
		handMaskCurrValid = false;
		prevStagedFinal = currStagedFinal;
		currStagedFinal = false;
	}

	@Override
	public void releaseUnusedResources(PixelScaleConfig cfg) {
		if (!cfg.isUpscalingActive()) {
			closeTarget(fsrHistoryPrev); fsrHistoryPrev = null;
			closeTarget(fsrHistoryCurr); fsrHistoryCurr = null;
			fsrHistoryValid = false;
			if (!(cfg.rcasAtNative && cfg.rcasSharpness > 0.001f)) {
				closeTarget(fsrIntermediate); fsrIntermediate = null;
				if (motionBlurTarget == null) {
					allocNativeWidth = 0;
					allocNativeHeight = 0;
					allocNativeFormat = null;
				}
			}
		} else if (!cfg.upscaleMode.isTemporal()) {
			closeTarget(fsrHistoryPrev); fsrHistoryPrev = null;
			closeTarget(fsrHistoryCurr); fsrHistoryCurr = null;
			fsrHistoryValid = false;
		}
		if (!cfg.isMotionBlurActive()) {
			closeTarget(motionBlurTarget); motionBlurTarget = null;
		}
		if (!cfg.splitScreenCompare) {
			closeTarget(splitRawNativeBackup); splitRawNativeBackup = null;
		}
		if (!cfg.isFrameGenActive() && prevColor != null) {
			releaseFrameGenTargets();
		}
	}

	private void releaseFrameGenTargets() {
		closeTarget(prevColor); prevColor = null;
		closeTarget(currColor); currColor = null;
		closeTarget(midColor); midColor = null;
		closeTarget(prevPyr2); prevPyr2 = null;
		closeTarget(currPyr2); currPyr2 = null;
		closeTarget(flowLevel2); flowLevel2 = null;
		closeTarget(backFlowLevel2); backFlowLevel2 = null;
		closeTarget(flowSmoothedL2); flowSmoothedL2 = null;
		activeFlowSmoothed = null;
		closeTarget(prevDepth); prevDepth = null;
		closeTarget(postHandDepth); postHandDepth = null;
		closeTarget(handMaskStaging); handMaskStaging = null;
		closeTarget(handMaskCurr); handMaskCurr = null;
		closeTarget(handMaskPrev); handMaskPrev = null;
		allocWorldWidth = 0;
		allocWorldHeight = 0;
		allocWorldFormat = null;
		allocDepthWidth = 0;
		allocDepthHeight = 0;
		lastDepthWorldW = 0;
		lastDepthWorldH = 0;
		hasValidFlowThisCycle = false;
		hasValidBackFlowThisCycle = false;
		prevDepthValid = false;
		pendingIrisHandMask = false;
		pendingVanillaHandMask = false;
		handMaskStagingValid = false;
		handMaskCurrValid = false;
		handMaskPrevValid = false;
		currStagedFinal = false;
		prevStagedFinal = false;
	}

	@Override
	public void releaseTransientResources() {
		releaseFrameGenTargets();
		closeTarget(stagedDepth); stagedDepth = null;
		closeTarget(currDepth); currDepth = null;
		closeTarget(fsrIntermediate); fsrIntermediate = null;
		closeTarget(fsrHistoryPrev); fsrHistoryPrev = null;
		closeTarget(fsrHistoryCurr); fsrHistoryCurr = null;
		closeTarget(motionBlurTarget); motionBlurTarget = null;
		closeTarget(splitRawNativeBackup); splitRawNativeBackup = null;
		allocNativeWidth = 0;
		allocNativeHeight = 0;
		allocNativeFormat = null;
		clearTemporalHistory();
	}

	@Override
	public void clearTemporalHistory() {
		fsrHistoryValid = false;
		hasValidFlowThisCycle = false;
		hasValidBackFlowThisCycle = false;
		activeFlowSmoothed = null;
		stagedDepthValid = false;
		stagedUsingIrisDepth = false;
		stagedIrisDepthView = null;
		currDepthValid = false;
		currUsingIrisDepth = false;
		currIrisDepthView = null;
		prevDepthValid = false;
		pendingIrisHandMask = false;
		pendingVanillaHandMask = false;
		handMaskStagingValid = false;
		handMaskCurrValid = false;
		handMaskPrevValid = false;
		currStagedFinal = false;
		prevStagedFinal = false;
	}

	@Override
	public void close() {
		endGpuTimer(true);
		if (timestampPool != null) {
			try {
				timestampPool.close();
			} catch (Throwable ignored) {
			}
			timestampPool = null;
		}
		for (int i = 0; i < GPU_QUERY_RING; i++) {
			queryPending[i] = false;
		}
		queryActiveSlot = -1;

		releaseTransientResources();
		closeTarget(dummyColor); dummyColor = null;
		closeTarget(dummyDepth); dummyDepth = null;

		closeProgram(fsrEasu); fsrEasu = null;
		closeProgram(fsrTemporal); fsrTemporal = null;
		closeProgram(xessTemporal); xessTemporal = null;
		closeProgram(fsrRcas); fsrRcas = null;
		closeProgram(flowDownsample); flowDownsample = null;
		closeProgram(flowEst); flowEst = null;
		closeProgram(flowSmooth); flowSmooth = null;
		closeProgram(flowInterpolate); flowInterpolate = null;
		closeProgram(handMaskProgram); handMaskProgram = null;
		closeProgram(motionBlurProgram); motionBlurProgram = null;
		closeProgram(blitProgram); blitProgram = null;
		layoutsByFormat.clear();
		lastLoggedDepthSource = null;
		lastLoggedDepthFormat = null;
		initialized = false;
	}

	private static boolean isCopyableDepthTexture(GpuTexture tex) {
		return tex != null
			&& !tex.isClosed()
			&& (tex.usage() & GpuTexture.USAGE_COPY_SRC) != 0
			&& tex.getFormat().hasDepthAspect()
			&& !tex.getFormat().hasStencilAspect();
	}

	private static RpTarget ensureColorTarget(GpuDevice dev, String label, RpTarget cur, int w, int h, GpuFormat fmt) {
		if (cur != null && !cur.isClosed() && cur.width == w && cur.height == h && cur.format == fmt) {
			return cur;
		}
		closeTarget(cur);
		return createTarget(dev, label, COLOR_USAGE, w, h, fmt);
	}

	private static RpTarget ensureDepthTarget(GpuDevice dev, String label, RpTarget cur, int w, int h, GpuFormat fmt) {
		if (cur != null && !cur.isClosed() && cur.width == w && cur.height == h && cur.format == fmt) {
			return cur;
		}
		closeTarget(cur);
		return createTarget(dev, label, DEPTH_COPY_USAGE, w, h, fmt);
	}

	private static RpTarget createTarget(GpuDevice dev, String label, int usage, int w, int h, GpuFormat fmt) {
		GpuTexture tex = dev.createTexture(label, usage, fmt, w, h, 1, 1);
		GpuTextureView view = dev.createTextureView(tex);
		return new RpTarget(tex, view, w, h, fmt);
	}

	private static void closeTarget(RpTarget t) {
		if (t != null) {
			t.close();
		}
	}

	private static void closeProgram(ShaderProgram p) {
		if (p != null) {
			p.close();
		}
	}

	private record TextureBind(GpuTextureView view, GpuSampler sampler) {
	}

	private static final class RpTarget {
		final GpuTexture tex;
		final GpuTextureView view;
		final int width;
		final int height;
		final GpuFormat format;

		RpTarget(GpuTexture tex, GpuTextureView view, int width, int height, GpuFormat format) {
			this.tex = tex;
			this.view = view;
			this.width = width;
			this.height = height;
			this.format = format;
		}

		boolean isClosed() {
			return tex.isClosed() || view.isClosed();
		}

		void close() {
			try {
				if (!view.isClosed()) {
					view.close();
				}
			} catch (Throwable ignored) {
			}
			try {
				if (!tex.isClosed()) {
					tex.close();
				}
			} catch (Throwable ignored) {
			}
		}
	}

	private static final class ShaderProgram {
		final RenderPearlShaderCompiler.TranslatedFragment spec;
		volatile String uboUniformName = "Params";
		private final Map<GpuFormat, CompiledRenderPipeline> pipelines = new EnumMap<>(GpuFormat.class);

		ShaderProgram(RenderPearlShaderCompiler.TranslatedFragment spec) {
			this.spec = spec;
		}

		CompiledRenderPipeline getOrCompile(GpuDevice dev, RenderPassLayout layout, GpuFormat format) {
			CompiledRenderPipeline existing = pipelines.get(format);
			if (existing != null && !existing.isClosed()) {
				return existing;
			}
			SpvModule vertMod = null;
			SpvModule fragMod = null;
			try {
				ByteBuffer vertSpv = RenderPearlShaderCompiler.compileGlslToSpirv(
					spec.name() + ".vert", RenderPearlShaderCompiler.FULLSCREEN_VERT_450, ShaderType.VERTEX
				);
				vertMod = dev.createSpvModule(spec.name() + ".vert", vertSpv, ShaderType.VERTEX, "main");

				ByteBuffer fragSpv = RenderPearlShaderCompiler.compileGlslToSpirv(
					spec.name(), spec.glsl450Source(), ShaderType.FRAGMENT
				);
				fragMod = dev.createSpvModule(spec.name(), fragSpv, ShaderType.FRAGMENT, "main");

				List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms = new ArrayList<>();
				String foundUboName = null;
				for (SpvModule.Reflection.Descriptor d : fragMod.reflect().descriptors()) {
					boolean isUbo = (d.binding() == 0 && d.resourceType() == 1);
					if (isUbo) {
						foundUboName = d.name();
					}
					UniformType uType = isUbo
						? UniformType.UNIFORM_BUFFER
						: UniformType.COMBINED_IMAGE_SAMPLER;
					uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(d.name(), 0, d.binding(), uType, null));
				}
				this.uboUniformName = foundUboName;

				CompiledRenderPipeline.CreateInfo createInfo = new CompiledRenderPipeline.CreateInfo(
					"pixelscale:" + spec.name() + "@" + format.name(),
					List.of(vertMod, fragMod),
					List.of(),
					List.of(),
					List.copyOf(uniforms),
					0,
					null,
					PolygonMode.FILL,
					false,
					List.of(ColorTargetState.DEFAULT),
					PrimitiveTopology.TRIANGLES,
					layout.subpass(0)
				);
				CompiledRenderPipeline.Pending pending = dev.compilePipeline(createInfo);
				CompiledRenderPipeline compiled = (pending != null) ? pending.finishCompile() : null;
				if (compiled == null) {
					throw new IllegalStateException("RenderPearl compilePipeline returned null for " + spec.name());
				}
				pipelines.put(format, compiled);
				return compiled;
			} catch (RuntimeException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalStateException("Failed to compile RenderPearl pipeline for " + spec.name(), e);
			} finally {
				if (vertMod != null) {
					vertMod.close();
				}
				if (fragMod != null) {
					fragMod.close();
				}
			}
		}

		void close() {
			for (CompiledRenderPipeline p : pipelines.values()) {
				try {
					if (p != null && !p.isClosed()) {
						p.close();
					}
				} catch (Throwable ignored) {
				}
			}
			pipelines.clear();
		}
	}
}
