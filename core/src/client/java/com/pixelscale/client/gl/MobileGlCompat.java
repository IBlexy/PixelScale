package com.pixelscale.client.gl;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GLCapabilities;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Detects Android / mobile OpenGL ES translation layers (MJLauncher / MojoLauncher / PojavLauncher:
 * MobileGlues, LTW, GL4ES, ANGLE, Zink/Turnip/Freedreno/Panfrost, Mali/Adreno/PowerVR) and adapts
 * GLSL headers and unsupported desktop-only OpenGL queries accordingly.
 */
public final class MobileGlCompat {
	private static final Pattern VERSION_HEADER = Pattern.compile("(?m)^\\s*#version\\s+[^\\r\\n]*");

	public record Profile(
		boolean glesOrMobileWrapper,
		boolean gl4es,
		boolean preferGles300Shader,
		boolean supportsSamplerObjects,
		boolean supportsAsyncTimerQuery,
		boolean supportsTexLevelParameter,
		boolean supportsLodBias,
		boolean supportsFramebufferSrgb
	) {
		public static Profile desktopDefault() {
			return new Profile(false, false, false, true, true, true, true, true);
		}
	}

	private static volatile Profile cachedProfile;
	private static volatile boolean samplerObjectsRuntimeBroken;

	private MobileGlCompat() {
	}

	public static boolean canUseSamplerObjects() {
		return !samplerObjectsRuntimeBroken && get().supportsSamplerObjects();
	}

	public static void markSamplerObjectsBroken() {
		samplerObjectsRuntimeBroken = true;
	}

	/**
	 * Validates the 4x4 one-time init render+blit self-test pixel (expected RGB ~64, 128, 192).
	 * Rejects solid black (0,0,0) or GL errors so broken wrappers never black-screen the 3D world.
	 */
	public static boolean isSelfTestPixelValid(int r, int g, int b, int glError) {
		if (glError != GL11.GL_NO_ERROR) {
			return false;
		}
		return Math.abs(r - 64) <= 24 && Math.abs(g - 128) <= 24 && Math.abs(b - 192) <= 24;
	}

	public static Profile get() {
		Profile p = cachedProfile;
		if (p != null) {
			return p;
		}
		try {
			GLCapabilities caps = GL.getCapabilities();
			if (caps == null) {
				return Profile.desktopDefault();
			}
			String ver = safeLower(GL11.glGetString(GL11.GL_VERSION));
			String ren = safeLower(GL11.glGetString(GL11.GL_RENDERER));
			String ven = safeLower(GL11.glGetString(GL11.GL_VENDOR));
			String envHint = safeLower(System.getenv("POJAV_RENDERER")) + " "
				+ safeLower(System.getenv("MOJO_RENDERER")) + " "
				+ safeLower(System.getenv("LIBGL_ES"));
			boolean hasSamplerExt = caps.OpenGL33 || caps.GL_ARB_sampler_objects;
			boolean hasTimerExt = caps.OpenGL33 || caps.GL_ARB_timer_query;
			p = detectProfile(ver, ren, ven, envHint, hasSamplerExt, hasTimerExt);
			cachedProfile = p;
			return p;
		} catch (Throwable ignored) {
			return Profile.desktopDefault();
		}
	}

	public static boolean isCachedMobileWrapper() {
		Profile p = cachedProfile;
		if (p != null) {
			return p.glesOrMobileWrapper();
		}
		String env = safeLower(System.getenv("POJAV_RENDERER")) + " "
			+ safeLower(System.getenv("MOJO_RENDERER")) + " "
			+ safeLower(System.getenv("LIBGL_ES"));
		return !env.isBlank();
	}

	public static Profile detectProfile(
		String glVersion,
		String glRenderer,
		String glVendor,
		String envHints,
		boolean hasSamplerExt,
		boolean hasTimerExt
	) {
		String ver = safeLower(glVersion);
		String ren = safeLower(glRenderer);
		String ven = safeLower(glVendor);
		String env = safeLower(envHints);
		String all = ver + " | " + ren + " | " + ven + " | " + env;

		boolean isGlesVersion = ver.contains("opengl es");
		boolean hasMobileToken = isGlesVersion
			|| all.contains("mobileglues")
			|| all.contains("gl4es")
			|| all.contains("ltw")
			|| all.contains("large thin wrapper")
			|| all.contains("holy")
			|| all.contains("pojav")
			|| all.contains("mojolauncher")
			|| all.contains("zalith")
			|| all.contains("amethyst")
			|| all.contains("mali")
			|| all.contains("immortalis")
			|| all.contains("adreno")
			|| all.contains("powervr")
			|| all.contains("maleoon")
			|| all.contains("xclipse")
			|| all.contains("turnip")
			|| all.contains("zink")
			|| all.contains("freedreno")
			|| all.contains("panfrost")
			|| all.contains("virgl");

		boolean isModernWrapper = all.contains("mobileglues") || all.contains("ltw") || all.contains("large thin wrapper") || all.contains("zink") || all.contains("turnip");
		boolean isGl4es = !isModernWrapper && (all.contains("gl4es") || all.contains("holy"));
		// Sampler objects (glBindSampler) are core in both Desktop GL 3.3 and OpenGL ES 3.0 (LTW/MobileGlues).
		// On MC 26.3+, RenderPearl binds mipmapped GlSamplers on texture units 0..N; unbinding them is mandatory
		// so single-mip PixelScale FBO textures are not treated as mipmap-incomplete (solid black) on GLES 3.0.
		boolean supportsSamplers = !isGl4es && (hasSamplerExt || isGlesVersion);

		return new Profile(
			hasMobileToken,
			isGl4es,
			isGlesVersion,
			supportsSamplers,
			!hasMobileToken && hasTimerExt,
			!hasMobileToken,
			!hasMobileToken,
			!hasMobileToken
		);
	}

	public static String translateToGles300(String glsl330Source, boolean fragmentShader) {
		if (glsl330Source == null) {
			return "";
		}
		String header = "#version 300 es\nprecision highp float;\nprecision highp int;";
		if (VERSION_HEADER.matcher(glsl330Source).find()) {
			return VERSION_HEADER.matcher(glsl330Source).replaceFirst(header);
		}
		return header + "\n" + glsl330Source;
	}

	private static String safeLower(String s) {
		return (s == null) ? "" : s.toLowerCase(Locale.ROOT);
	}
}
