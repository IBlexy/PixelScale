package com.pixelscale.client.render;

/**
 * Pure-Java dimension scaling and history invalidation helpers shared between
 * {@link PixelScaleEngine} and offline unit tests.
 */
public final class PixelScaleMath {
	private static final int MIN_SCALED_DIMENSION = 64;
	private static final int DEFAULT_MAX_SUPERSAMPLE_DIM = 4096;
	private static final float SCALE_EPSILON = 1e-4f;

	private PixelScaleMath() {
	}

	public static int computeScaledDimension(int nativeSize, float scale) {
		return Math.max(MIN_SCALED_DIMENSION, Math.round(nativeSize * scale));
	}

	/**
	 * Computes aspect-preserving scaled dimensions for both downscaling (&lt; 100%) and supersampling
	 * (&gt; 100%), clamping supersampled dimensions to {@code min(glMaxTextureSize, 4096)} so 4K displays
	 * never allocate catastrophic 8K VRAM targets.
	 */
	public static int[] computeSafeScaledDimensions(int nativeW, int nativeH, float scale, int glMaxTextureSize) {
		int safeW = Math.max(MIN_SCALED_DIMENSION, nativeW);
		int safeH = Math.max(MIN_SCALED_DIMENSION, nativeH);
		int rawW = Math.max(MIN_SCALED_DIMENSION, Math.round(safeW * scale));
		int rawH = Math.max(MIN_SCALED_DIMENSION, Math.round(safeH * scale));
		if (scale <= 1.005f) {
			return new int[] { rawW, rawH };
		}
		int maxAllowed = Math.max(Math.max(safeW, safeH), Math.min(glMaxTextureSize > 0 ? glMaxTextureSize : DEFAULT_MAX_SUPERSAMPLE_DIM, DEFAULT_MAX_SUPERSAMPLE_DIM));
		int longest = Math.max(rawW, rawH);
		if (longest <= maxAllowed) {
			return new int[] { rawW, rawH };
		}
		float factor = (float) maxAllowed / (float) longest;
		return new int[] {
			Math.max(MIN_SCALED_DIMENSION, Math.round(rawW * factor)),
			Math.max(MIN_SCALED_DIMENSION, Math.round(rawH * factor))
		};
	}

	public static boolean shouldInvalidateHistory(
		int prevNativeW,
		int prevNativeH,
		float prevScale,
		int nextNativeW,
		int nextNativeH,
		float nextScale
	) {
		if (prevScale <= 0.0f) {
			return false;
		}
		return prevNativeW != nextNativeW
			|| prevNativeH != nextNativeH
			|| Math.abs(prevScale - nextScale) > SCALE_EPSILON;
	}

	public static boolean needsTargetResize(int currentW, int currentH, int targetW, int targetH, boolean hasTarget) {
		return !hasTarget || currentW != targetW || currentH != targetH;
	}

	public static int resolveEffectiveMultiplier(
		com.pixelscale.client.config.PixelScaleConfig.FrameGenMode mode,
		int measuredRealFps,
		int adaptiveMinBaseFps
	) {
		return resolveEffectiveMultiplier(mode, measuredRealFps, adaptiveMinBaseFps, 60, false);
	}

	public static int resolveEffectiveMultiplier(
		com.pixelscale.client.config.PixelScaleConfig.FrameGenMode mode,
		int measuredRealFps,
		int adaptiveMinBaseFps,
		int refreshRateHz,
		boolean ecoMode
	) {
		if (mode == null || mode == com.pixelscale.client.config.PixelScaleConfig.FrameGenMode.OFF) {
			return 1;
		}
		if (mode == com.pixelscale.client.config.PixelScaleConfig.FrameGenMode.MATCH_HZ) {
			int safeHz = Math.max(30, Math.min(480, refreshRateHz > 0 ? refreshRateHz : 60));
			if (measuredRealFps <= 0) {
				return 2;
			}
			if (measuredRealFps < adaptiveMinBaseFps) {
				return 1;
			}
			if (ecoMode) {
				return 2;
			}
			if (measuredRealFps >= safeHz - 2) {
				return 1;
			}
			int needed = (int) Math.ceil((double) safeHz / (double) measuredRealFps);
			int maxAllowed = (measuredRealFps < 42) ? 2 : 4;
			return Math.max(2, Math.min(maxAllowed, needed));
		}
		if (mode.adaptive) {
			if (measuredRealFps > 0 && measuredRealFps < adaptiveMinBaseFps) {
				return 1;
			}
			if (ecoMode) {
				return 2;
			}
			if (measuredRealFps >= adaptiveMinBaseFps + 15) {
				return 3;
			}
			return 2;
		}
		int mult = Math.max(2, Math.min(4, mode.baseMultiplier));
		return ecoMode ? Math.min(2, mult) : mult;
	}

	/**
	 * Target display frame rate for Eco / battery-saver mode (60..120 Hz so 2x FG renders only 30..60 real FPS).
	 */
	public static int computeEcoDisplayFps(int refreshRateHz) {
		int safeHz = (refreshRateHz > 0) ? refreshRateHz : 60;
		return Math.max(60, Math.min(120, safeHz));
	}

	/**
	 * Computes the nanosecond wait before starting a frame in Eco display-pacing mode.
	 * Held frames target a full display interval after the previous frame finished so generated
	 * frames are spaced evenly rather than bursting back-to-back. Real frames subtract their
	 * estimated render work time so slow real frames start immediately (zero pre-render input stall)
	 * while fast real frames still land cleanly on the target cadence.
	 */
	public static long computeEcoPacingWaitNs(
		long lastFrameEndNs,
		long nowNs,
		long targetIntervalNs,
		boolean isHeldFrame,
		float estimatedRealWorkMs
	) {
		if (lastFrameEndNs <= 0L || targetIntervalNs <= 0L) {
			return 0L;
		}
		long workReserveNs = 0L;
		if (!isHeldFrame && Float.isFinite(estimatedRealWorkMs) && estimatedRealWorkMs > 0.0f) {
			long clampedWorkNs = (long) (Math.min(100.0f, estimatedRealWorkMs) * 1_000_000.0f);
			workReserveNs = Math.min(targetIntervalNs, clampedWorkNs);
		}
		long desiredStartNs = lastFrameEndNs + targetIntervalNs - workReserveNs;
		long remainingNs = desiredStartNs - nowNs;
		if (remainingNs <= 250_000L || remainingNs >= 40_000_000L) {
			return 0L;
		}
		return remainingNs;
	}

	/**
	 * Resolves the base real FPS fed into Adaptive / Match-Hz Frame Generation decisions.
	 * When VSync or an FPS cap throttles real FPS, CPU-only submission time must never be mistaken
	 * for unthrottled GPU capability: unthrottled FPS is inferred strictly from
	 * {@code max(cpuWorkMs, gpuWorkMs)} when a valid GPU timer sample exists.
	 */
	public static int resolveAdaptiveBaseFps(
		int measuredRealFps,
		float smoothedCpuWorkMs,
		float smoothedGpuWorkMs,
		boolean gpuTimeValid,
		boolean displayCapped
	) {
		if (measuredRealFps <= 0 || !displayCapped) {
			return measuredRealFps;
		}
		if (!gpuTimeValid || !Float.isFinite(smoothedGpuWorkMs) || smoothedGpuWorkMs <= 0.2f || smoothedGpuWorkMs >= 250.0f) {
			return measuredRealFps;
		}
		float cpuMs = (Float.isFinite(smoothedCpuWorkMs) && smoothedCpuWorkMs > 0.2f && smoothedCpuWorkMs < 250.0f)
			? smoothedCpuWorkMs
			: 0.2f;
		float bottleneckMs = Math.max(cpuMs, smoothedGpuWorkMs);
		int unthrottledFps = Math.round(1000.0f / bottleneckMs);
		return Math.max(measuredRealFps, unthrottledFps);
	}

	public static int clampMultiplierForDisplayCap(int mult, boolean vsyncEnabled, int framerateLimit, int refreshRateHz) {
		if (mult <= 2) {
			return mult;
		}
		boolean hasExplicitFpsCap = framerateLimit > 0 && framerateLimit < 260;
		if (!vsyncEnabled && !hasExplicitFpsCap) {
			return mult;
		}
		int safeRefresh = Math.max(30, Math.min(360, refreshRateHz > 0 ? refreshRateHz : 60));
		int effectiveCapFps;
		if (hasExplicitFpsCap && vsyncEnabled) {
			effectiveCapFps = Math.min(framerateLimit, safeRefresh);
		} else if (hasExplicitFpsCap) {
			effectiveCapFps = framerateLimit;
		} else {
			effectiveCapFps = safeRefresh;
		}
		int result = mult;
		while (result > 2 && ((float) effectiveCapFps / (float) result) < 42.0f) {
			result--;
		}
		return result;
	}

	public static float computeFrameAlpha(int stepIndex, int multiplier) {
		return computeFrameAlpha(stepIndex, multiplier, false);
	}

	public static float computeFrameAlpha(int stepIndex, int multiplier, boolean lowLatency) {
		int clampedMult = Math.max(2, Math.min(4, multiplier));
		int clampedStep = Math.max(0, Math.min(clampedMult - 1, stepIndex));
		float baseAlpha = (float) (clampedStep + 1) / (float) clampedMult;
		if (!lowLatency || clampedStep == clampedMult - 1) {
			return baseAlpha;
		}
		return Math.min(0.95f, baseAlpha + (0.18f / (float) clampedMult));
	}

	/**
	 * Computes a 1-based radical inverse in the given prime base for Halton low-discrepancy sequences.
	 */
	public static float halton(int index, int base) {
		int i = Math.max(1, index);
		int b = Math.max(2, base);
		float f = 1.0f;
		float r = 0.0f;
		while (i > 0) {
			f /= (float) b;
			r += f * (float) (i % b);
			i /= b;
		}
		return r;
	}

	/**
	 * Returns an 8-phase Halton(2, 3) sub-pixel camera jitter offset in {@code [-0.5, +0.5]} pixels.
	 */
	public static float[] computeHaltonJitter(int frameIndex) {
		int phase = ((frameIndex % 8) + 8) % 8 + 1;
		float jx = halton(phase, 2) - 0.5f;
		float jy = halton(phase, 3) - 0.5f;
		return new float[] { jx, jy };
	}

	/**
	 * Computes the negative texture mipmap LOD bias for a lower render scale so block textures
	 * retain native-resolution mip sharpness during temporal or spatial upscaling.
	 */
	public static float computeMipLodBias(float renderScale) {
		float clamped = Math.max(0.33f, Math.min(1.00f, renderScale));
		if (clamped >= 0.995f) {
			return 0.0f;
		}
		return (float) (Math.log(clamped) / Math.log(2.0) - 0.35);
	}

	/**
	 * Mip LOD bias variant aware of whether real sub-pixel projection jitter is active. Without jitter,
	 * an extra negative offset only adds shimmering, so the bias is limited to {@code log2(scale)}.
	 */
	public static float computeMipLodBias(float renderScale, boolean projectionJitterActive) {
		if (projectionJitterActive) {
			return computeMipLodBias(renderScale);
		}
		float clamped = Math.max(0.33f, Math.min(1.00f, renderScale));
		if (clamped >= 0.995f) {
			return 0.0f;
		}
		return (float) (Math.log(clamped) / Math.log(2.0));
	}

	/**
	 * Converts a sub-pixel jitter offset (in scaled render-target pixels) into the NDC translation that
	 * must be pre-multiplied onto the camera projection matrix ({@code T * P}).
	 */
	public static float[] computeProjectionJitterNdc(float jitterPxX, float jitterPxY, int worldW, int worldH) {
		float ndcX = 2.0f * jitterPxX / Math.max(1.0f, (float) worldW);
		float ndcY = 2.0f * jitterPxY / Math.max(1.0f, (float) worldH);
		return new float[] { ndcX, ndcY };
	}

	/**
	 * Selects the work time used by Dynamic resolution: true GPU time when a timer query result is
	 * available (so CPU-bound scenes never drop resolution needlessly), otherwise CPU wall time.
	 */
	public static float selectDynamicWorkMs(float gpuMs, float cpuWallMs, boolean gpuValid) {
		if (gpuValid && gpuMs > 0.05f && gpuMs < 250.0f) {
			return gpuMs;
		}
		return cpuWallMs;
	}

	/**
	 * Returns true when 3D camera translation or orientation jumped discontinuously between real
	 * frames (e.g. ender pearl / chorus teleport > 5 blocks, or instant > ~81 deg rotation snap),
	 * signalling that temporal / FG history should be dropped for one cycle.
	 */
	public static boolean isCameraCut(
		double dx,
		double dy,
		double dz,
		org.joml.Matrix4f prevRot,
		org.joml.Matrix4f currRot
	) {
		if ((dx * dx + dy * dy + dz * dz) > 25.0) {
			return true;
		}
		if (prevRot != null && currRot != null) {
			float fwdDot = prevRot.m02() * currRot.m02()
				+ prevRot.m12() * currRot.m12()
				+ prevRot.m22() * currRot.m22();
			if (Float.isFinite(fwdDot) && fwdDot < 0.15f) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Computes true uninflated 1% Low FPS directly from actual presented frame-to-frame intervals
	 * (real + interpolated frames combined), using the standard slowest-1% mean
	 * ({@code worstCount = max(1, ceil(validCount * 0.01))}), matching {@code PixelScaleBenchmarkController}.
	 */
	public static int computeOnePercentLowFps(float[] intervalsMs, int count, int totalFpsCap) {
		int cap = totalFpsCap > 0 ? totalFpsCap : 1000;
		if (intervalsMs == null || count <= 0) {
			return totalFpsCap > 0 ? totalFpsCap : 0;
		}
		int n = Math.min(count, intervalsMs.length);
		float[] valid = new float[n];
		int validCount = 0;
		for (int i = 0; i < n; i++) {
			float v = intervalsMs[i];
			if (Float.isFinite(v) && v > 0.0f) {
				valid[validCount++] = v;
			}
		}
		if (validCount == 0) {
			return totalFpsCap > 0 ? totalFpsCap : 0;
		}
		java.util.Arrays.sort(valid, 0, validCount);
		int worstCount = Math.max(1, (int) Math.ceil(validCount * 0.01));
		double slowSum = 0.0;
		for (int i = validCount - worstCount; i < validCount; i++) {
			slowSum += valid[i];
		}
		double slowAvgMs = slowSum / worstCount;
		if (slowAvgMs <= 0.1) {
			return totalFpsCap > 0 ? totalFpsCap : 0;
		}
		return Math.max(1, Math.min(cap, (int) Math.round(1000.0 / slowAvgMs)));
	}

	/**
	 * Returns true when 3D camera translation, rotation, and projection matrices are effectively unchanged
	 * between consecutive real world frames, allowing fine-level optical flow pyramid passes to be skipped.
	 */
	public static boolean isCameraStationary(
		double dx,
		double dy,
		double dz,
		org.joml.Matrix4f prevRot,
		org.joml.Matrix4f currRot,
		org.joml.Matrix4f prevProj,
		org.joml.Matrix4f currProj
	) {
		if ((dx * dx + dy * dy + dz * dz) > 1e-7) {
			return false;
		}
		if (prevRot == null || currRot == null || prevProj == null || currProj == null) {
			return false;
		}
		return matrixMaxDiff(prevRot, currRot) < 1e-4f && matrixMaxDiff(prevProj, currProj) < 1e-4f;
	}

	private static float matrixMaxDiff(org.joml.Matrix4f a, org.joml.Matrix4f b) {
		float m = 0.0f;
		m = Math.max(m, Math.abs(a.m00() - b.m00()));
		m = Math.max(m, Math.abs(a.m01() - b.m01()));
		m = Math.max(m, Math.abs(a.m02() - b.m02()));
		m = Math.max(m, Math.abs(a.m10() - b.m10()));
		m = Math.max(m, Math.abs(a.m11() - b.m11()));
		m = Math.max(m, Math.abs(a.m12() - b.m12()));
		m = Math.max(m, Math.abs(a.m20() - b.m20()));
		m = Math.max(m, Math.abs(a.m21() - b.m21()));
		m = Math.max(m, Math.abs(a.m22() - b.m22()));
		m = Math.max(m, Math.abs(a.m32() - b.m32()));
		return m;
	}

	/**
	 * Computes the clamped pixel X split coordinate for live Split-Screen comparison.
	 */
	public static int computeSplitPixelX(int width, float splitFraction) {
		if (width <= 2) {
			return Math.max(1, width / 2);
		}
		float clamped = Math.max(0.10f, Math.min(0.90f, splitFraction));
		return Math.max(1, Math.min(width - 1, Math.round(width * clamped)));
	}

	public enum HardwareTier {
		INTEGRATED,
		ENTRY,
		MAINSTREAM,
		HIGH_END
	}

	private static final java.util.regex.Pattern RTX_PATTERN = java.util.regex.Pattern.compile("rtx\\s*a?(\\d{4})");
	private static final java.util.regex.Pattern GTX_PATTERN = java.util.regex.Pattern.compile("gtx\\s*(\\d{3,4})");
	private static final java.util.regex.Pattern RX_PATTERN = java.util.regex.Pattern.compile("\\brx\\s*(\\d{3,4})");
	private static final java.util.regex.Pattern ARC_DGPU_PATTERN = java.util.regex.Pattern.compile("arc\\S*\\s*(a[3-7]\\d{2}|b[5-7]\\d{2})");

	/**
	 * Classifies a {@code GL_RENDERER} string into a coarse hardware tier for the one-click preset.
	 */
	public static HardwareTier classifyHardware(String renderer) {
		if (renderer == null || renderer.isBlank()) {
			return HardwareTier.MAINSTREAM;
		}
		String r = renderer.toLowerCase(java.util.Locale.ROOT);
		if (r.contains("llvmpipe") || r.contains("softpipe") || r.contains("swiftshader") || r.contains("basic render")
			|| r.contains("mali") || r.contains("immortalis") || r.contains("adreno") || r.contains("powervr")
			|| r.contains("mobileglues") || r.contains("gl4es") || r.contains("ltw") || r.contains("large thin wrapper")
			|| r.contains("angle") || r.contains("virgl") || r.contains("turnip")
			|| r.contains("freedreno") || r.contains("panfrost") || r.contains("maleoon") || r.contains("xclipse")) {
			return HardwareTier.INTEGRATED;
		}
		boolean laptop = r.contains("laptop") || r.contains("mobile") || r.contains("max-q");

		java.util.regex.Matcher m = RTX_PATTERN.matcher(r);
		if (m.find()) {
			int n = Integer.parseInt(m.group(1));
			int series = n / 1000;
			int model = n % 100;
			HardwareTier t;
			if (model >= 80 || (model >= 70 && series >= 4)) {
				t = HardwareTier.HIGH_END;
			} else if (model >= 60) {
				t = HardwareTier.MAINSTREAM;
			} else {
				t = HardwareTier.ENTRY;
			}
			return laptop ? downgrade(t) : t;
		}
		m = GTX_PATTERN.matcher(r);
		if (m.find()) {
			int n = Integer.parseInt(m.group(1));
			boolean strong = n == 1080 || n == 1070 || n == 1660;
			return (strong && !laptop) ? HardwareTier.MAINSTREAM : HardwareTier.ENTRY;
		}
		if (r.contains("geforce mx") || r.matches(".*\\bmx\\s*\\d{3}.*")) {
			return HardwareTier.ENTRY;
		}
		m = RX_PATTERN.matcher(r);
		if (m.find()) {
			int n = Integer.parseInt(m.group(1));
			HardwareTier t;
			if (n < 1000) {
				t = HardwareTier.ENTRY;
			} else {
				int series = n / 1000;
				if (series == 9) {
					t = (n % 100) >= 70 ? HardwareTier.HIGH_END : HardwareTier.MAINSTREAM;
				} else {
					int d = (n / 100) % 10;
					if (d >= 8) {
						t = HardwareTier.HIGH_END;
					} else if (d == 7) {
						t = series >= 6 ? HardwareTier.HIGH_END : HardwareTier.MAINSTREAM;
					} else if (d == 6) {
						t = HardwareTier.MAINSTREAM;
					} else {
						t = HardwareTier.ENTRY;
					}
				}
			}
			return (laptop || r.contains(" m ") || r.matches(".*\\d{4}m\\b.*")) ? downgrade(t) : t;
		}
		if (r.contains("radeon") && (r.contains("graphics") || r.matches(".*\\b\\d{3}m\\b.*") || r.contains("vega"))) {
			return HardwareTier.INTEGRATED;
		}
		if (r.contains("intel")) {
			return ARC_DGPU_PATTERN.matcher(r).find() ? HardwareTier.MAINSTREAM : HardwareTier.INTEGRATED;
		}
		if (r.contains("apple")) {
			return (r.contains("pro") || r.contains("max") || r.contains("ultra")) ? HardwareTier.MAINSTREAM : HardwareTier.ENTRY;
		}
		if (r.contains("quadro") || r.contains("geforce") || r.contains("radeon")) {
			return HardwareTier.ENTRY;
		}
		return HardwareTier.MAINSTREAM;
	}

	private static HardwareTier downgrade(HardwareTier t) {
		return switch (t) {
			case HIGH_END -> HardwareTier.MAINSTREAM;
			case MAINSTREAM -> HardwareTier.ENTRY;
			default -> HardwareTier.INTEGRATED;
		};
	}

	/**
	 * Native resolution class used by the recommended preset: 0 = up to 1080p, 1 = 1440p, 2 = 4K and above.
	 */
	public static int classifyResolution(int nativeW, int nativeH) {
		long px = (long) Math.max(0, nativeW) * (long) Math.max(0, nativeH);
		if (px <= 0L || px <= 2_400_000L) {
			return 0;
		}
		if (px <= 4_200_000L) {
			return 1;
		}
		return 2;
	}

	private static final float[] DYNAMIC_SCALE_STEPS = { 0.50f, 0.59f, 0.67f, 0.77f, 0.88f, 0.95f };

	/**
	 * Adjusts dynamic render scale by one discrete step based on actual GPU/world render work time
	 * (in milliseconds, unaffected by VSync sleep) against the target frame budget with hysteresis.
	 */
	public static float computeDynamicScale(float currentScale, float realWorkMs, int targetFps) {
		int safeTargetFps = Math.max(30, Math.min(240, targetFps));
		float budgetMs = 1000.0f / (float) safeTargetFps;
		int bestIdx = 3; // default 0.77f
		float bestDist = Float.MAX_VALUE;
		for (int i = 0; i < DYNAMIC_SCALE_STEPS.length; i++) {
			float d = Math.abs(DYNAMIC_SCALE_STEPS[i] - currentScale);
			if (d < bestDist) {
				bestDist = d;
				bestIdx = i;
			}
		}
		if (realWorkMs > budgetMs * 1.08f && bestIdx > 0) {
			return DYNAMIC_SCALE_STEPS[bestIdx - 1];
		}
		if (realWorkMs < budgetMs * 0.76f && bestIdx < DYNAMIC_SCALE_STEPS.length - 1) {
			return DYNAMIC_SCALE_STEPS[bestIdx + 1];
		}
		return DYNAMIC_SCALE_STEPS[bestIdx];
	}

	/**
	 * Detects whether a JOML perspective projection matrix uses Reverse-Z directly
	 * from its {@code m32} translation term (positive for Reverse-Z, negative for Forward-Z).
	 * This automatically handles Minecraft 26.2+ Reverse-Z as well as Iris 1.11+
	 * UndoReverseZ when a shader pack is active.
	 */
	public static boolean isReverseZProjection(float m32, boolean fallback) {
		if (Math.abs(m32) <= 1e-6f) {
			return fallback;
		}
		return m32 > 0.0f;
	}

	/**
	 * Detects whether a JOML perspective projection matrix maps depth to {@code [0, 1]}
	 * (vs OpenGL {@code [-1, 1]}). For Reverse-Z ({@code m32 > 0}), {@code m22} is near
	 * {@code 0} for {@code [0, 1]} and near {@code +1} for {@code [-1, 1]}.
	 */
	public static boolean isZZeroToOneProjection(float m22, float m32, boolean irisShaderActive, boolean platformFallback) {
		if (m32 > 1e-6f) {
			return m22 < 0.5f;
		}
		if (irisShaderActive) {
			return false;
		}
		return platformFallback;
	}

	/**
	 * Exact algebraic equivalent of Iris {@code MatrixUtils.undoRevZ}: remaps a JOML Reverse-Z perspective
	 * projection ({@code m32 > 0}) into standard OpenGL Forward-Z {@code [-1, 1]} clip space without altering
	 * any finite or infinite far-plane distance, FOV, or sub-pixel jitter offset. Leaves Forward-Z matrices untouched.
	 */
	public static void normalizeIrisForwardZProjection(org.joml.Matrix4f proj) {
		if (proj == null || proj.m32() <= 1e-6f) {
			return;
		}
		boolean zZeroToOne = proj.m22() < 0.5f;
		if (zZeroToOne) {
			proj.m02(proj.m03() - 2.0f * proj.m02());
			proj.m12(proj.m13() - 2.0f * proj.m12());
			proj.m22(proj.m23() - 2.0f * proj.m22());
			proj.m32(proj.m33() - 2.0f * proj.m32());
		} else {
			proj.m02(-proj.m02());
			proj.m12(-proj.m12());
			proj.m22(-proj.m22());
			proj.m32(-proj.m32());
		}
	}

	/**
	 * Exact algebraic inverse of {@link #normalizeIrisForwardZProjection} for Vulkan Reverse-Z {@code [0, 1]}:
	 * converts a Forward-Z {@code [-1, 1]} projection ({@code m32 < 0}, such as Iris 1.12+'s {@code UndoReverseZFour})
	 * back to Reverse-Z {@code [0, 1]} matching Vulkan's raw GPU depth buffers ({@code clearDepth = 0.0}).
	 * Leaves already Reverse-Z matrices untouched.
	 */
	public static void normalizeVulkanReverseZProjection(org.joml.Matrix4f proj) {
		if (proj == null || proj.m32() >= -1e-6f) {
			return;
		}
		proj.m02(0.5f * (proj.m03() - proj.m02()));
		proj.m12(0.5f * (proj.m13() - proj.m12()));
		proj.m22(0.5f * (proj.m23() - proj.m22()));
		proj.m32(0.5f * (proj.m33() - proj.m32()));
	}

	/**
	 * Normalizes per-real-frame camera/flow displacement into consistent display-frame shutter exposure.
	 * Prevents frame-time spikes from pulsing blur width and prevents 2x/3x/4x Frame Generation from
	 * over-blurring by multiple display frames at once.
	 */
	public static float computeMotionBlurVelocityScale(float realFrameDtMs, int activeFgMultiplier, boolean fgActive) {
		float safeDtMs = (Float.isFinite(realFrameDtMs) && realFrameDtMs >= 1.5f && realFrameDtMs <= 120.0f)
			? realFrameDtMs
			: 16.667f;
		int mult = fgActive ? Math.max(2, Math.min(4, activeFgMultiplier)) : 1;
		float refShutterMs = 16.667f / (float) Math.sqrt((double) mult);
		float scale = refShutterMs / safeDtMs;
		return Math.max(0.20f, Math.min(1.85f, scale));
	}
}
