package com.pixelscale.client.render;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Safely queries Iris / Oculus shader pack state and keeps Iris's
 * {@code SystemTimeUniforms} ({@code frameTime}, {@code frameTimeCounter},
 * {@code frameCounter}) synchronized to real rendered world frames when
 * PixelScale Frame Generation skips intermediate {@code renderLevel} calls,
 * while preventing sub-millisecond held frames from zeroing {@code lastFrameTime}
 * (which otherwise freezes Iris GUI animations like {@code ShaderPackScreen}
 * button text alpha and background blur transitions).
 */
public final class IrisCompatBridge {
	private static final int IRIS_FRAME_COUNTER_MOD = 720720;
	private static final float IRIS_TIMER_WRAP_SECONDS = 3600.0f;

	private static final Object IRIS_API_INSTANCE;
	private static final Method IS_SHADER_PACK_IN_USE;
	private static final Field SHADOW_ACTIVE_FIELD;
	private static final Method ARE_SHADOWS_RENDERING_METHOD;

	private static final Object SYSTEM_COUNTER;
	private static final Field COUNTER_COUNT_FIELD;
	private static final Object SYSTEM_TIMER;
	private static final Field TIMER_FRAME_TIME_COUNTER_FIELD;
	private static final Field TIMER_LAST_FRAME_TIME_FIELD;
	private static final boolean SYSTEM_TIME_AVAILABLE;

	private static boolean hasSnapshot;
	private static boolean hadHeldFramesSinceLastReal;
	private static int savedCountAfterLastReal;
	private static float savedFrameTimeCounterAfterLastReal;
	private static long lastRealIrisStartNs;
	private static long currentRealIrisStartNs;
	private static long lastDisplayTimerNs;

	private static Class<?> lastScannedTargetClass;
	private static Field renderTargetDepthVersionField;
	private static Field renderTargetColorVersionField;
	private static int nextIrisBufferVersion = 100_000;
	private static Object lastIrisWorldTarget;
	private static int lastIrisDepthTexId;
	private static int lastIrisColorTexId;

	private static boolean pipelineReflectionChecked;
	private static Method irisGetPipelineManagerMethod;
	private static Method pipelineManagerGetNullableMethod;
	private static Class<?> lastPipelineClass;
	private static Field pipelineRenderTargetsField;
	private static Class<?> lastRenderTargetsClass;
	private static Field renderTargetsDestroyedField;
	private static Field renderTargetsHandDepthDirtyField;
	private static Field renderTargetsTranslucentDepthDirtyField;
	private static Method rtGetDepthMainMethod;
	private static Method rtGetDepthNoHandMethod;
	private static Method rtGetDepthNoTranslucentsMethod;
	private static Class<?> lastDepthTexClass;
	private static Method depthTexGetIdMethod;
	private static Method depthTexIsClosedMethod;

	private static boolean capturedStateChecked;
	private static Object capturedStateInstance;
	private static Method getGbufferProjMethod;

	static {
		Object api = null;
		Method method = null;
		for (String className : new String[] {
			"net.irisshaders.iris.api.v0.IrisApi",
			"net.coderbot.iris.api.v0.IrisApi"
		}) {
			try {
				Class<?> cls = Class.forName(className);
				api = cls.getMethod("getInstance").invoke(null);
				if (api != null) {
					method = cls.getMethod("isShaderPackInUse");
					break;
				}
			} catch (Throwable ignored) {
				api = null;
				method = null;
			}
		}
		IRIS_API_INSTANCE = api;
		IS_SHADER_PACK_IN_USE = method;

		Field shadowActive = null;
		for (String className : new String[] {
			"net.irisshaders.iris.shadows.ShadowRenderer",
			"net.coderbot.iris.shadows.ShadowRenderer"
		}) {
			try {
				Class<?> srClass = Class.forName(className);
				Field f = srClass.getDeclaredField("ACTIVE");
				f.setAccessible(true);
				shadowActive = f;
				break;
			} catch (Throwable ignored) {
			}
		}
		SHADOW_ACTIVE_FIELD = shadowActive;

		Method areShadowsRendering = null;
		for (String className : new String[] {
			"net.irisshaders.iris.shadows.ShadowRenderingState",
			"net.coderbot.iris.shadows.ShadowRenderingState"
		}) {
			try {
				Class<?> srsClass = Class.forName(className);
				areShadowsRendering = srsClass.getMethod("areShadowsCurrentlyBeingRendered");
				break;
			} catch (Throwable ignored) {
			}
		}
		ARE_SHADOWS_RENDERING_METHOD = areShadowsRendering;

		Object counterObj = null;
		Field countField = null;
		Object timerObj = null;
		Field ftCounterField = null;
		Field lastFtField = null;
		for (String className : new String[] {
			"net.irisshaders.iris.uniforms.SystemTimeUniforms",
			"net.coderbot.iris.uniforms.SystemTimeUniforms"
		}) {
			try {
				Class<?> stuClass = Class.forName(className);
				Object c = stuClass.getField("COUNTER").get(null);
				Object t = stuClass.getField("TIMER").get(null);
				if (c != null && t != null) {
					Field cf = c.getClass().getDeclaredField("count");
					Field ftc = t.getClass().getDeclaredField("frameTimeCounter");
					Field lft = t.getClass().getDeclaredField("lastFrameTime");
					cf.setAccessible(true);
					ftc.setAccessible(true);
					lft.setAccessible(true);
					counterObj = c;
					countField = cf;
					timerObj = t;
					ftCounterField = ftc;
					lastFtField = lft;
					break;
				}
			} catch (Throwable ignored) {
				counterObj = null;
				countField = null;
				timerObj = null;
				ftCounterField = null;
				lastFtField = null;
			}
		}
		SYSTEM_COUNTER = counterObj;
		COUNTER_COUNT_FIELD = countField;
		SYSTEM_TIMER = timerObj;
		TIMER_FRAME_TIME_COUNTER_FIELD = ftCounterField;
		TIMER_LAST_FRAME_TIME_FIELD = lastFtField;
		SYSTEM_TIME_AVAILABLE = (counterObj != null && timerObj != null);
	}

	private IrisCompatBridge() {
	}

	public static boolean isIrisLoaded() {
		return IRIS_API_INSTANCE != null;
	}

	public static boolean isShaderPackInUse() {
		if (IRIS_API_INSTANCE == null || IS_SHADER_PACK_IN_USE == null) {
			return false;
		}
		try {
			return Boolean.TRUE.equals(IS_SHADER_PACK_IN_USE.invoke(IRIS_API_INSTANCE));
		} catch (Throwable ignored) {
			return false;
		}
	}

	/**
	 * Returns true while Iris / Oculus is rendering shadow maps ({@code ShadowRenderer.ACTIVE}).
	 * Used so offscreen/scaled {@code RenderTarget.bindWrite} calls from mods during entity or
	 * block-entity shadow passes never clobber the active shadow map {@code glViewport}
	 * (e.g. {@code 2048x2048} / {@code 4096x4096}) before translucent water shadow caustics
	 * and underwater volumetric scattering ({@code shadowcolor0}/{@code shadowcolor1}) render.
	 */
	public static boolean isShadowPassActive() {
		if (SHADOW_ACTIVE_FIELD != null) {
			try {
				return SHADOW_ACTIVE_FIELD.getBoolean(null);
			} catch (Throwable ignored) {
			}
		}
		if (ARE_SHADOWS_RENDERING_METHOD != null) {
			try {
				return Boolean.TRUE.equals(ARE_SHADOWS_RENDERING_METHOD.invoke(null));
			} catch (Throwable ignored) {
			}
		}
		return false;
	}

	public static void onHeldFrameSkipped() {
		hadHeldFramesSinceLastReal = true;
	}

	/**
	 * Ensures {@code SystemTimeUniforms.TIMER.lastFrameTime} is never left at {@code 0.0f}
	 * when Iris UI screens (e.g. {@code ShaderPackScreen}) update their {@code SmoothedFloat}
	 * button/blur fade transitions during {@code extractRenderState} or {@code render}.
	 * Does not disturb the saved real-frame shader snapshot.
	 */
	public static void ensureNonZeroTimerForUi(long nowNs) {
		if (!SYSTEM_TIME_AVAILABLE) {
			return;
		}
		try {
			float currentLastFt = TIMER_LAST_FRAME_TIME_FIELD.getFloat(SYSTEM_TIMER);
			if (currentLastFt <= 0.0002f) {
				float dtSec = computeDisplayDtSec(nowNs);
				TIMER_LAST_FRAME_TIME_FIELD.setFloat(SYSTEM_TIMER, dtSec);
			}
			lastDisplayTimerNs = nowNs;
		} catch (Throwable ignored) {
		}
	}

	/**
	 * Called during {@code PRESENT_HELD_REAL_FRAME} after Iris's {@code GameRenderer.render HEAD}
	 * hook ({@code iris$startFrame}) has run, so sub-millisecond held frames do not leave
	 * {@code lastFrameTime = 0.0f} for GUI transitions on the current or next frame.
	 */
	public static void onHeldFrameAfterStartFrame(long nowNs) {
		if (!SYSTEM_TIME_AVAILABLE) {
			return;
		}
		try {
			float dtSec = computeDisplayDtSec(nowNs);
			float currentLastFt = TIMER_LAST_FRAME_TIME_FIELD.getFloat(SYSTEM_TIMER);
			if (currentLastFt <= 0.0002f) {
				TIMER_LAST_FRAME_TIME_FIELD.setFloat(SYSTEM_TIMER, dtSec);
			}
			lastDisplayTimerNs = nowNs;
		} catch (Throwable ignored) {
		}
	}

	private static float computeDisplayDtSec(long nowNs) {
		if (lastDisplayTimerNs <= 0L) {
			return 0.008f;
		}
		long diffNs = nowNs - lastDisplayTimerNs;
		if (diffNs <= 0L || diffNs > 500_000_000L) {
			return 0.008f;
		}
		return Math.max(0.001f, Math.min(0.1f, diffNs / 1_000_000_000.0f));
	}

	/**
	 * Called right before a real {@code renderLevel} pass runs.
	 * In Iris 1.11+ (MC 1.21.11+ / 26.x), Iris advances {@code SystemTimeUniforms}
	 * at {@code GameRenderer.render} HEAD on every display frame including held frames.
	 * Sub-millisecond held frames cause integer-ms truncation to set {@code frameTime = 0.0},
	 * freezing shader timers (such as IterationT's intro title fadeout, auto-exposure,
	 * cloud movement, and TAA jitter cadence). This restores exact real-frame timing.
	 */
	public static void onBeforeRealLevelRender(long nowNs) {
		currentRealIrisStartNs = nowNs;
		lastDisplayTimerNs = nowNs;
		boolean hadHeld = hadHeldFramesSinceLastReal;
		hadHeldFramesSinceLastReal = false;

		if (!SYSTEM_TIME_AVAILABLE) {
			return;
		}
		try {
			int currentCount = COUNTER_COUNT_FIELD.getInt(SYSTEM_COUNTER);
			float currentFtCounter = TIMER_FRAME_TIME_COUNTER_FIELD.getFloat(SYSTEM_TIMER);
			float currentLastFt = TIMER_LAST_FRAME_TIME_FIELD.getFloat(SYSTEM_TIMER);

			// Check if Iris already called beginFrame() at GameRenderer.render HEAD
			// (as opposed to legacy Iris 1.7.x which calls beginFrame() later inside LevelRenderer).
			if (!hasSnapshot) {
				if (currentCount > 0 && currentLastFt <= 0.0f) {
					TIMER_LAST_FRAME_TIME_FIELD.setFloat(SYSTEM_TIMER, 0.016f);
				}
				return;
			}

			boolean irisAlreadyTicked = (currentCount != savedCountAfterLastReal);
			if (!irisAlreadyTicked) {
				return;
			}

			long elapsedNs = nowNs - lastRealIrisStartNs;
			float trueDtSec = (elapsedNs > 0L)
				? Math.max(0.001f, Math.min(0.5f, elapsedNs / 1_000_000_000.0f))
				: 0.016f;

			boolean likelyReset = (currentCount < savedCountAfterLastReal && savedCountAfterLastReal < (IRIS_FRAME_COUNTER_MOD - 1000))
				|| (currentFtCounter + 0.5f < savedFrameTimeCounterAfterLastReal && savedFrameTimeCounterAfterLastReal < (IRIS_TIMER_WRAP_SECONDS - 10.0f))
				|| (elapsedNs > 1_500_000_000L);

			if (likelyReset) {
				if (currentLastFt <= 0.0f) {
					TIMER_LAST_FRAME_TIME_FIELD.setFloat(SYSTEM_TIMER, trueDtSec);
				}
				return;
			}

			if (hadHeld || currentLastFt <= 0.0f) {
				int nextCount = (savedCountAfterLastReal + 1) % IRIS_FRAME_COUNTER_MOD;
				float nextFtCounter = savedFrameTimeCounterAfterLastReal + trueDtSec;
				if (nextFtCounter >= IRIS_TIMER_WRAP_SECONDS) {
					nextFtCounter %= IRIS_TIMER_WRAP_SECONDS;
				}
				COUNTER_COUNT_FIELD.setInt(SYSTEM_COUNTER, nextCount);
				TIMER_LAST_FRAME_TIME_FIELD.setFloat(SYSTEM_TIMER, trueDtSec);
				TIMER_FRAME_TIME_COUNTER_FIELD.setFloat(SYSTEM_TIMER, nextFtCounter);
			}
		} catch (Throwable ignored) {
		}
	}

	/**
	 * Snapshots Iris's real-frame counter/timer after a real world pass completes.
	 */
	public static void onAfterRealLevelRender() {
		if (!SYSTEM_TIME_AVAILABLE) {
			return;
		}
		try {
			savedCountAfterLastReal = COUNTER_COUNT_FIELD.getInt(SYSTEM_COUNTER);
			savedFrameTimeCounterAfterLastReal = TIMER_FRAME_TIME_COUNTER_FIELD.getFloat(SYSTEM_TIMER);
			lastRealIrisStartNs = (currentRealIrisStartNs > 0L) ? currentRealIrisStartNs : System.nanoTime();
			hasSnapshot = true;
		} catch (Throwable ignored) {
		}
	}

	public static void resetTimingState() {
		hasSnapshot = false;
		hadHeldFramesSinceLastReal = false;
		currentRealIrisStartNs = 0L;
		lastRealIrisStartNs = 0L;
		lastDisplayTimerNs = 0L;
	}

	private static boolean ensureTargetVersionFields(Object renderTarget) {
		if (renderTargetDepthVersionField != null
			&& renderTargetDepthVersionField.getDeclaringClass().isInstance(renderTarget)) {
			return true;
		}
		Class<?> targetClass = renderTarget.getClass();
		if (lastScannedTargetClass == targetClass) {
			return false;
		}
		Field foundDepth = null;
		Field foundColor = null;
		for (Class<?> cls = targetClass; cls != null && cls != Object.class; cls = cls.getSuperclass()) {
			try {
				foundDepth = cls.getDeclaredField("iris$depthBufferVersion");
			} catch (NoSuchFieldException ignored) {
			}
			try {
				foundColor = cls.getDeclaredField("iris$colorBufferVersion");
			} catch (NoSuchFieldException ignored) {
			}
			if (foundDepth == null || foundColor == null) {
				for (Field f : cls.getDeclaredFields()) {
					if (f.getType() != int.class) {
						continue;
					}
					String name = f.getName();
					if (foundDepth == null && name.endsWith("depthBufferVersion")) {
						foundDepth = f;
					} else if (foundColor == null && name.endsWith("colorBufferVersion")) {
						foundColor = f;
					}
				}
			}
			if (foundDepth != null) {
				foundDepth.setAccessible(true);
				if (foundColor != null) {
					foundColor.setAccessible(true);
				}
				renderTargetDepthVersionField = foundDepth;
				renderTargetColorVersionField = foundColor;
				lastScannedTargetClass = targetClass;
				return true;
			}
		}
		lastScannedTargetClass = targetClass;
		return false;
	}

	/**
	 * Ensures Iris's {@code RenderTargets.resizeIfNeeded} detects every switch between
	 * native and scaled world targets or recreated buffers, even when a freshly created
	 * {@code TextureTarget} starts with {@code iris$depthBufferVersion == 0}.
	 */
	public static void syncActiveWorldTarget(Object renderTarget, int depthTexId, int colorTexId) {
		if (renderTarget == null) {
			return;
		}
		if (renderTarget == lastIrisWorldTarget
			&& depthTexId == lastIrisDepthTexId
			&& colorTexId == lastIrisColorTexId) {
			return;
		}
		if (!ensureTargetVersionFields(renderTarget)) {
			return;
		}
		try {
			int curDepthVer = renderTargetDepthVersionField.getInt(renderTarget);
			int curColorVer = (renderTargetColorVersionField != null)
				? renderTargetColorVersionField.getInt(renderTarget)
				: curDepthVer;
			int uniqueVer = Math.max(nextIrisBufferVersion, Math.max(curDepthVer, curColorVer)) + 1;
			nextIrisBufferVersion = uniqueVer;
			renderTargetDepthVersionField.setInt(renderTarget, uniqueVer);
			if (renderTargetColorVersionField != null) {
				renderTargetColorVersionField.setInt(renderTarget, uniqueVer);
			}
			lastIrisWorldTarget = renderTarget;
			lastIrisDepthTexId = depthTexId;
			lastIrisColorTexId = colorTexId;
		} catch (Throwable ignored) {
		}
	}

	public static void invalidateWorldTargetSync() {
		lastIrisWorldTarget = null;
		lastIrisDepthTexId = 0;
		lastIrisColorTexId = 0;
	}

	/**
	 * Reads Iris's active {@code CapturedRenderingState.INSTANCE.getGbufferProjection()} matrix into {@code out}
	 * when a shader pack is active. In MC 26.2+ (where vanilla uses Reverse-Z), Iris applies {@code UndoReverseZ}
	 * so its depth buffers ({@code depthtex0/1/2}) use standard Forward-Z matching {@code gbufferProjection}.
	 */
	public static boolean tryGetIrisGbufferProjection(org.joml.Matrix4f out) {
		if (out == null || !isShaderPackInUse()) {
			return false;
		}
		try {
			if (!capturedStateChecked) {
				capturedStateChecked = true;
				for (String clsName : new String[] {
					"net.irisshaders.iris.uniforms.CapturedRenderingState",
					"net.coderbot.iris.uniforms.CapturedRenderingState"
				}) {
					try {
						Class<?> cls = Class.forName(clsName);
						Object inst = cls.getField("INSTANCE").get(null);
						Method getter = cls.getMethod("getGbufferProjection");
						if (inst != null && getter != null) {
							capturedStateInstance = inst;
							getGbufferProjMethod = getter;
							break;
						}
					} catch (Throwable ignored) {
					}
				}
			}
			if (capturedStateInstance == null || getGbufferProjMethod == null) {
				return false;
			}
			Object matObj = getGbufferProjMethod.invoke(capturedStateInstance);
			if (matObj instanceof org.joml.Matrix4fc m4c) {
				if (Float.isFinite(m4c.m00()) && Float.isFinite(m4c.m11())
					&& Math.abs(m4c.m00()) > 1e-5f && Math.abs(m4c.m11()) > 1e-5f
					&& Math.abs(m4c.m32()) > 1e-6f) {
					out.set(m4c);
					return true;
				}
			}
		} catch (Throwable ignored) {
		}
		return false;
	}

	/**
	 * Queries a persistent, private OpenGL Iris / Oculus scene depth texture GL ID
	 * ({@code depthtex2} / {@code noHand} preferred, falling back to {@code depthtex1} / {@code noTranslucents}).
	 * <p>
	 * Intentionally never returns {@code RenderTargets.getDepthTexture()} ({@code currentDepthTexture}),
	 * because that texture aliases {@code mainRenderTarget.getDepthTexture()}, which vanilla
	 * {@code GameRenderer.render3dHud} ({@code clearDepthTexture(..., 0.0D)} on MC 26.2/26.3) and
	 * {@code RenderSystem.clear(GL_DEPTH_BUFFER_BIT)} ({@code 1.0} on MC 1.20.1–26.1) wipe immediately
	 * after {@code captureWorldDepth} returns and before {@code onRealWorldRendered} samples it.
	 * Returns {@code 0} when neither private Iris copy is populated yet so callers fall back to copying
	 * main depth prior to the hand clear.
	 */
	public static int getOpenGlSceneDepthTexture() {
		try {
			Object renderTargets = resolveActiveIrisRenderTargets();
			return extractOpenGlSceneDepthFromRenderTargets(renderTargets);
		} catch (Throwable ignored) {
			return 0;
		}
	}

	static int extractOpenGlSceneDepthFromRenderTargets(Object renderTargets) {
		if (renderTargets == null) {
			return 0;
		}
		try {
			ensureRenderTargetsReflection(renderTargets.getClass());
			if (renderTargetsDestroyedField != null && renderTargetsDestroyedField.getBoolean(renderTargets)) {
				return 0;
			}
			int mainId = 0;
			if (rtGetDepthMainMethod != null) {
				mainId = extractOpenGlTextureId(rtGetDepthMainMethod.invoke(renderTargets));
			}
			boolean handDirty = renderTargetsHandDepthDirtyField != null
				&& renderTargetsHandDepthDirtyField.getBoolean(renderTargets);
			if (!handDirty && rtGetDepthNoHandMethod != null) {
				int noHandId = extractOpenGlTextureId(rtGetDepthNoHandMethod.invoke(renderTargets));
				if (noHandId > 0 && noHandId != mainId) {
					return noHandId;
				}
			}
			boolean translucentDirty = renderTargetsTranslucentDepthDirtyField != null
				&& renderTargetsTranslucentDepthDirtyField.getBoolean(renderTargets);
			if (!translucentDirty && rtGetDepthNoTranslucentsMethod != null) {
				int noTransId = extractOpenGlTextureId(rtGetDepthNoTranslucentsMethod.invoke(renderTargets));
				if (noTransId > 0 && noTransId != mainId) {
					return noTransId;
				}
			}
		} catch (Throwable ignored) {
		}
		return 0;
	}

	private static Object resolveActiveIrisRenderTargets() throws Exception {
		if (!pipelineReflectionChecked) {
			pipelineReflectionChecked = true;
			for (String prefix : new String[] { "net.irisshaders.iris", "net.coderbot.iris" }) {
				try {
					Class<?> irisCls = Class.forName(prefix + ".Iris");
					Method getPm = irisCls.getMethod("getPipelineManager");
					Class<?> pmCls = Class.forName(prefix + ".pipeline.PipelineManager");
					Method getPipe = pmCls.getMethod("getPipelineNullable");
					irisGetPipelineManagerMethod = getPm;
					pipelineManagerGetNullableMethod = getPipe;
					break;
				} catch (Throwable ignored) {
				}
			}
		}
		if (irisGetPipelineManagerMethod == null || pipelineManagerGetNullableMethod == null) {
			return null;
		}
		Object pm = irisGetPipelineManagerMethod.invoke(null);
		if (pm == null) {
			return null;
		}
		Object pipeline = pipelineManagerGetNullableMethod.invoke(pm);
		if (pipeline == null) {
			return null;
		}
		Field rtField = resolveRenderTargetsField(pipeline.getClass());
		return (rtField != null) ? rtField.get(pipeline) : null;
	}

	private static Field findDeclaredField(Class<?> root, String name) {
		for (Class<?> c = root; c != null && c != Object.class; c = c.getSuperclass()) {
			try {
				Field f = c.getDeclaredField(name);
				f.setAccessible(true);
				return f;
			} catch (NoSuchFieldException ignored) {
			}
		}
		return null;
	}

	private static void ensureRenderTargetsReflection(Class<?> rtClass) {
		if (lastRenderTargetsClass == rtClass) {
			return;
		}
		Field destroyed = findDeclaredField(rtClass, "destroyed");
		Field handDirty = findDeclaredField(rtClass, "handDepthDirty");
		Field translucentDirty = findDeclaredField(rtClass, "translucentDepthDirty");
		Method mainDepth = null;
		for (String mName : new String[] { "getDepthTexture", "getCurrentDepthTexture" }) {
			try {
				Method m = rtClass.getMethod(mName);
				if (m.getParameterCount() == 0) {
					m.setAccessible(true);
					mainDepth = m;
					break;
				}
			} catch (NoSuchMethodException ignored) {
			}
		}
		Method noHand = null;
		Method noTrans = null;
		try {
			noHand = rtClass.getMethod("getDepthTextureNoHand");
			noHand.setAccessible(true);
		} catch (NoSuchMethodException ignored) {
		}
		try {
			noTrans = rtClass.getMethod("getDepthTextureNoTranslucents");
			noTrans.setAccessible(true);
		} catch (NoSuchMethodException ignored) {
		}
		renderTargetsDestroyedField = destroyed;
		renderTargetsHandDepthDirtyField = handDirty;
		renderTargetsTranslucentDepthDirtyField = translucentDirty;
		rtGetDepthMainMethod = mainDepth;
		rtGetDepthNoHandMethod = noHand;
		rtGetDepthNoTranslucentsMethod = noTrans;
		lastRenderTargetsClass = rtClass;
	}

	/**
	 * Queries the active OpenGL Iris / Oculus pipeline's pre-hand ({@code depthtex2} / {@code noHand})
	 * and post-hand pre-translucent ({@code depthtex1} / {@code noTranslucents}) depth texture IDs.
	 * Supports Iris 1.6–1.8 ({@code DepthTexture.getTextureId}), Iris 1.9–1.11 ({@code GpuTexture.iris$getGlId}
	 * / {@code GlTexture.glId}), and Oculus ({@code net.coderbot.iris.*}). Zero allocation per frame.
	 */
	public static boolean getOpenGlHandDepthTextures(int[] outPrePostTexIds) {
		if (outPrePostTexIds == null || outPrePostTexIds.length < 2) {
			return false;
		}
		outPrePostTexIds[0] = 0;
		outPrePostTexIds[1] = 0;
		try {
			Object renderTargets = resolveActiveIrisRenderTargets();
			return extractOpenGlHandDepthFromRenderTargets(renderTargets, outPrePostTexIds);
		} catch (Throwable ignored) {
			return false;
		}
	}

	static boolean extractOpenGlHandDepthFromRenderTargets(Object renderTargets, int[] outPrePostTexIds) {
		if (renderTargets == null || outPrePostTexIds == null || outPrePostTexIds.length < 2) {
			return false;
		}
		outPrePostTexIds[0] = 0;
		outPrePostTexIds[1] = 0;
		try {
			ensureRenderTargetsReflection(renderTargets.getClass());
			if (rtGetDepthNoHandMethod == null || rtGetDepthNoTranslucentsMethod == null) {
				return false;
			}
			if (renderTargetsDestroyedField != null && renderTargetsDestroyedField.getBoolean(renderTargets)) {
				return false;
			}
			if ((renderTargetsHandDepthDirtyField != null && renderTargetsHandDepthDirtyField.getBoolean(renderTargets))
				|| (renderTargetsTranslucentDepthDirtyField != null && renderTargetsTranslucentDepthDirtyField.getBoolean(renderTargets))) {
				return false;
			}
			Object preTex = rtGetDepthNoHandMethod.invoke(renderTargets);
			Object postTex = rtGetDepthNoTranslucentsMethod.invoke(renderTargets);
			int preId = extractOpenGlTextureId(preTex);
			int postId = extractOpenGlTextureId(postTex);
			if (preId > 0 && postId > 0 && preId != postId) {
				outPrePostTexIds[0] = preId;
				outPrePostTexIds[1] = postId;
				return true;
			}
		} catch (Throwable ignored) {
		}
		return false;
	}

	private static Field resolveRenderTargetsField(Class<?> pipelineClass) {
		if (lastPipelineClass == pipelineClass) {
			return pipelineRenderTargetsField;
		}
		Field found = null;
		for (Class<?> c = pipelineClass; c != null && c != Object.class; c = c.getSuperclass()) {
			try {
				found = c.getDeclaredField("renderTargets");
				found.setAccessible(true);
				break;
			} catch (NoSuchFieldException ignored) {
			}
		}
		pipelineRenderTargetsField = found;
		lastPipelineClass = pipelineClass;
		return found;
	}

	private static int extractOpenGlTextureId(Object texObj) {
		if (texObj == null) {
			return 0;
		}
		if (texObj instanceof Integer id) {
			return id > 0 ? id : 0;
		}
		try {
			Class<?> cls = texObj.getClass();
			if (lastDepthTexClass != cls) {
				Method idMethod = null;
				for (String name : new String[] { "getTextureId", "iris$getGlId", "glId" }) {
					try {
						Method m = cls.getMethod(name);
						if (m.getReturnType() == int.class) {
							m.setAccessible(true);
							idMethod = m;
							break;
						}
					} catch (NoSuchMethodException ignored) {
					}
				}
				Method closedMethod = null;
				try {
					Method m = cls.getMethod("isClosed");
					if (m.getReturnType() == boolean.class) {
						m.setAccessible(true);
						closedMethod = m;
					}
				} catch (NoSuchMethodException ignored) {
				}
				depthTexGetIdMethod = idMethod;
				depthTexIsClosedMethod = closedMethod;
				lastDepthTexClass = cls;
			}
			if (depthTexGetIdMethod == null) {
				return 0;
			}
			if (depthTexIsClosedMethod != null && Boolean.TRUE.equals(depthTexIsClosedMethod.invoke(texObj))) {
				return 0;
			}
			Object res = depthTexGetIdMethod.invoke(texObj);
			return (res instanceof Integer i) ? i : 0;
		} catch (Throwable ignored) {
			return 0;
		}
	}
}
