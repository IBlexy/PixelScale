package com.pixelscale.test;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.gl.GlDepthTarget2D;
import com.pixelscale.client.render.IrisCompatBridge;
import com.pixelscale.client.render.PixelScaleEngine;
import com.pixelscale.client.render.PixelScaleMath;
import com.pixelscale.client.render.PixelScalePlatform;
import com.pixelscale.client.render.SpatialGuiCompatBridge;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PixelScaleTest {
	private static final List<String> SHADER_RESOURCES = List.of(
		"/assets/pixelscale/shaders/fullscreen.vert",
		"/assets/pixelscale/shaders/fsr_easu.frag",
		"/assets/pixelscale/shaders/fsr_temporal.frag",
		"/assets/pixelscale/shaders/xess_temporal.frag",
		"/assets/pixelscale/shaders/fsr_rcas.frag",
		"/assets/pixelscale/shaders/flow_downsample.frag",
		"/assets/pixelscale/shaders/flow_est.frag",
		"/assets/pixelscale/shaders/flow_smooth.frag",
		"/assets/pixelscale/shaders/flow_interpolate.frag",
		"/assets/pixelscale/shaders/hand_mask.frag",
		"/assets/pixelscale/shaders/motion_blur.frag"
	);

	@Test
	void configClampingAndPresetsBehaveCorrectly(@TempDir Path tempDir) throws Exception {
		PixelScaleConfig cfg = new PixelScaleConfig();
		assertEquals(6, cfg.configVersion);
		assertTrue(cfg.enabled);
		assertEquals(PixelScaleConfig.Profile.CUSTOM, cfg.activeProfile);
		assertEquals(PixelScaleConfig.FrameGenMode.ON_2X, cfg.frameGenMode);
		assertFalse(cfg.ecoMode);
		assertFalse(cfg.rcasAtNative);
		assertEquals(0.0f, cfg.motionBlurStrength, 1e-4f);
		assertFalse(cfg.autoOpenFirstRunWizard);
		assertTrue(cfg.subPixelJitter);
		assertTrue(cfg.negativeMipBias);
		assertTrue(cfg.showFrameTimeGraph);
		assertFalse(cfg.splitScreenCompare);
		assertEquals(0.50f, cfg.splitScreenPosition, 1e-4f);
		assertEquals(PixelScaleConfig.UpscaleMode.OFF, cfg.upscaleMode);
		assertEquals(PixelScaleConfig.UpscaleQuality.OFF, cfg.upscaleQuality);
		assertTrue(cfg.showF3DebugInfo);
		assertFalse(cfg.showHudOverlay);
		assertEquals(1.0f, cfg.getEffectiveRenderScale(), 1e-4f);
		assertTrue(cfg.isFrameGenActive());
		assertFalse(cfg.isUpscalingActive());
		assertFalse(cfg.isMotionBlurActive());

		PixelScaleConfig.setConfigDir(tempDir);
		try {
			Files.writeString(tempDir.resolve("pixelscale.json"), """
				{
				  "configVersion": 2,
				  "enabled": true,
				  "showHudOverlay": true,
				  "showF3DebugInfo": false
				}
				""");
			PixelScaleConfig migrated = PixelScaleConfig.load();
			assertEquals(6, migrated.configVersion);
			assertFalse(migrated.enabled);
			assertFalse(migrated.showHudOverlay);
			assertTrue(migrated.showF3DebugInfo);
			assertTrue(migrated.subPixelJitter);
			assertTrue(migrated.showFrameTimeGraph);
			assertFalse(migrated.splitScreenCompare);
			assertEquals(PixelScaleConfig.UpscaleMode.OFF, migrated.upscaleMode);

			// Old config with upscaleMode=FSR1_SPATIAL while upscaleQuality=OFF must clamp to UpscaleMode.OFF
			Files.writeString(tempDir.resolve("pixelscale.json"), """
				{
				  "configVersion": 4,
				  "enabled": true,
				  "upscaleMode": "FSR1_SPATIAL",
				  "upscaleQuality": "OFF"
				}
				""");
			PixelScaleConfig inconsistent = PixelScaleConfig.load();
			assertTrue(inconsistent.enabled);
			assertEquals(PixelScaleConfig.UpscaleMode.OFF, inconsistent.upscaleMode);
			assertFalse(inconsistent.isUpscalingActive());

			// Saved ecoMode=true / BATTERY profile must always start OFF on mod startup
			Files.writeString(tempDir.resolve("pixelscale.json"), """
				{
				  "configVersion": 6,
				  "activeProfile": "BATTERY",
				  "enabled": true,
				  "frameGenMode": "ON_2X",
				  "ecoMode": true,
				  "triFastOpticalFlow": "AUTO"
				}
				""");
			PixelScaleConfig startupEcoReset = PixelScaleConfig.load();
			assertFalse(startupEcoReset.ecoMode);
			assertEquals(PixelScaleConfig.Profile.CUSTOM, startupEcoReset.activeProfile);
		} finally {
			PixelScaleConfig.setConfigDir(null);
		}

		cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.ULTRA_QUALITY);
		assertEquals(PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL, cfg.upscaleMode);
		assertTrue(cfg.isUpscalingActive());
		assertEquals(0.77f, cfg.getEffectiveRenderScale(), 1e-4f);

		cfg.applyUpscaleModeSelection(PixelScaleConfig.UpscaleMode.OFF);
		assertEquals(PixelScaleConfig.UpscaleQuality.OFF, cfg.upscaleQuality);
		assertFalse(cfg.isUpscalingActive());
		assertEquals(1.0f, cfg.getEffectiveRenderScale(), 1e-4f);

		cfg.applyUpscaleModeSelection(PixelScaleConfig.UpscaleMode.FSR1_SPATIAL);
		assertEquals(PixelScaleConfig.UpscaleQuality.ULTRA_QUALITY, cfg.upscaleQuality);
		assertTrue(cfg.isUpscalingActive());
		assertFalse(cfg.upscaleMode.isTemporal());

		cfg.applyUpscaleModeSelection(PixelScaleConfig.UpscaleMode.XESS_TEMPORAL);
		assertEquals(PixelScaleConfig.UpscaleQuality.ULTRA_QUALITY, cfg.upscaleQuality);
		assertTrue(cfg.isUpscalingActive());
		assertTrue(cfg.upscaleMode.isTemporal());

		cfg.applyCustomRenderScaleSelection(0.85f);
		assertEquals(PixelScaleConfig.UpscaleQuality.CUSTOM, cfg.upscaleQuality);
		assertEquals(0.85f, cfg.getEffectiveRenderScale(), 1e-4f);
		assertTrue(cfg.isUpscalingActive());

		cfg.applyUpscaleModeSelection(PixelScaleConfig.UpscaleMode.OFF);
		cfg.applyCustomRenderScaleSelection(0.70f);
		assertEquals(PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL, cfg.upscaleMode);
		assertTrue(cfg.isUpscalingActive());

		cfg.upscaleQuality = PixelScaleConfig.UpscaleQuality.CUSTOM;
		cfg.customRenderScale = 0.20f;
		cfg.rcasSharpness = 1.80f;
		cfg.adaptiveMinBaseFps = 5;
		cfg.targetDynamicFps = 10;
		cfg.clampValues();
		assertEquals(0.33f, cfg.customRenderScale, 1e-4f);
		assertEquals(1.00f, cfg.rcasSharpness, 1e-4f);
		assertEquals(15, cfg.adaptiveMinBaseFps);
		assertEquals(30, cfg.targetDynamicFps);

		cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.ULTRA_PERFORMANCE);
		assertEquals(0.33f, cfg.getEffectiveRenderScale(), 1e-4f);
		assertTrue(cfg.isUpscalingActive());

		cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.DYNAMIC);
		assertTrue(cfg.getEffectiveRenderScale() >= 0.50f && cfg.getEffectiveRenderScale() <= 0.95f);
		assertTrue(cfg.isUpscalingActive());

		cfg.enabled = false;
		assertEquals(1.0f, cfg.getEffectiveRenderScale(), 1e-4f);
		assertFalse(cfg.isUpscalingActive());
		assertFalse(cfg.isFrameGenActive());
	}

	@Test
	void scaledDimensionsAndResizeInvalidationBehaveCorrectly() {
		assertEquals(986, PixelScaleMath.computeScaledDimension(1280, 0.77f));
		assertEquals(554, PixelScaleMath.computeScaledDimension(720, 0.77f));
		assertEquals(64, PixelScaleMath.computeScaledDimension(100, 0.50f));

		assertEquals(1, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.OFF, 60, 28));
		assertEquals(2, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.ON_2X, 60, 28));
		assertEquals(3, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.ON_3X, 60, 28));
		assertEquals(4, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.ON_4X, 60, 28));
		assertEquals(1, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.ADAPTIVE_2X, 20, 28));
		assertEquals(2, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.ADAPTIVE_2X, 34, 28));
		assertEquals(3, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.ADAPTIVE_2X, 50, 28));

		assertEquals(0.50f, PixelScaleMath.computeFrameAlpha(0, 2), 1e-5f);
		assertEquals(1.00f, PixelScaleMath.computeFrameAlpha(1, 2), 1e-5f);
		assertEquals(1.0f / 3.0f, PixelScaleMath.computeFrameAlpha(0, 3), 1e-5f);
		assertEquals(2.0f / 3.0f, PixelScaleMath.computeFrameAlpha(1, 3), 1e-5f);
		assertEquals(1.00f, PixelScaleMath.computeFrameAlpha(2, 3), 1e-5f);
		assertEquals(0.25f, PixelScaleMath.computeFrameAlpha(0, 4), 1e-5f);
		assertEquals(0.50f, PixelScaleMath.computeFrameAlpha(1, 4), 1e-5f);
		assertEquals(0.75f, PixelScaleMath.computeFrameAlpha(2, 4), 1e-5f);
		assertEquals(1.00f, PixelScaleMath.computeFrameAlpha(3, 4), 1e-5f);
		assertTrue(PixelScaleMath.computeFrameAlpha(0, 2, true) > PixelScaleMath.computeFrameAlpha(0, 2, false));
		assertEquals(1.00f, PixelScaleMath.computeFrameAlpha(1, 2, true), 1e-5f);

		// Halton(2, 3) sub-pixel jitter sequence in [-0.5, +0.5]
		for (int i = 0; i < 8; i++) {
			float[] j = PixelScaleMath.computeHaltonJitter(i);
			assertEquals(2, j.length);
			assertTrue(j[0] >= -0.5f && j[0] <= 0.5f);
			assertTrue(j[1] >= -0.5f && j[1] <= 0.5f);
		}

		// Negative Mipmap LOD bias calculation
		assertEquals(0.0f, PixelScaleMath.computeMipLodBias(1.0f), 1e-4f);
		assertTrue(PixelScaleMath.computeMipLodBias(0.67f) < -0.8f);
		assertTrue(PixelScaleMath.computeMipLodBias(0.33f) < PixelScaleMath.computeMipLodBias(0.67f));

		// GPU work-time dynamic scale adjustment with deadband hysteresis
		assertEquals(0.67f, PixelScaleMath.computeDynamicScale(0.77f, 16.0f, 90), 1e-4f);
		assertEquals(0.77f, PixelScaleMath.computeDynamicScale(0.77f, 10.5f, 90), 1e-4f);
		assertEquals(0.88f, PixelScaleMath.computeDynamicScale(0.77f, 5.0f, 90), 1e-4f);

		assertFalse(PixelScaleMath.shouldInvalidateHistory(0, 0, -1.0f, 1280, 720, 1.0f));
		assertFalse(PixelScaleMath.shouldInvalidateHistory(1280, 720, 1.0f, 1280, 720, 1.0f));
		assertTrue(PixelScaleMath.shouldInvalidateHistory(1280, 720, 1.0f, 1280, 720, 0.77f));
		assertTrue(PixelScaleMath.shouldInvalidateHistory(1280, 720, 0.77f, 1920, 1080, 0.77f));

		assertTrue(PixelScaleMath.needsTargetResize(1280, 720, 1280, 720, false));
		assertTrue(PixelScaleMath.needsTargetResize(1280, 720, 986, 554, true));
		assertFalse(PixelScaleMath.needsTargetResize(986, 554, 986, 554, true));

		// Display-cap multiplier clamping (VSync & explicit FPS cap vs Unlimited)
		assertEquals(4, PixelScaleMath.clampMultiplierForDisplayCap(4, false, 260, 60));
		assertEquals(3, PixelScaleMath.clampMultiplierForDisplayCap(3, false, 260, 60));
		assertEquals(2, PixelScaleMath.clampMultiplierForDisplayCap(2, false, 60, 60));
		assertEquals(2, PixelScaleMath.clampMultiplierForDisplayCap(4, false, 120, 144));
		assertEquals(2, PixelScaleMath.clampMultiplierForDisplayCap(3, false, 120, 144));
		assertEquals(3, PixelScaleMath.clampMultiplierForDisplayCap(4, true, 260, 144));
		assertEquals(2, PixelScaleMath.clampMultiplierForDisplayCap(4, true, 260, 60));
		assertEquals(4, PixelScaleMath.clampMultiplierForDisplayCap(4, true, 260, 240));
		assertEquals(2, PixelScaleMath.clampMultiplierForDisplayCap(4, true, 90, 240));

		// Reverse-Z and [0, 1] vs [-1, 1] projection detection (MC 1.20.1-26.3 + Iris UndoReverseZ)
		float fov = (float) Math.toRadians(70.0);
		float aspect = 16.0f / 9.0f;
		Matrix4f fwdGl = new Matrix4f().setPerspective(fov, aspect, 0.05f, 1000.0f, false);
		assertFalse(PixelScaleMath.isReverseZProjection(fwdGl.m32(), true));
		assertFalse(PixelScaleMath.isZZeroToOneProjection(fwdGl.m22(), fwdGl.m32(), false, false));

		Matrix4f fwdZeroToOne = new Matrix4f().setPerspective(fov, aspect, 0.05f, 1000.0f, true);
		assertFalse(PixelScaleMath.isReverseZProjection(fwdZeroToOne.m32(), true));
		assertTrue(PixelScaleMath.isZZeroToOneProjection(fwdZeroToOne.m22(), fwdZeroToOne.m32(), false, true));
		assertFalse(PixelScaleMath.isZZeroToOneProjection(fwdZeroToOne.m22(), fwdZeroToOne.m32(), true, true));

		Matrix4f revZeroToOne = new Matrix4f().setPerspective(fov, aspect, 1000.0f, 0.05f, true);
		assertTrue(PixelScaleMath.isReverseZProjection(revZeroToOne.m32(), false));
		assertTrue(PixelScaleMath.isZZeroToOneProjection(revZeroToOne.m22(), revZeroToOne.m32(), false, false));

		Matrix4f revGl = new Matrix4f().setPerspective(fov, aspect, 1000.0f, 0.05f, false);
		assertTrue(PixelScaleMath.isReverseZProjection(revGl.m32(), false));
		assertFalse(PixelScaleMath.isZZeroToOneProjection(revGl.m22(), revGl.m32(), false, true));

		// Depth format matching for strict AMD glBlitFramebuffer(GL_DEPTH_BUFFER_BIT)
		assertEquals(GL30.GL_DEPTH_COMPONENT32F, GlDepthTarget2D.normalizeDepthInternalFormat(GL30.GL_DEPTH_COMPONENT32F));
		assertEquals(GL14.GL_DEPTH_COMPONENT24, GlDepthTarget2D.normalizeDepthInternalFormat(GL14.GL_DEPTH_COMPONENT24));
		assertEquals(GL30.GL_DEPTH24_STENCIL8, GlDepthTarget2D.normalizeDepthInternalFormat(GL30.GL_DEPTH24_STENCIL8));
		assertEquals(GL30.GL_DEPTH32F_STENCIL8, GlDepthTarget2D.normalizeDepthInternalFormat(GL30.GL_DEPTH32F_STENCIL8));
		assertEquals(GL30.GL_DEPTH24_STENCIL8, GlDepthTarget2D.normalizeDepthInternalFormat(GL30.GL_DEPTH_STENCIL));
		assertEquals(GL14.GL_DEPTH_COMPONENT24, GlDepthTarget2D.normalizeDepthInternalFormat(org.lwjgl.opengl.GL11.GL_DEPTH_COMPONENT));
		assertEquals(GL30.GL_DEPTH_COMPONENT32F, GlDepthTarget2D.normalizeDepthInternalFormat(0));
		assertTrue(GlDepthTarget2D.isDepthStencilFormat(GL30.GL_DEPTH24_STENCIL8));
		assertTrue(GlDepthTarget2D.isDepthStencilFormat(GL30.GL_DEPTH32F_STENCIL8));
		assertFalse(GlDepthTarget2D.isDepthStencilFormat(GL30.GL_DEPTH_COMPONENT32F));
		assertFalse(GlDepthTarget2D.isDepthStencilFormat(GL14.GL_DEPTH_COMPONENT24));
	}

	@Test
	void allGlslShadersExistAndTargetGlsl330Core() throws Exception {
		for (String path : SHADER_RESOURCES) {
			try (InputStream stream = PixelScaleConfig.class.getResourceAsStream(path)) {
				assertNotNull(stream, "Missing shader resource: " + path);
				String src = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
				assertTrue(src.contains("#version 330 core"), "Shader missing #version 330 core: " + path);
				assertTrue(src.contains("void main()"), "Shader missing void main(): " + path);
			}
		}
	}

	@Test
	void translationFilesAreValidJsonWithMatchingKeys() throws Exception {
		Gson gson = new Gson();
		Type mapType = new TypeToken<Map<String, String>>() {}.getType();

		Map<String, String> en;
		Map<String, String> tr;
		try (InputStream s = PixelScaleTest.class.getResourceAsStream("/assets/pixelscale/lang/en_us.json")) {
			assertNotNull(s);
			en = gson.fromJson(new String(s.readAllBytes(), StandardCharsets.UTF_8), mapType);
		}
		try (InputStream s = PixelScaleTest.class.getResourceAsStream("/assets/pixelscale/lang/tr_tr.json")) {
			assertNotNull(s);
			tr = gson.fromJson(new String(s.readAllBytes(), StandardCharsets.UTF_8), mapType);
		}
		assertEquals(en.keySet(), tr.keySet(), "en_us.json and tr_tr.json keys must match");

		try (InputStream icon = PixelScaleTest.class.getResourceAsStream("/assets/pixelscale/icon.png")) {
			assertNotNull(icon, "Missing mod icon.png");
			byte[] header = icon.readNBytes(4);
			assertArrayEquals(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47}, header);
		}
	}

	@Test
	void irisCompatAndMotionShaderGuardsArePresent() throws Exception {
		assertFalse(IrisCompatBridge.isIrisLoaded());
		assertDoesNotThrow(() -> {
			IrisCompatBridge.resetTimingState();
			IrisCompatBridge.ensureNonZeroTimerForUi(1_000_000_000L);
			IrisCompatBridge.onHeldFrameSkipped();
			IrisCompatBridge.onHeldFrameAfterStartFrame(1_008_000_000L);
			IrisCompatBridge.onBeforeRealLevelRender(1_016_000_000L);
			IrisCompatBridge.onAfterRealLevelRender();
		});

		for (Field field : IrisCompatBridge.class.getDeclaredFields()) {
			assertNotEquals("TIMER_LAST_START_TIME_FIELD", field.getName(),
				"IrisCompatBridge must not touch TIMER.lastStartTime (Util.getNanos() vs System.nanoTime() mismatch)");
		}

		String flowEst = readShader("/assets/pixelscale/shaders/flow_est.frag");
		assertTrue(flowEst.contains("pureSky"));
		assertTrue(flowEst.contains("computeReprojFlowAtDepth"));
		assertTrue(flowEst.contains("handOverSky"));
		assertTrue(flowEst.contains("reflCands"));

		String flowSmooth = readShader("/assets/pixelscale/shaders/flow_smooth.frag");
		assertTrue(flowSmooth.contains("centerFlow.w > 1.5"));
		assertTrue(flowSmooth.contains("flowDiff"));
		assertTrue(flowSmooth.contains("uHasBackFlow"));

		String flowInterp = readShader("/assets/pixelscale/shaders/flow_interpolate.frag");
		assertTrue(flowInterp.contains("flowData.w > 1.85"));
		assertTrue(flowInterp.contains("isPureSky"));
		assertTrue(flowInterp.contains("smoothstep(0.18, 0.78, agreement)"));
		assertTrue(flowInterp.contains("uHasHandMask"));
		assertTrue(flowInterp.contains("uHasBackFlow"));
		assertTrue(flowInterp.contains("uStaticSceneBlend"));

		String handMask = readShader("/assets/pixelscale/shaders/hand_mask.frag");
		assertTrue(handMask.contains("uPreDepthTex"));
		assertTrue(handMask.contains("uPostDepthTex"));
		assertTrue(handMask.contains("uDepthCleared"));

		String fsrEasu = readShader("/assets/pixelscale/shaders/fsr_easu.frag");
		assertTrue(fsrEasu.contains("uJitterOffset"));
	}

	@Test
	void v120ProjectionJitterGpuDynamicScalePresetsAndHudBehaveCorrectly(@TempDir Path tempDir) {
		// 1. Exact projective sub-pixel jitter NDC shift verification
		float fov = (float) Math.toRadians(70.0);
		Matrix4f unjittered = new Matrix4f().setPerspective(fov, 16.0f / 9.0f, 0.05f, 1000.0f, false);
		float[] ndcShift = PixelScaleMath.computeProjectionJitterNdc(0.5f, -0.25f, 1000, 500);
		assertEquals(0.001f, ndcShift[0], 1e-6f);
		assertEquals(-0.001f, ndcShift[1], 1e-6f);

		Matrix4f jittered = new Matrix4f(unjittered).translateLocal(ndcShift[0], ndcShift[1], 0.0f);
		org.joml.Vector4f clipBase = new org.joml.Vector4f(2.0f, -1.0f, -10.0f, 1.0f).mul(unjittered);
		org.joml.Vector4f clipJit = new org.joml.Vector4f(2.0f, -1.0f, -10.0f, 1.0f).mul(jittered);
		assertEquals((clipBase.x / clipBase.w) + ndcShift[0], clipJit.x / clipJit.w, 1e-5f);
		assertEquals((clipBase.y / clipBase.w) + ndcShift[1], clipJit.y / clipJit.w, 1e-5f);

		// 2. Jitter-aware vs non-jitter Mipmap LOD bias
		assertTrue(PixelScaleMath.computeMipLodBias(0.67f, true) < PixelScaleMath.computeMipLodBias(0.67f, false));
		assertEquals(0.0f, PixelScaleMath.computeMipLodBias(1.0f, false), 1e-5f);

		// 3. Async GPU timer vs CPU bottleneck separation in Dynamic Resolution
		assertEquals(4.2f, PixelScaleMath.selectDynamicWorkMs(4.2f, 19.5f, true), 1e-4f);
		assertEquals(19.5f, PixelScaleMath.selectDynamicWorkMs(0.0f, 19.5f, false), 1e-4f);
		// CPU-bound scene (GPU 4.2ms, CPU 19.5ms @ 90 FPS target) must step UP scale, not drop it
		assertEquals(0.88f, PixelScaleMath.computeDynamicScale(0.77f, PixelScaleMath.selectDynamicWorkMs(4.2f, 19.5f, true), 90), 1e-4f);

		// 4. Stationary camera & split-screen coordinate clamping
		Matrix4f rotA = new Matrix4f().identity();
		Matrix4f rotB = new Matrix4f().rotateY(0.15f);
		assertTrue(PixelScaleMath.isCameraStationary(0.0, 0.0, 0.0, rotA, rotA, unjittered, unjittered));
		assertFalse(PixelScaleMath.isCameraStationary(0.2, 0.0, 0.0, rotA, rotA, unjittered, unjittered));
		assertFalse(PixelScaleMath.isCameraStationary(0.0, 0.0, 0.0, rotA, rotB, unjittered, unjittered));
		assertEquals(960, PixelScaleMath.computeSplitPixelX(1920, 0.50f));
		assertEquals(192, PixelScaleMath.computeSplitPixelX(1920, 0.01f));
		assertEquals(1728, PixelScaleMath.computeSplitPixelX(1920, 0.99f));

		// 5. Hardware tier classification & one-click recommended preset
		assertEquals(PixelScaleMath.HardwareTier.INTEGRATED, PixelScaleMath.classifyHardware("Intel(R) Iris(R) Xe Graphics"));
		assertEquals(PixelScaleMath.HardwareTier.ENTRY, PixelScaleMath.classifyHardware("NVIDIA GeForce MX250/PCIe/SSE2"));
		assertEquals(PixelScaleMath.HardwareTier.ENTRY, PixelScaleMath.classifyHardware("NVIDIA GeForce GTX 1650/PCIe/SSE2"));
		assertEquals(PixelScaleMath.HardwareTier.MAINSTREAM, PixelScaleMath.classifyHardware("AMD Radeon RX 6600"));
		assertEquals(PixelScaleMath.HardwareTier.HIGH_END, PixelScaleMath.classifyHardware("NVIDIA GeForce RTX 4080 SUPER/PCIe/SSE2"));
		assertEquals(PixelScaleMath.HardwareTier.MAINSTREAM, PixelScaleMath.classifyHardware("NVIDIA GeForce RTX 4080 Laptop GPU"));

		PixelScaleConfig.setConfigDir(tempDir);
		try {
			PixelScaleConfig cfg = new PixelScaleConfig();
			String s1 = cfg.applyRecommendedPreset(PixelScaleMath.HardwareTier.INTEGRATED, 1920, 1080, false);
			assertTrue(cfg.enabled);
			assertTrue(cfg.fastOpticalFlow);
			assertEquals(PixelScaleConfig.FrameGenMode.ADAPTIVE_2X, cfg.frameGenMode);
			assertEquals(PixelScaleConfig.UpscaleQuality.QUALITY, cfg.upscaleQuality);
			assertTrue(s1.contains("INTEGRATED") && s1.contains("67%") && s1.contains("1286x724"), s1);

			String s2 = cfg.applyRecommendedPreset(PixelScaleMath.HardwareTier.HIGH_END, 3840, 2160, true);
			assertEquals(PixelScaleConfig.FrameGenMode.ON_2X, cfg.frameGenMode);
			assertEquals(PixelScaleConfig.UpscaleQuality.QUALITY, cfg.upscaleQuality);
			assertFalse(cfg.fastOpticalFlow);
			assertTrue(s2.contains("4K + Shaders"), s2);

			cfg.enabled = false;
			assertTrue(cfg.toggleSplitScreenCompare());
			assertTrue(cfg.enabled);
			assertTrue(cfg.splitScreenCompare);
			assertFalse(cfg.toggleSplitScreenCompare());
			assertFalse(cfg.splitScreenCompare);
		} finally {
			PixelScaleConfig.setConfigDir(null);
		}

		// 6. Mini frame-time graph & HUD element rendering
		assertEquals(0xCC4AF2A1, com.pixelscale.client.render.PixelScaleTelemetry.computeGraphBarColor(12.0f));
		assertEquals(0xCCF5C84C, com.pixelscale.client.render.PixelScaleTelemetry.computeGraphBarColor(22.0f));
		assertEquals(0xCCF25C5C, com.pixelscale.client.render.PixelScaleTelemetry.computeGraphBarColor(40.0f));
		assertTrue(com.pixelscale.client.render.PixelScaleTelemetry.computeGraphBarHeight(25.0f, 20) == 10);
	}

	@Test
	void irisWorldTargetSyncPreventsVersionCollisions() {
		DummyRenderTarget nativeRt = new DummyRenderTarget();
		DummyTextureTarget scaledRt = new DummyTextureTarget();

		try {
			IrisCompatBridge.invalidateWorldTargetSync();

			IrisCompatBridge.syncActiveWorldTarget(nativeRt, 10, 11);
			int vNative1 = nativeRt.getDepthVer();
			assertTrue(vNative1 > 0);
			assertEquals(vNative1, nativeRt.getColorVer());

			IrisCompatBridge.syncActiveWorldTarget(scaledRt, 20, 21);
			int vScaled1 = scaledRt.getDepthVer();
			assertTrue(vScaled1 > vNative1, "New scaled target starting at 0 must bump above native version");
			assertEquals(vScaled1, scaledRt.getColorVer());

			// Steady-state same target & texture IDs should be a no-op
			IrisCompatBridge.syncActiveWorldTarget(scaledRt, 20, 21);
			assertEquals(vScaled1, scaledRt.getDepthVer());

			// Simulating resize 77% -> 67% with new texture IDs
			IrisCompatBridge.syncActiveWorldTarget(scaledRt, 22, 23);
			int vScaled2 = scaledRt.getDepthVer();
			assertTrue(vScaled2 > vScaled1);

			// Simulating toggle OFF back to native target
			IrisCompatBridge.syncActiveWorldTarget(nativeRt, 10, 11);
			int vNative2 = nativeRt.getDepthVer();
			assertTrue(vNative2 > vScaled2);

			// Simulating toggle back ON with brand-new TextureTarget starting at version 0
			DummyTextureTarget scaledRt2 = new DummyTextureTarget();
			IrisCompatBridge.syncActiveWorldTarget(scaledRt2, 30, 31);
			int vScaled3 = scaledRt2.getDepthVer();
			assertTrue(vScaled3 > vNative2);
			assertEquals(vScaled3, scaledRt2.getColorVer());

			// After invalidation, syncing even the same target must still bump monotonically
			IrisCompatBridge.invalidateWorldTargetSync();
			IrisCompatBridge.syncActiveWorldTarget(scaledRt2, 30, 31);
			int vScaled4 = scaledRt2.getDepthVer();
			assertTrue(vScaled4 > vScaled3);
		} finally {
			IrisCompatBridge.invalidateWorldTargetSync();
		}
	}

	@Test
	void spatialGuiScreenInWorldPausesFrameGenAndScaledPassCleanly(@TempDir Path tempDir) {
		PixelScaleEngine engine = PixelScaleEngine.get();
		DummyRenderTarget nativeRt = new DummyRenderTarget();
		Object dummyLevel = new Object();

		PixelScalePlatform mockPlatform = new PixelScalePlatform() {
			@Override
			public boolean isGlRenderTarget(Object renderTarget) {
				return renderTarget != null;
			}

			@Override
			public int getColorTextureId(Object renderTarget) {
				return 11;
			}

			@Override
			public int getDepthTextureId(Object renderTarget) {
				return 10;
			}

			@Override
			public int getTargetWidth(Object renderTarget) {
				return 1920;
			}

			@Override
			public int getTargetHeight(Object renderTarget) {
				return 1080;
			}

			@Override
			public Object getOrResizeScaledWorldTarget(Object existing, int width, int height) {
				return existing != null ? existing : new DummyTextureTarget();
			}

			@Override
			public void destroyScaledWorldTarget(Object target) {
			}

			@Override
			public boolean isZZeroToOne() {
				return false;
			}

			@Override
			public boolean isReverseZ() {
				return false;
			}
		};

		try {
			PixelScaleConfig.setConfigDir(tempDir);
			PixelScaleConfig cfg = PixelScaleConfig.get();
			cfg.enabled = true;
			cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_4X;
			cfg.upscaleMode = PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL;
			cfg.upscaleQuality = PixelScaleConfig.UpscaleQuality.QUALITY;
			cfg.subPixelJitter = true;

			assertFalse(SpatialGuiCompatBridge.isScreenInWorld());
			engine.setPlatform(mockPlatform);

			// Loading screens before the first world must leave Iris buffer versions alone.
			int initialDepth = nativeRt.getDepthVer();
			int initialColor = nativeRt.getColorVer();
			assertEquals(PixelScaleEngine.FramePlan.PASSTHROUGH,
				engine.beginFrame(false, null, nativeRt, 1920, 1080));
			assertEquals(initialDepth, nativeRt.getDepthVer());
			assertEquals(initialColor, nativeRt.getColorVer());

			// Normal gameplay: scaled world pass + active FG display
			assertEquals(
				PixelScaleEngine.FramePlan.REAL_WORLD_SCALED,
				engine.beginFrame(true, dummyLevel, nativeRt, 1920, 1080)
			);
			assertTrue(engine.isFrameGenActiveForDisplay());

			// Spatial GUI 3D screen / close transition active: yields to PASSTHROUGH, disables FG display & jitter
			SpatialGuiCompatBridge.setTestOverride(() -> true);
			assertTrue(SpatialGuiCompatBridge.isScreenInWorld());
			assertEquals(
				PixelScaleEngine.FramePlan.PASSTHROUGH,
				engine.beginFrame(true, dummyLevel, nativeRt, 1920, 1080)
			);
			assertFalse(engine.isFrameGenActiveForDisplay());
			assertFalse(engine.isProjectionJitterArmed());

			// Spatial GUI screen finished closing: immediately resumes scaled world + FG
			SpatialGuiCompatBridge.setTestOverride(() -> false);
			assertFalse(SpatialGuiCompatBridge.isScreenInWorld());
			assertEquals(
				PixelScaleEngine.FramePlan.REAL_WORLD_SCALED,
				engine.beginFrame(true, dummyLevel, nativeRt, 1920, 1080)
			);
			assertTrue(engine.isFrameGenActiveForDisplay());
		} finally {
			SpatialGuiCompatBridge.setTestOverride(null);
			PixelScaleConfig.get().enabled = false;
			engine.beginFrame(false, null, null, 0, 0);
			engine.setPlatform(null);
			PixelScaleConfig.setConfigDir(null);
			IrisCompatBridge.invalidateWorldTargetSync();
		}
	}

	@Test
	void teleportInvalidatesHistoryOnceWithoutStuckLoopOrIrisBufferThrash() throws Exception {
		PixelScaleEngine engine = PixelScaleEngine.get();
		Field historyValidField = PixelScaleEngine.class.getDeclaredField("historyValid");
		Field fgHistoryValidField = PixelScaleEngine.class.getDeclaredField("fgHistoryValid");
		Field fsrHistoryValidField = PixelScaleEngine.class.getDeclaredField("fsrHistoryValid");
		Field hasCameraStateField = PixelScaleEngine.class.getDeclaredField("hasCameraState");
		Field prevCamXField = PixelScaleEngine.class.getDeclaredField("prevCamX");
		Field currCamXField = PixelScaleEngine.class.getDeclaredField("currCamX");
		historyValidField.setAccessible(true);
		fgHistoryValidField.setAccessible(true);
		fsrHistoryValidField.setAccessible(true);
		hasCameraStateField.setAccessible(true);
		prevCamXField.setAccessible(true);
		currCamXField.setAccessible(true);

		Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 512.0f);
		Matrix4f viewRot = new Matrix4f().identity();
		DummyRenderTarget worldTarget = new DummyRenderTarget();

		try {
			engine.invalidateHistory();
			IrisCompatBridge.syncActiveWorldTarget(worldTarget, 101, 201);
			int irisVerBeforeTeleport = worldTarget.getDepthVer();

			// Frame 1: initial camera pose
			engine.captureCameraState(0.0, 64.0, 0.0, proj, viewRot);
			assertTrue(hasCameraStateField.getBoolean(engine));
			assertEquals(0.0, prevCamXField.getDouble(engine), 1e-6);
			historyValidField.setBoolean(engine, true);
			fgHistoryValidField.setBoolean(engine, true);
			fsrHistoryValidField.setBoolean(engine, true);

			// Frame 2: normal walking movement
			engine.captureCameraState(1.0, 64.0, 0.0, proj, viewRot);
			assertTrue(historyValidField.getBoolean(engine));
			assertTrue(fgHistoryValidField.getBoolean(engine));
			assertTrue(fsrHistoryValidField.getBoolean(engine));
			assertEquals(0.0, prevCamXField.getDouble(engine), 1e-6);
			assertEquals(1.0, currCamXField.getDouble(engine), 1e-6);

			// Frame 3: ender pearl / teleport jump (> 8 blocks)
			engine.captureCameraState(100.0, 64.0, 0.0, proj, viewRot);
			assertFalse(historyValidField.getBoolean(engine), "Teleport frame must drop temporal history once");
			assertFalse(fgHistoryValidField.getBoolean(engine), "Teleport frame must skip FG interpolation once");
			assertFalse(fsrHistoryValidField.getBoolean(engine), "Teleport frame must reset TSR history once");
			assertTrue(hasCameraStateField.getBoolean(engine), "Camera state must stay anchored after teleport");
			assertEquals(100.0, prevCamXField.getDouble(engine), 1e-6);
			assertEquals(100.0, currCamXField.getDouble(engine), 1e-6);

			// Iris target sync must NOT be invalidated by a camera teleport (no G-buffer reallocation thrash)
			IrisCompatBridge.syncActiveWorldTarget(worldTarget, 101, 201);
			assertEquals(irisVerBeforeTeleport, worldTarget.getDepthVer());

			// End of Frame 3 marks history valid again (as onRealWorldRendered does)
			historyValidField.setBoolean(engine, true);
			fgHistoryValidField.setBoolean(engine, true);
			fsrHistoryValidField.setBoolean(engine, true);

			// Frame 4: normal movement after teleport must NOT re-trigger invalidation
			engine.captureCameraState(100.5, 64.0, 0.0, proj, viewRot);
			assertTrue(historyValidField.getBoolean(engine), "History must stay valid on post-teleport frame");
			assertTrue(fgHistoryValidField.getBoolean(engine), "FG must resume on post-teleport frame");
			assertTrue(fsrHistoryValidField.getBoolean(engine), "TSR must resume on post-teleport frame");
			assertEquals(100.0, prevCamXField.getDouble(engine), 1e-6);
			assertEquals(100.5, currCamXField.getDouble(engine), 1e-6);

			IrisCompatBridge.syncActiveWorldTarget(worldTarget, 101, 201);
			assertEquals(irisVerBeforeTeleport, worldTarget.getDepthVer());

			// Singular matrix guard: must drop camera state safely and recover on next valid frame
			engine.captureCameraState(101.0, 64.0, 0.0, new Matrix4f().zero(), viewRot);
			assertFalse(hasCameraStateField.getBoolean(engine));
			engine.captureCameraState(101.5, 64.0, 0.0, proj, viewRot);
			assertTrue(hasCameraStateField.getBoolean(engine));
			assertEquals(101.5, prevCamXField.getDouble(engine), 1e-6);
		} finally {
			engine.invalidateHistory();
		}
	}

	@Test
	void v130NativeAaSupersamplingMotionBlurMatchHzAndEcoBehaveCorrectly() throws Exception {
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.enabled = true;

		// 1) Native AA (100% DLAA-style): coerces non-temporal mode to TSR, no mip bias, no extra scaled FBO
		cfg.applyUpscaleModeSelection(PixelScaleConfig.UpscaleMode.FSR1_SPATIAL);
		cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.NATIVE_AA);
		assertEquals(PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL, cfg.upscaleMode);
		assertEquals(1.00f, cfg.getEffectiveRenderScale(), 1e-4f);
		assertTrue(cfg.isNativeAaActive());
		assertFalse(cfg.isRenderScaleModified());
		assertTrue(cfg.isUpscalingActive());
		assertEquals(0.0f, PixelScaleMath.computeMipLodBias(1.00f, true), 1e-5f);

		// Switching back to spatial FSR 1.0 while Native AA is selected moves to Ultra Quality
		cfg.applyUpscaleModeSelection(PixelScaleConfig.UpscaleMode.FSR1_SPATIAL);
		assertEquals(PixelScaleConfig.UpscaleQuality.ULTRA_QUALITY, cfg.upscaleQuality);

		// 2) Supersampling (125% / 150% / 200% + Custom up to 200%) with aspect-preserving 4096px VRAM safety cap
		cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.SUPERSAMPLE_150);
		assertEquals(1.50f, cfg.getEffectiveRenderScale(), 1e-4f);
		assertTrue(cfg.isRenderScaleModified());
		assertFalse(cfg.isNativeAaActive());
		assertEquals(0.0f, PixelScaleMath.computeMipLodBias(1.50f, true), 1e-5f);

		cfg.applyCustomRenderScaleSelection(2.50f);
		assertEquals(2.00f, cfg.customRenderScale, 1e-4f);

		int[] ss1080 = PixelScaleMath.computeSafeScaledDimensions(1920, 1080, 2.00f, 16384);
		assertArrayEquals(new int[] { 3840, 2160 }, ss1080);

		int[] ss4k = PixelScaleMath.computeSafeScaledDimensions(3840, 2160, 2.00f, 16384);
		assertEquals(4096, ss4k[0]);
		assertEquals(2304, ss4k[1]);

		// 3) Match Monitor Hz + Eco mode multiplier & display pacing math
		assertEquals(3, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.MATCH_HZ, 80, 28, 240, false));
		assertEquals(2, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.MATCH_HZ, 120, 28, 240, false));
		assertEquals(1, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.MATCH_HZ, 240, 28, 240, false));
		assertEquals(1, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.MATCH_HZ, 20, 28, 240, false));
		assertEquals(2, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.MATCH_HZ, 35, 28, 240, false));
		assertEquals(2, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.MATCH_HZ, 80, 28, 240, true));
		assertEquals(2, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.ON_4X, 100, 28, 240, true));
		assertEquals(60, PixelScaleMath.computeEcoDisplayFps(60));
		assertEquals(120, PixelScaleMath.computeEcoDisplayFps(240));

		// 4) Hand-protected Motion Blur config & shader contract
		assertFalse(cfg.isMotionBlurActive());
		cfg.motionBlurStrength = 1.6f;
		cfg.clampValues();
		assertEquals(1.0f, cfg.motionBlurStrength, 1e-4f);
		assertTrue(cfg.isMotionBlurActive());

		String mbSrc = readShader("/assets/pixelscale/shaders/motion_blur.frag");
		assertTrue(mbSrc.contains("uHandMaskTex"));
		assertTrue(mbSrc.contains("uStrength"));
		assertTrue(mbSrc.contains("computeCameraVelocity"));
		assertTrue(mbSrc.contains("isnan"));

		String easuSrc = readShader("/assets/pixelscale/shaders/fsr_easu.frag");
		assertTrue(easuSrc.contains("lanczos2Weight"));
		assertTrue(easuSrc.contains("ratio.x > 1.01"));
	}

	@Test
	void applyRecommendedPresetIsSafeWithoutOpenGlContextAndReportsVulkan(@TempDir Path tempDir) {
		PixelScaleEngine engine = PixelScaleEngine.get();
		PixelScalePlatform vulkanPlatform = new PixelScalePlatform() {
			@Override public boolean isGlRenderTarget(Object renderTarget) { return false; }
			@Override public int getColorTextureId(Object renderTarget) { return 0; }
			@Override public int getDepthTextureId(Object renderTarget) { return 0; }
			@Override public int getTargetWidth(Object renderTarget) { return 1920; }
			@Override public int getTargetHeight(Object renderTarget) { return 1080; }
			@Override public Object getOrResizeScaledWorldTarget(Object existing, int width, int height) { return null; }
			@Override public void destroyScaledWorldTarget(Object target) {}
			@Override public boolean isZZeroToOne() { return true; }
			@Override public boolean isReverseZ() { return true; }
			@Override public String getGpuRendererName() { return "AMD Radeon RX 6600"; }
			@Override public String getGraphicsBackendName() { return "Vulkan"; }
		};

		try {
			PixelScaleConfig.setConfigDir(tempDir);
			PixelScaleConfig cfg = PixelScaleConfig.get();
			cfg.enabled = true;
			engine.setPlatform(vulkanPlatform);

			assertEquals(
				PixelScaleEngine.FramePlan.PASSTHROUGH,
				engine.beginFrame(true, new Object(), new Object(), 1920, 1080)
			);
			assertTrue(engine.isNonGlBackendActive());
			assertEquals("Vulkan", engine.getGraphicsBackendName());

			// Must NEVER invoke native GL11.glGetString when no OpenGL context exists (Vulkan backend)
			String summary = engine.applyRecommendedPreset();
			assertTrue(summary.contains("AMD Radeon RX 6600"), "Expected GPU name from platform: " + summary);
			assertTrue(summary.contains("Vulkan"), "Expected Vulkan notice: " + summary);
		} finally {
			PixelScaleConfig.get().enabled = false;
			engine.beginFrame(false, null, null, 0, 0);
			engine.setPlatform(null);
			PixelScaleConfig.setConfigDir(null);
		}
	}

	@Test
	void customGpuBackendRunsNativelyOnVulkanWithoutPassthrough(@TempDir Path tempDir) {
		PixelScaleEngine engine = PixelScaleEngine.get();
		final int[] realCalls = { 0 };
		final int[] heldCalls = { 0 };
		final boolean[] hasHistory = { false };

		com.pixelscale.client.render.PixelScaleGpuBackend stubBackend = new com.pixelscale.client.render.PixelScaleGpuBackend() {
			@Override public boolean supportsTarget(Object renderTarget) { return renderTarget != null; }
			@Override public boolean hasFailed() { return false; }
			@Override public int getMaxTextureSize() { return 16384; }
			@Override public boolean hasFrameGenHistory() { return hasHistory[0]; }
			@Override public boolean hasAllocatedTargets() { return hasHistory[0]; }
			@Override public void beginGpuTimer() {}
			@Override public void endGpuTimer(boolean discard) {}
			@Override public float pollGpuTimerMs() { return 4.2f; }
			@Override public boolean captureWorldDepth(Object worldTarget, boolean beforeHandClear) { return true; }
			@Override public void capturePostHandDepth(Object worldTarget, boolean isReverseZ, boolean depthClearedBeforeHand, boolean irisShaderActive) {}
			@Override public void onRealWorldRendered(FrameInputs in, RealFrameOutcome out) {
				realCalls[0]++;
				hasHistory[0] = true;
				out.succeeded = true;
				out.canInterpolate = (realCalls[0] >= 2);
				out.totalHeldSteps = out.canInterpolate ? 1 : 0;
				out.historySwapped = !out.canInterpolate;
			}
			@Override public boolean presentHeldRealFrame(FrameInputs in) {
				heldCalls[0]++;
				return true;
			}
			@Override public void releaseUnusedResources(PixelScaleConfig cfg) {}
			@Override public void releaseTransientResources() { hasHistory[0] = false; }
			@Override public void clearTemporalHistory() {}
			@Override public void close() { hasHistory[0] = false; }
		};

		PixelScalePlatform nativeVulkanPlatform = new PixelScalePlatform() {
			@Override public boolean isGlRenderTarget(Object renderTarget) { return false; }
			@Override public int getColorTextureId(Object renderTarget) { return 0; }
			@Override public int getDepthTextureId(Object renderTarget) { return 0; }
			@Override public int getTargetWidth(Object renderTarget) { return 1920; }
			@Override public int getTargetHeight(Object renderTarget) { return 1080; }
			@Override public Object getOrResizeScaledWorldTarget(Object existing, int width, int height) { return new Object(); }
			@Override public void destroyScaledWorldTarget(Object target) {}
			@Override public boolean isZZeroToOne() { return true; }
			@Override public boolean isReverseZ() { return true; }
			@Override public String getGpuRendererName() { return "AMD Radeon RX 6600"; }
			@Override public String getGraphicsBackendName() { return "Vulkan"; }
			@Override public com.pixelscale.client.render.PixelScaleGpuBackend getGpuBackend() { return stubBackend; }
		};

		try {
			PixelScaleConfig.setConfigDir(tempDir);
			PixelScaleConfig cfg = PixelScaleConfig.get();
			cfg.enabled = true;
			cfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_2X;
			cfg.applyUpscaleModeSelection(PixelScaleConfig.UpscaleMode.FSR3_TEMPORAL);
			cfg.applyUpscaleQualitySelection(PixelScaleConfig.UpscaleQuality.QUALITY);
			engine.setPlatform(nativeVulkanPlatform);

			Object lvl = new Object();
			Object target = new Object();

			// Frame 1: real scaled render on native Vulkan (NOT passthrough!)
			assertEquals(PixelScaleEngine.FramePlan.REAL_WORLD_SCALED, engine.beginFrame(true, lvl, target, 1920, 1080));
			assertFalse(engine.isNonGlBackendActive());
			assertTrue(engine.isCustomGpuBackendActive());
			assertTrue(engine.isGpuTimeValid());
			engine.onRealWorldRendered(target, target);
			assertEquals(1, realCalls[0]);

			// Frame 2: real scaled render builds flow & arms 1 held step
			assertEquals(PixelScaleEngine.FramePlan.REAL_WORLD_SCALED, engine.beginFrame(true, lvl, target, 1920, 1080));
			engine.onRealWorldRendered(target, target);
			assertEquals(2, realCalls[0]);

			// Frame 3: held interpolated frame presented via custom Vulkan backend
			assertEquals(PixelScaleEngine.FramePlan.PRESENT_HELD_REAL_FRAME, engine.beginFrame(true, lvl, target, 1920, 1080));
			engine.presentHeldRealFrame(target);
			assertEquals(1, heldCalls[0]);

			String f3 = com.pixelscale.client.render.PixelScaleTelemetry.formatF3Line();
			assertTrue(f3.contains("[Vulkan]"), "F3 line must show active backend: " + f3);
			assertTrue(f3.contains("(1920x1080->1920x1080)"), "F3 line must show internal->native resolution: " + f3);
			assertTrue(f3.contains("CPU Submit "), "Vulkan F3 line must label CPU submit time honestly: " + f3);
			assertTrue(engine.getSmoothedPassMs() >= 0.0f);

			String summary = engine.applyRecommendedPreset();
			assertTrue(summary.contains("Vulkan Native"), "Expected native Vulkan preset summary: " + summary);
			assertFalse(summary.contains("Switch Graphics Backend"), "Must not tell user to switch to OpenGL: " + summary);
		} finally {
			PixelScaleConfig.get().enabled = false;
			engine.beginFrame(false, null, null, 0, 0);
			engine.setPlatform(null);
			PixelScaleConfig.setConfigDir(null);
		}
	}

	@Test
	void motionBlurVelocityScaleNormalizesFpsSpikesAndFrameGenMultiplier() {
		// 60 FPS, FG OFF -> 1.0x shutter reference
		assertEquals(1.0f, PixelScaleMath.computeMotionBlurVelocityScale(16.667f, 1, false), 1e-3f);
		// 1-frame 33.3ms stutter doubles raw displacement, so velocity scale halves to cancel the pulse
		assertEquals(0.50f, PixelScaleMath.computeMotionBlurVelocityScale(33.334f, 1, false), 1e-3f);
		// High FPS (144 FPS) boosts scale cleanly up to clamp so blur stays smooth & visible
		assertEquals(1.85f, PixelScaleMath.computeMotionBlurVelocityScale(6.94f, 1, false), 1e-3f);
		// FG 4x at 40 real FPS (25ms): 16.667 / sqrt(4) / 25 = 0.3333 (prevents 4x over-blur)
		assertEquals(16.667f / 2.0f / 25.0f, PixelScaleMath.computeMotionBlurVelocityScale(25.0f, 4, true), 1e-3f);
		// FG 2x at 60 real FPS (16.667ms): 1 / sqrt(2)
		assertEquals((float) (1.0 / Math.sqrt(2.0)), PixelScaleMath.computeMotionBlurVelocityScale(16.667f, 2, true), 1e-3f);
		// Invalid / NaN dt falls back safely to 16.667ms reference
		assertEquals(1.0f, PixelScaleMath.computeMotionBlurVelocityScale(Float.NaN, 1, false), 1e-3f);
		assertEquals(1.0f, PixelScaleMath.computeMotionBlurVelocityScale(0.0f, 1, false), 1e-3f);
	}

	@Test
	void irisCompatBridgeExtractsOpenGlHandDepthTexturesAcrossIrisVersions() throws Exception {
		java.lang.reflect.Method extract = IrisCompatBridge.class.getDeclaredMethod(
			"extractOpenGlHandDepthFromRenderTargets", Object.class, int[].class
		);
		extract.setAccessible(true);

		int[] ids = new int[2];
		// Legacy Iris 1.6-1.8 / Oculus: DepthTexture.getTextureId()
		DummyIrisRenderTargets legacy = new DummyIrisRenderTargets(new DummyLegacyDepthTex(41), new DummyLegacyDepthTex(42), false);
		assertTrue((Boolean) extract.invoke(null, legacy, ids));
		assertEquals(41, ids[0]);
		assertEquals(42, ids[1]);

		// Destroyed RenderTargets must be rejected
		DummyIrisRenderTargets destroyed = new DummyIrisRenderTargets(new DummyLegacyDepthTex(41), new DummyLegacyDepthTex(42), true);
		assertFalse((Boolean) extract.invoke(null, destroyed, ids));

		// Modern Iris 1.9-1.11 (MC 1.21.5-26.3): GpuTexture.iris$getGlId() + isClosed()
		DummyIrisRenderTargets modern = new DummyIrisRenderTargets(new DummyModernGpuTex(77, false), new DummyModernGpuTex(78, false), false);
		assertTrue((Boolean) extract.invoke(null, modern, ids));
		assertEquals(77, ids[0]);
		assertEquals(78, ids[1]);

		// Closed GpuTexture must be rejected
		DummyIrisRenderTargets closed = new DummyIrisRenderTargets(new DummyModernGpuTex(77, true), new DummyModernGpuTex(78, false), false);
		assertFalse((Boolean) extract.invoke(null, closed, ids));

		String mbShader = readShader("/assets/pixelscale/shaders/motion_blur.frag");
		assertTrue(mbShader.contains("uniform float uVelocityScale;"));
		assertTrue(mbShader.contains("interleavedGradientNoise"));
		assertTrue(mbShader.contains("centerHand.g > 0.25"));
		assertTrue(mbShader.contains("abs(viewPos.z) < 0.10"));

		String hmShader = readShader("/assets/pixelscale/shaders/hand_mask.frag");
		assertTrue(hmShader.contains("vec4(1.0, 1.0, 0.0, 1.0)"));
		assertTrue(hmShader.contains("return !isFarPlane(postD);"));

		String fiShader = readShader("/assets/pixelscale/shaders/flow_interpolate.frag");
		assertTrue(fiShader.contains("currHandAtWarp"));
		assertTrue(fiShader.contains("prevHandAtWarp"));
	}

	@Test
	void vulkanReverseZProjectionRoundTripInvertsUndoRevZExactly() {
		float fov = (float) Math.toRadians(70.0);
		float aspect = 16.0f / 9.0f;
		float near = 0.05f;
		float[] fars = { 256.0f, 1000.0f, Float.POSITIVE_INFINITY };
		for (float far : fars) {
			Matrix4f revZo = new Matrix4f().setPerspective(fov, aspect, far, near, true);
			revZo.translateLocal(0.0004f, -0.0002f, 0.0f);

			Matrix4f fwdNo = new Matrix4f(revZo);
			PixelScaleMath.normalizeIrisForwardZProjection(fwdNo);
			assertTrue(fwdNo.m32() < 0.0f);

			Matrix4f roundTrip = new Matrix4f(fwdNo);
			PixelScaleMath.normalizeVulkanReverseZProjection(roundTrip);
			assertTrue(roundTrip.m32() > 0.0f);
			for (int r = 0; r < 4; r++) {
				for (int c = 0; c < 4; c++) {
					assertEquals(revZo.get(c, r), roundTrip.get(c, r), 1e-5f, "far=" + far);
				}
			}

			// Already Reverse-Z must remain a no-op
			Matrix4f again = new Matrix4f(roundTrip);
			PixelScaleMath.normalizeVulkanReverseZProjection(again);
			for (int r = 0; r < 4; r++) {
				for (int c = 0; c < 4; c++) {
					assertEquals(roundTrip.get(c, r), again.get(c, r), 1e-7f);
				}
			}
		}
	}

	@Test
	void onePercentLowMatchesSlowestOnePercentMeanAndBenchmarkParity() {
		// Exact slowest-1% mean for n=100 (99x10ms + 1x100ms -> ceil(1)=1 worst frame -> 10 FPS)
		float[] s100 = new float[100];
		java.util.Arrays.fill(s100, 10.0f);
		s100[0] = 100.0f;
		assertEquals(10, PixelScaleMath.computeOnePercentLowFps(s100, 100, 1000));
		assertEquals(
			Math.round(com.pixelscale.client.diagnostics.PixelScaleBenchmarkController.computeStats(s100, 100).onePercentLowFps()),
			PixelScaleMath.computeOnePercentLowFps(s100, 100, 1000)
		);

		// Exact slowest-1% mean for n=1000 (999x10ms + 1x100ms -> ceil(10)=10 worst frames, mean=19ms -> 53 FPS)
		float[] s1000 = new float[1000];
		java.util.Arrays.fill(s1000, 10.0f);
		s1000[0] = 100.0f;
		assertEquals(53, PixelScaleMath.computeOnePercentLowFps(s1000, 1000, 1000));
		assertEquals(
			Math.round(com.pixelscale.client.diagnostics.PixelScaleBenchmarkController.computeStats(s1000, 1000).onePercentLowFps()),
			PixelScaleMath.computeOnePercentLowFps(s1000, 1000, 1000)
		);

		// 128-frame live ring (ceil(1.28)=2 slowest frames: both 50ms -> 20 FPS) + NaN/non-positive filtering & cap
		float[] ring = new float[128];
		java.util.Arrays.fill(ring, 10.0f);
		ring[3] = 50.0f;
		ring[90] = 50.0f;
		assertEquals(20, PixelScaleMath.computeOnePercentLowFps(ring, 128, 1000));
		assertEquals(15, PixelScaleMath.computeOnePercentLowFps(ring, 128, 15));

		float[] dirty = new float[] { Float.NaN, -5.0f, 0.0f, 20.0f, 20.0f, 20.0f };
		assertEquals(50, PixelScaleMath.computeOnePercentLowFps(dirty, dirty.length, 1000));

		// Invalid samples must NOT inflate validCount denominator, and caller input array must NEVER be mutated
		float[] withInvalid = new float[600];
		java.util.Arrays.fill(withInvalid, 0, 99, 10.0f);
		withInvalid[99] = 100.0f;
		java.util.Arrays.fill(withInvalid, 100, 300, Float.NaN);
		java.util.Arrays.fill(withInvalid, 300, 500, 0.0f);
		java.util.Arrays.fill(withInvalid, 500, 600, -12.0f);
		float[] snapshotBefore = withInvalid.clone();
		assertEquals(10, PixelScaleMath.computeOnePercentLowFps(withInvalid, withInvalid.length, 1000));
		assertArrayEquals(snapshotBefore, withInvalid, "Input interval array must remain unmutated");
	}

	@Test
	void upscaleQualityCyclesUpscalingBeforeSupersamplingAndPresetsKeepQualityFloor() throws Exception {
		// Supersampling must sit after CUSTOM so cycling Image Quality never traps users in 4K SSAA
		int ultraIdx = PixelScaleConfig.UpscaleQuality.ULTRA_QUALITY.ordinal();
		int customIdx = PixelScaleConfig.UpscaleQuality.CUSTOM.ordinal();
		assertTrue(ultraIdx < customIdx);
		assertTrue(PixelScaleConfig.UpscaleQuality.SUPERSAMPLE_125.ordinal() > customIdx);
		assertTrue(PixelScaleConfig.UpscaleQuality.SUPERSAMPLE_150.ordinal() > customIdx);
		assertTrue(PixelScaleConfig.UpscaleQuality.SUPERSAMPLE_200.ordinal() > customIdx);

		// Auto-preset must never drop to ULTRA_PERFORMANCE (33%) on any tier/resolution/shader combination
		int[][] resolutions = { { 1920, 1080 }, { 2560, 1440 }, { 3840, 2160 } };
		for (PixelScaleMath.HardwareTier tier : PixelScaleMath.HardwareTier.values()) {
			for (int[] res : resolutions) {
				for (boolean shader : new boolean[] { false, true }) {
					PixelScaleConfig cfg = new PixelScaleConfig();
					cfg.applyRecommendedPreset(tier, res[0], res[1], shader);
					assertNotEquals(
						PixelScaleConfig.UpscaleQuality.ULTRA_PERFORMANCE,
						cfg.upscaleQuality,
						"Preset must never auto-drop to 33%: " + tier + " " + res[0] + "x" + res[1] + " shader=" + shader
					);
				}
			}
		}

		// Distant Horizons textured sky-depth LOD bypass exists in flow_est.frag
		String flowEstSrc = readShader("/assets/pixelscale/shaders/flow_est.frag");
		assertTrue(flowEstSrc.contains("patchLumaContrast"));
		assertTrue(flowEstSrc.contains("texturedSkyLod"));

		// MX250 resolves as ENTRY (discrete VRAM) -> fastOpticalFlow stays OFF on AUTO
		PixelScaleConfig mxCfg = new PixelScaleConfig();
		mxCfg.resetTriToAuto();
		PixelScaleMath.HardwareTier mxTier = PixelScaleMath.classifyHardware("NVIDIA GeForce MX250/PCIe/SSE2");
		assertEquals(PixelScaleMath.HardwareTier.ENTRY, mxTier);
		com.pixelscale.client.config.PixelScaleAutoResolver.resolve(
			mxCfg,
			new com.pixelscale.client.config.PixelScaleAutoResolver.RuntimeContext(false, false, mxTier, 1920, 1080)
		);
		assertFalse(mxCfg.fastOpticalFlow);
	}

	@Test
	void honestOnePercentLowCameraCutsPresetResetAndRecoveryWorkCorrectly(@TempDir Path tempDir) {
		// 1) Honest uninflated 1% Low FPS: 40ms real-frame hitch among 2ms held frames must report ~25 FPS, never 100 FPS
		float[] intervals = new float[32];
		java.util.Arrays.fill(intervals, 2.5f);
		intervals[5] = 40.0f;
		intervals[19] = 38.0f;
		int low = PixelScaleMath.computeOnePercentLowFps(intervals, 32, 180);
		assertTrue(low >= 24 && low <= 27, "Expected honest ~25 FPS 1% Low, got " + low);
		// Smooth 16.6ms frames capped at 60 FPS
		java.util.Arrays.fill(intervals, 16.67f);
		assertEquals(60, PixelScaleMath.computeOnePercentLowFps(intervals, 32, 60));

		// 2) Short teleport (>5 blocks) & instant 180-deg /tp rotation snap detected as camera cuts; normal elytra/turn is not
		Matrix4f rot0 = new Matrix4f().identity();
		Matrix4f rotSmall = new Matrix4f().rotateY((float) Math.toRadians(20.0));
		Matrix4f rot180 = new Matrix4f().rotateY((float) Math.toRadians(180.0));
		assertFalse(PixelScaleMath.isCameraCut(2.0, 0.0, 0.0, rot0, rotSmall));
		assertTrue(PixelScaleMath.isCameraCut(6.0, 0.0, 0.0, rot0, rot0));
		assertTrue(PixelScaleMath.isCameraCut(0.0, 0.0, 0.0, rot0, rot180));

		// 3) applyRecommendedPreset cleanly resets leftover ecoMode / motionBlur / splitScreenCompare
		PixelScaleConfig cfg = new PixelScaleConfig();
		cfg.ecoMode = true;
		cfg.motionBlurStrength = 0.75f;
		cfg.splitScreenCompare = true;
		cfg.applyRecommendedPreset(PixelScaleMath.HardwareTier.MAINSTREAM, 1920, 1080, false);
		assertFalse(cfg.ecoMode);
		assertEquals(0.0f, cfg.motionBlurStrength, 1e-5f);
		assertFalse(cfg.splitScreenCompare);

		// 4) Transient backend failure recovers on window resize and user OFF->ON toggle
		PixelScaleEngine engine = PixelScaleEngine.get();
		final boolean[] backendFailed = { false };
		final int[] recoverCalls = { 0 };
		com.pixelscale.client.render.PixelScaleGpuBackend recoverableBackend = new com.pixelscale.client.render.PixelScaleGpuBackend() {
			@Override public boolean supportsTarget(Object renderTarget) { return renderTarget != null; }
			@Override public boolean hasFailed() { return backendFailed[0]; }
			@Override public boolean tryRecover() { recoverCalls[0]++; backendFailed[0] = false; return true; }
			@Override public int getMaxTextureSize() { return 16384; }
			@Override public boolean hasFrameGenHistory() { return false; }
			@Override public boolean hasAllocatedTargets() { return false; }
			@Override public void beginGpuTimer() {}
			@Override public void endGpuTimer(boolean discard) {}
			@Override public float pollGpuTimerMs() { return -1.0f; }
			@Override public boolean captureWorldDepth(Object worldTarget, boolean beforeHandClear) { return false; }
			@Override public void capturePostHandDepth(Object worldTarget, boolean isReverseZ, boolean depthClearedBeforeHand, boolean irisShaderActive) {}
			@Override public void onRealWorldRendered(FrameInputs in, RealFrameOutcome out) { out.succeeded = true; }
			@Override public boolean presentHeldRealFrame(FrameInputs in) { return false; }
			@Override public void releaseUnusedResources(PixelScaleConfig c) {}
			@Override public void releaseTransientResources() {}
			@Override public void clearTemporalHistory() {}
			@Override public void close() {}
		};
		PixelScalePlatform plat = new PixelScalePlatform() {
			@Override public boolean isGlRenderTarget(Object renderTarget) { return false; }
			@Override public int getColorTextureId(Object renderTarget) { return 0; }
			@Override public int getDepthTextureId(Object renderTarget) { return 0; }
			@Override public int getTargetWidth(Object renderTarget) { return 1920; }
			@Override public int getTargetHeight(Object renderTarget) { return 1080; }
			@Override public Object getOrResizeScaledWorldTarget(Object existing, int width, int height) { return new Object(); }
			@Override public void destroyScaledWorldTarget(Object target) {}
			@Override public boolean isZZeroToOne() { return true; }
			@Override public boolean isReverseZ() { return true; }
			@Override public String getGraphicsBackendName() { return "Vulkan"; }
			@Override public com.pixelscale.client.render.PixelScaleGpuBackend getGpuBackend() { return recoverableBackend; }
		};
		try {
			PixelScaleConfig.setConfigDir(tempDir);
			PixelScaleConfig liveCfg = PixelScaleConfig.get();
			liveCfg.enabled = true;
			liveCfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_2X;
			engine.setPlatform(plat);
			Object lvl = new Object();
			Object rt = new Object();

			backendFailed[0] = true;
			assertEquals(PixelScaleEngine.FramePlan.PASSTHROUGH, engine.beginFrame(true, lvl, rt, 1920, 1080));
			assertTrue(engine.consumeGlFailureNotice());

			// Window resize triggers automatic controlled recovery
			engine.onWindowResized();
			assertEquals(1, recoverCalls[0]);
			assertEquals(PixelScaleEngine.FramePlan.REAL_WORLD_NATIVE, engine.beginFrame(true, lvl, rt, 1920, 1080));

			// Manual OFF -> ON also recovers after failure
			backendFailed[0] = true;
			assertEquals(PixelScaleEngine.FramePlan.PASSTHROUGH, engine.beginFrame(true, lvl, rt, 1920, 1080));
			liveCfg.enabled = false;
			engine.beginFrame(true, lvl, rt, 1920, 1080);
			liveCfg.enabled = true;
			assertEquals(PixelScaleEngine.FramePlan.REAL_WORLD_NATIVE, engine.beginFrame(true, lvl, rt, 1920, 1080));
			assertEquals(2, recoverCalls[0]);
		} finally {
			PixelScaleConfig.get().enabled = false;
			engine.beginFrame(false, null, null, 0, 0);
			engine.setPlatform(null);
			PixelScaleConfig.setConfigDir(null);
		}
	}

	private static String readShader(String path) throws Exception {
		try (InputStream stream = PixelScaleTest.class.getResourceAsStream(path)) {
			assertNotNull(stream, "Missing shader resource: " + path);
			return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	private static final class DummyLegacyDepthTex {
		private final int id;
		DummyLegacyDepthTex(int id) { this.id = id; }
		public int getTextureId() { return id; }
	}

	private static final class DummyModernGpuTex {
		private final int id;
		private final boolean closed;
		DummyModernGpuTex(int id, boolean closed) { this.id = id; this.closed = closed; }
		public int iris$getGlId() { return id; }
		public boolean isClosed() { return closed; }
	}

	@Test
	void irisSceneDepthAvoidsClearedMainAndUnreadyCopies() throws Exception {
		java.lang.reflect.Method extract = IrisCompatBridge.class.getDeclaredMethod(
			"extractOpenGlSceneDepthFromRenderTargets", Object.class
		);
		extract.setAccessible(true);
		DummyIrisRenderTargets targets = new DummyIrisRenderTargets(41, 42, false);
		assertEquals(41, extract.invoke(null, targets));
		targets.handDepthDirty = true;
		assertEquals(42, extract.invoke(null, targets));
		targets.translucentDepthDirty = true;
		assertEquals(0, extract.invoke(null, targets));
		assertEquals(0, extract.invoke(null, new DummyIrisRenderTargets(40, 40, false)));
		assertEquals(0, extract.invoke(null, new DummyIrisRenderTargets(41, 42, true)));
	}

	private static final class DummyIrisRenderTargets {
		private boolean handDepthDirty, translucentDepthDirty;
		public int getDepthTexture() { return 40; }
		private final Object noHand;
		private final Object noTranslucents;
		@SuppressWarnings("unused")
		private final boolean destroyed;

		DummyIrisRenderTargets(Object noHand, Object noTranslucents, boolean destroyed) {
			this.noHand = noHand;
			this.noTranslucents = noTranslucents;
			this.destroyed = destroyed;
		}

		public Object getDepthTextureNoHand() { return noHand; }
		public Object getDepthTextureNoTranslucents() { return noTranslucents; }
	}

	private static class DummyRenderTarget {
		private int iris$depthBufferVersion;
		private int iris$colorBufferVersion;

		int getDepthVer() {
			return iris$depthBufferVersion;
		}

		int getColorVer() {
			return iris$colorBufferVersion;
		}
	}

	private static final class DummyTextureTarget extends DummyRenderTarget {
	}

	@Test
	void v141IrisUndoRevZAndMobileGlCompatBehaveCorrectly() throws Exception {
		// 1. Exact 6/6 JOML Reverse-Z -> OpenGL Forward-Z [-1, 1] reconstruction (finite & infinite far, ZO & NO)
		float fov = (float) Math.toRadians(70.0);
		float aspect = 16.0f / 9.0f;
		float near = 0.05f;
		float[] fars = { 256.0f, 1000.0f, Float.POSITIVE_INFINITY };
		boolean[] clipModes = { true, false }; // ZO [0,1] and NO [-1,1]

		for (boolean zo : clipModes) {
			for (float far : fars) {
				Matrix4f revProj = new Matrix4f().setPerspective(fov, aspect, far, near, zo);
				// Add sub-pixel jitter offset to verify asymmetric frustum terms (m20, m21) stay preserved
				revProj.translateLocal(0.0005f, -0.0003f, 0.0f);
				assertTrue(PixelScaleMath.isReverseZProjection(revProj.m32(), false));

				// Project a point at view-space z = -100 through Reverse-Z, then convert depth to Forward-Z [0, 1]
				org.joml.Vector4f viewPt = new org.joml.Vector4f(12.0f, -7.0f, -100.0f, 1.0f);
				org.joml.Vector4f clipRev = new org.joml.Vector4f(viewPt).mul(revProj);
				float ndcZRev = clipRev.z / clipRev.w;
				float revDepth01 = zo ? ndcZRev : (ndcZRev * 0.5f + 0.5f);
				float irisFwdDepth01 = 1.0f - revDepth01;

				Matrix4f undone = new Matrix4f(revProj);
				PixelScaleMath.normalizeIrisForwardZProjection(undone);
				assertFalse(PixelScaleMath.isReverseZProjection(undone.m32(), true), "undoRevZ must produce Forward-Z");

				// Calling normalizeIrisForwardZProjection a second time on Forward-Z must be a strict no-op
				Matrix4f copy = new Matrix4f(undone);
				PixelScaleMath.normalizeIrisForwardZProjection(undone);
				for (int r = 0; r < 4; r++) {
					for (int c = 0; c < 4; c++) {
						assertEquals(copy.get(c, r), undone.get(c, r), 1e-7f);
					}
				}

				// Reconstruct view-space z = -100 from Forward-Z depth [0, 1] via zNdc = 2*d - 1
				Matrix4f invUndone = new Matrix4f(undone).invert();
				float xNdc = clipRev.x / clipRev.w;
				float yNdc = clipRev.y / clipRev.w;
				float zNdcFwd = irisFwdDepth01 * 2.0f - 1.0f;
				org.joml.Vector4f recView = new org.joml.Vector4f(xNdc, yNdc, zNdcFwd, 1.0f).mul(invUndone);
				recView.div(recView.w);
				assertEquals(-100.0f, recView.z, 0.02f, "Mismatch for zo=" + zo + ", far=" + far);
				assertEquals(12.0f, recView.x, 0.02f);
				assertEquals(-7.0f, recView.y, 0.02f);
			}
		}

		// 2. MobileGlCompat profile detection across MobileGlues, LTW, GL4ES, Adreno, and Desktop GL 3.3
		com.pixelscale.client.gl.MobileGlCompat.Profile desktop =
			com.pixelscale.client.gl.MobileGlCompat.detectProfile(
				"3.3.0 NVIDIA 560.94", "NVIDIA GeForce RTX 4070", "NVIDIA Corporation", "", true, true
			);
		assertFalse(desktop.glesOrMobileWrapper());
		assertFalse(desktop.gl4es());
		assertTrue(desktop.supportsSamplerObjects());
		assertTrue(desktop.supportsAsyncTimerQuery());
		assertTrue(desktop.supportsTexLevelParameter());

		com.pixelscale.client.gl.MobileGlCompat.Profile mobileGlues =
			com.pixelscale.client.gl.MobileGlCompat.detectProfile(
				"3.2.0 MobileGlues", "Adreno (TM) 740", "Qualcomm", "MobileGlues", true, false
			);
		assertTrue(mobileGlues.glesOrMobileWrapper());
		assertFalse(mobileGlues.gl4es());
		assertTrue(mobileGlues.supportsSamplerObjects(), "GLES 3.0+ MobileGlues must unbind RenderPearl samplers");
		assertFalse(mobileGlues.supportsAsyncTimerQuery());
		assertFalse(mobileGlues.supportsTexLevelParameter());
		assertFalse(mobileGlues.supportsLodBias());

		com.pixelscale.client.gl.MobileGlCompat.Profile ltw =
			com.pixelscale.client.gl.MobileGlCompat.detectProfile(
				"3.3.0", "Immortalis-G720 MC12 (Large Thin Wrapper)", "ARM", "libltw", true, false
			);
		assertTrue(ltw.glesOrMobileWrapper());
		assertFalse(ltw.gl4es());
		assertTrue(ltw.supportsSamplerObjects(), "LTW must unbind MC 26.3 RenderPearl mipmapped GlSamplers");

		com.pixelscale.client.gl.MobileGlCompat.Profile zink =
			com.pixelscale.client.gl.MobileGlCompat.detectProfile(
				"4.6 (Core Profile) Mesa 26.2.0", "zink (Vulkan 1.3)", "Mesa", "", true, true
			);
		assertTrue(zink.glesOrMobileWrapper());
		assertFalse(zink.gl4es());
		assertTrue(zink.supportsSamplerObjects());
		assertFalse(zink.supportsAsyncTimerQuery());

		com.pixelscale.client.gl.MobileGlCompat.Profile gl4es =
			com.pixelscale.client.gl.MobileGlCompat.detectProfile(
				"2.1 gl4es wrapper 1.1.5", "GL4ES wrapper", "ptitSeb", "holy_gl4es", false, false
			);
		assertTrue(gl4es.glesOrMobileWrapper());
		assertTrue(gl4es.gl4es());
		assertFalse(gl4es.supportsSamplerObjects());

		// Init render self-test pixel validator rejects solid black & GL errors, accepts ~(64,128,192)
		assertTrue(com.pixelscale.client.gl.MobileGlCompat.isSelfTestPixelValid(64, 128, 192, 0));
		assertTrue(com.pixelscale.client.gl.MobileGlCompat.isSelfTestPixelValid(63, 129, 191, 0));
		assertFalse(com.pixelscale.client.gl.MobileGlCompat.isSelfTestPixelValid(0, 0, 0, 0));
		assertFalse(com.pixelscale.client.gl.MobileGlCompat.isSelfTestPixelValid(64, 128, 192, 0x0500));

		assertEquals(
			PixelScaleMath.HardwareTier.INTEGRATED,
			PixelScaleMath.classifyHardware("MobileGlues (Adreno 730)")
		);
		assertEquals(
			PixelScaleMath.HardwareTier.INTEGRATED,
			PixelScaleMath.classifyHardware("LTW OpenGL ES 3.2 Mali-G710")
		);

		// 3. GLSL 330 -> GLSL ES 3.00 translation across all 11 shader resources & VBO fullscreen.vert check
		String vertSrc = readShader("/assets/pixelscale/shaders/fullscreen.vert");
		assertFalse(vertSrc.contains("gl_VertexID"), "fullscreen.vert must use VBO attribute aPos instead of gl_VertexID");
		assertTrue(vertSrc.contains("in vec2 aPos;"));

		for (String path : SHADER_RESOURCES) {
			String src = readShader(path);
			boolean isFrag = path.endsWith(".frag");
			String es = com.pixelscale.client.gl.MobileGlCompat.translateToGles300(src, isFrag);
			assertTrue(es.startsWith("#version 300 es\nprecision highp float;\nprecision highp int;"), path);
			assertFalse(es.contains("#version 330"), path);
		}
	}

	@Test
	void frameTimingPacingAdaptiveBaseFpsAndMidCycleCompletionBehaveCorrectly(@TempDir Path tempDir) throws Exception {
		// 1. resolveAdaptiveBaseFps must NEVER mistake CPU-only submit time for unthrottled GPU FPS
		assertEquals(22, PixelScaleMath.resolveAdaptiveBaseFps(22, 2.5f, 0.0f, false, true));
		assertEquals(45, PixelScaleMath.resolveAdaptiveBaseFps(45, 2.7f, 0.0f, false, true));
		// With valid GPU timer: bottleneck is max(CPU, GPU)
		assertEquals(22, PixelScaleMath.resolveAdaptiveBaseFps(22, 2.5f, 45.0f, true, true));
		assertEquals(25, PixelScaleMath.resolveAdaptiveBaseFps(25, 40.0f, 6.0f, true, true));
		assertEquals(125, PixelScaleMath.resolveAdaptiveBaseFps(30, 3.0f, 8.0f, true, true));
		// When uncapped, measuredRealFps is returned directly
		assertEquals(40, PixelScaleMath.resolveAdaptiveBaseFps(40, 3.0f, 8.0f, true, false));
		// Downstream adaptive / Match-Hz decisions must respect true GPU-limited base FPS under VSync
		int gpuBoundBase = PixelScaleMath.resolveAdaptiveBaseFps(22, 2.5f, 45.0f, true, true);
		assertEquals(1, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.ADAPTIVE_2X, gpuBoundBase, 28, 120, false));
		int vulkanNoTimerBase = PixelScaleMath.resolveAdaptiveBaseFps(45, 2.7f, 0.0f, false, true);
		assertEquals(3, PixelScaleMath.resolveEffectiveMultiplier(PixelScaleConfig.FrameGenMode.MATCH_HZ, vulkanNoTimerBase, 28, 120, false));

		// 2. Eco pacing wait: spaces held frames cleanly after previous frame end, zero stall before slow real frames
		long t0 = 1_000_000_000L;
		long interval60 = 16_666_667L;
		assertEquals(0L, PixelScaleMath.computeEcoPacingWaitNs(0L, t0, interval60, true, 18.0f));
		// Held frame right after real frame finishes waits the full target display interval
		assertEquals(interval60, PixelScaleMath.computeEcoPacingWaitNs(t0, t0, interval60, true, 18.0f));
		// Slow real frame (18ms >= 16.67ms) starts immediately with zero pre-render input stall
		assertEquals(0L, PixelScaleMath.computeEcoPacingWaitNs(t0, t0, interval60, false, 18.0f));
		// Fast real frame (6ms < 16.67ms) reserves its 6ms work time and waits only the slack (~10.67ms)
		long fastWait = PixelScaleMath.computeEcoPacingWaitNs(t0, t0, interval60, false, 6.0f);
		assertEquals(interval60 - 6_000_000L, fastWait, 1_000L);
		// Overdue or huge gap returns 0 (never blocks after a pause/hitch)
		assertEquals(0L, PixelScaleMath.computeEcoPacingWaitNs(t0, t0 + 20_000_000L, interval60, true, 6.0f));
		assertEquals(0L, PixelScaleMath.computeEcoPacingWaitNs(t0, t0 - 50_000_000L, interval60, true, 6.0f));

		// 3. Mid-cycle adaptive pause finishes the pending real frame (currColor, step == totalHeldSteps) instead of dropping it
		PixelScaleEngine engine = PixelScaleEngine.get();
		final int[] presentedSteps = { -1 };
		final int[] presentedTotals = { -1 };
		com.pixelscale.client.render.PixelScaleGpuBackend stubBackend = new com.pixelscale.client.render.PixelScaleGpuBackend() {
			private boolean hasHistory;
			@Override public boolean supportsTarget(Object renderTarget) { return renderTarget != null; }
			@Override public boolean hasFailed() { return false; }
			@Override public boolean tryRecover() { return true; }
			@Override public int getMaxTextureSize() { return 16384; }
			@Override public boolean hasFrameGenHistory() { return hasHistory; }
			@Override public boolean hasAllocatedTargets() { return hasHistory; }
			@Override public void beginGpuTimer() {}
			@Override public void endGpuTimer(boolean discard) {}
			@Override public float pollGpuTimerMs() { return -1.0f; }
			@Override public boolean captureWorldDepth(Object worldTarget, boolean beforeHandClear) { return false; }
			@Override public void capturePostHandDepth(Object worldTarget, boolean isReverseZ, boolean depthClearedBeforeHand, boolean irisShaderActive) {}
			@Override public void onRealWorldRendered(FrameInputs in, RealFrameOutcome out) {
				out.succeeded = true;
				if (in.fgAllowed) {
					if (hasHistory) {
						out.canInterpolate = true;
						out.totalHeldSteps = in.targetMult - 1;
						out.historySwapped = false;
					} else {
						hasHistory = true;
						out.canInterpolate = false;
						out.totalHeldSteps = 0;
						out.historySwapped = true;
					}
				}
			}
			@Override public boolean presentHeldRealFrame(FrameInputs in) {
				presentedSteps[0] = in.currentHeldStep;
				presentedTotals[0] = in.totalHeldSteps;
				return in.currentHeldStep >= in.totalHeldSteps;
			}
			@Override public void releaseUnusedResources(PixelScaleConfig c) {}
			@Override public void releaseTransientResources() { hasHistory = false; }
			@Override public void clearTemporalHistory() { hasHistory = false; }
			@Override public void close() { hasHistory = false; }
		};
		PixelScalePlatform plat = new PixelScalePlatform() {
			@Override public boolean isGlRenderTarget(Object renderTarget) { return false; }
			@Override public int getColorTextureId(Object renderTarget) { return 0; }
			@Override public int getDepthTextureId(Object renderTarget) { return 0; }
			@Override public int getTargetWidth(Object renderTarget) { return 1920; }
			@Override public int getTargetHeight(Object renderTarget) { return 1080; }
			@Override public Object getOrResizeScaledWorldTarget(Object existing, int width, int height) { return new Object(); }
			@Override public void destroyScaledWorldTarget(Object target) {}
			@Override public boolean isZZeroToOne() { return true; }
			@Override public boolean isReverseZ() { return true; }
			@Override public boolean isVsyncEnabled() { return true; }
			@Override public int getFramerateLimit() { return 260; }
			@Override public int getMonitorRefreshRateHz() { return 120; }
			@Override public String getGraphicsBackendName() { return "Vulkan"; }
			@Override public com.pixelscale.client.render.PixelScaleGpuBackend getGpuBackend() { return stubBackend; }
		};
		try {
			PixelScaleConfig.setConfigDir(tempDir);
			PixelScaleConfig liveCfg = PixelScaleConfig.get();
			liveCfg.enabled = true;
			liveCfg.frameGenMode = PixelScaleConfig.FrameGenMode.ADAPTIVE_2X;
			liveCfg.adaptiveMinBaseFps = 30;
			liveCfg.ecoMode = false;
			engine.setPlatform(plat);
			Object lvl = new Object();
			Object rt = new Object();

			// Prime 2 real frames with healthy FPS (50 real FPS -> 3x adaptive, totalHeldSteps = 2)
			Field realFpsField = PixelScaleEngine.class.getDeclaredField("measuredRealFps");
			realFpsField.setAccessible(true);
			Field workMsField = PixelScaleEngine.class.getDeclaredField("smoothedRealWorkMs");
			workMsField.setAccessible(true);
			assertEquals(PixelScaleEngine.FramePlan.REAL_WORLD_NATIVE, engine.beginFrame(true, lvl, rt, 1920, 1080));
			realFpsField.setInt(engine, 50);
			workMsField.setFloat(engine, 2.5f);
			engine.onRealWorldRendered(rt, rt);
			assertEquals(PixelScaleEngine.FramePlan.REAL_WORLD_NATIVE, engine.beginFrame(true, lvl, rt, 1920, 1080));
			engine.onRealWorldRendered(rt, rt);

			// Real FPS dips to 20 (< 30) mid-cycle while CPU work stays 2.5ms under VSync (no GPU timer):
			// 1) resolveTargetMultiplier must NOT inflate 20 -> 400 FPS from CPU submit time,
			// 2) pending cycle must jump straight to final held step (currColor, alpha=1.0) instead of dropping it.
			realFpsField.setInt(engine, 20);
			assertEquals(PixelScaleEngine.FramePlan.PRESENT_HELD_REAL_FRAME, engine.beginFrame(true, lvl, rt, 1920, 1080));
			engine.presentHeldRealFrame(rt);
			assertTrue(presentedTotals[0] >= 1, "Expected pending held cycle");
			assertEquals(presentedTotals[0], presentedSteps[0], "Mid-cycle pause must present final currColor step");

			// Following frame runs native 1x real world cleanly (adaptive FG paused)
			assertEquals(PixelScaleEngine.FramePlan.REAL_WORLD_NATIVE, engine.beginFrame(true, lvl, rt, 1920, 1080));

			// 4. Eco pacing refreshes post-sleep timestamp so currentRealBeginNs does not absorb pacing sleep
			Field ecoNsField = PixelScaleEngine.class.getDeclaredField("lastEcoFrameNs");
			ecoNsField.setAccessible(true);
			Field realBeginField = PixelScaleEngine.class.getDeclaredField("currentRealBeginNs");
			realBeginField.setAccessible(true);
			liveCfg.frameGenMode = PixelScaleConfig.FrameGenMode.ON_2X;
			liveCfg.ecoMode = true;
			final boolean[] vsyncFlag = { false };
			engine.setPlatform(new PixelScalePlatform() {
				@Override public boolean isGlRenderTarget(Object renderTarget) { return false; }
				@Override public int getColorTextureId(Object renderTarget) { return 0; }
				@Override public int getDepthTextureId(Object renderTarget) { return 0; }
				@Override public int getTargetWidth(Object renderTarget) { return 1920; }
				@Override public int getTargetHeight(Object renderTarget) { return 1080; }
				@Override public Object getOrResizeScaledWorldTarget(Object existing, int width, int height) { return new Object(); }
				@Override public void destroyScaledWorldTarget(Object target) {}
				@Override public boolean isZZeroToOne() { return true; }
				@Override public boolean isReverseZ() { return true; }
				@Override public boolean isVsyncEnabled() { return vsyncFlag[0]; }
				@Override public int getFramerateLimit() { return 260; }
				@Override public int getMonitorRefreshRateHz() { return 60; }
				@Override public String getGraphicsBackendName() { return "Vulkan"; }
				@Override public com.pixelscale.client.render.PixelScaleGpuBackend getGpuBackend() { return stubBackend; }
			});
			workMsField.setFloat(engine, 2.0f); // Leaves at least 6 ms even with a cached 120 Hz monitor.
			// A slow asynchronous GPU does not consume the CPU presentation interval.
			Field gpuMs = PixelScaleEngine.class.getDeclaredField("smoothedGpuWorkMs");
			Field gpuValid = PixelScaleEngine.class.getDeclaredField("gpuTimeValid");
			gpuMs.setAccessible(true);
			gpuValid.setAccessible(true);
			gpuMs.setFloat(engine, 19f);
			gpuValid.setBoolean(engine, true);
			Field lastSample = PixelScaleEngine.class.getDeclaredField("lastGpuSampleNs");
			lastSample.setAccessible(true);
			lastSample.setLong(engine, System.nanoTime());
			long beforeCallNs = System.nanoTime();
			ecoNsField.setLong(engine, beforeCallNs);
			assertEquals(PixelScaleEngine.FramePlan.REAL_WORLD_NATIVE, engine.beginFrame(true, lvl, rt, 1920, 1080));
			long recordedBeginNs = realBeginField.getLong(engine);
			assertTrue(recordedBeginNs - beforeCallNs >= 5_000_000L,
				"currentRealBeginNs must reflect post-sleep timestamp, deltaNs=" + (recordedBeginNs - beforeCallNs));
			liveCfg.ecoMode = false;
		} finally {
			PixelScaleConfig.get().enabled = false;
			engine.beginFrame(false, null, null, 0, 0);
			engine.setPlatform(null);
			PixelScaleConfig.setConfigDir(null);
		}
	}
}
