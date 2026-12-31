package com.pixelscale.client.diagnostics;

import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.config.PixelScaleMetadata;
import com.pixelscale.client.render.IrisCompatBridge;
import com.pixelscale.client.render.PixelScaleEngine;
import com.pixelscale.client.render.PixelScaleTelemetry;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Builds a privacy-sanitized diagnostic report for clipboard copy (Tools tab & Troubleshooting screen).
 * Strictly strips OS usernames, file paths, IPv4/IPv6 addresses, and Minecraft formatting codes.
 */
public final class PixelScaleDiagnostics {
	public record Snapshot(
		String modVersion,
		String mcVersion,
		String loaderName,
		String backendName,
		String gpuName,
		String driverInfo,
		String irisVersion,
		boolean irisShadersActive,
		String sodiumVersion,
		String f3Line,
		PixelScaleConfig config
	) {
	}

	private static final Pattern MC_COLOR_CODES = Pattern.compile("\u00A7[0-9a-fA-Fk-oK-OrR]");
	private static final Pattern WIN_PATH = Pattern.compile("[A-Za-z]:\\\\[^\\s\"'<>|,;\\])]+");
	private static final Pattern UNIX_HOME_PATH = Pattern.compile("/(?:Users|home)/[^/\\s\"'<>|,;\\])]+(?:/[^\\s\"'<>|,;\\])]*)?");
	private static final Pattern IPV4 = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?\\b");
	private static final Pattern IPV6 = Pattern.compile("\\b(?:[0-9a-fA-F]{1,4}:){2,7}[0-9a-fA-F]{1,4}\\b");

	private PixelScaleDiagnostics() {
	}

	public static String buildLiveReport() {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		if (!cfg.enableDiagnosticTools) {
			return "";
		}
		PixelScaleEngine engine = PixelScaleEngine.get();
		String[] gpuAndDriver = detectGpuAndDriver(engine);
		String irisVer = PixelScaleMetadata.getFirstInstalledModVersion("iris", "oculus");
		String sodiumVer = PixelScaleMetadata.getFirstInstalledModVersion("sodium", "embeddium", "rubidium");
		String f3 = PixelScaleTelemetry.formatF3Line();

		Snapshot snap = new Snapshot(
			PixelScaleMetadata.getVersion(),
			PixelScaleMetadata.getMinecraftVersion(),
			PixelScaleMetadata.getLoaderName(),
			engine.getGraphicsBackendName(),
			gpuAndDriver[0],
			gpuAndDriver[1],
			irisVer != null ? irisVer : "not installed",
			engine.isIrisShaderActiveCached() || IrisCompatBridge.isShaderPackInUse(),
			sodiumVer != null ? sodiumVer : "not installed",
			f3,
			cfg
		);
		return buildReport(snap, System.getProperty("user.name", ""));
	}

	public static String buildReport(Snapshot snap, String osUserName) {
		if (snap == null) {
			return "";
		}
		PixelScaleConfig c = snap.config() != null ? snap.config() : new PixelScaleConfig();
		StringBuilder sb = new StringBuilder(1024);
		sb.append("=== PixelScale Diagnostic Report ===\n");
		sb.append("Mod Version: ").append(safeField(snap.modVersion(), osUserName)).append('\n');
		sb.append("Minecraft: ").append(safeField(snap.mcVersion(), osUserName)).append('\n');
		sb.append("Loader: ").append(safeField(snap.loaderName(), osUserName)).append('\n');
		sb.append("Backend: ").append(safeField(snap.backendName(), osUserName)).append('\n');
		sb.append("GPU: ").append(safeField(snap.gpuName(), osUserName)).append('\n');
		sb.append("Driver: ").append(safeField(snap.driverInfo(), osUserName)).append('\n');
		sb.append("Iris/Oculus: ").append(safeField(snap.irisVersion(), osUserName))
			.append(" (shadersActive=").append(snap.irisShadersActive()).append(")\n");
		sb.append("Sodium/Embeddium: ").append(safeField(snap.sodiumVersion(), osUserName)).append('\n');
		sb.append("F3 Line: ").append(safeField(stripColorCodes(snap.f3Line()), osUserName)).append('\n');
		sb.append("--- Settings ---\n");
		sb.append("configVersion=").append(c.configVersion)
			.append(", activeProfile=").append(c.activeProfile)
			.append(", enabled=").append(c.enabled).append('\n');
		sb.append("frameGenMode=").append(c.frameGenMode)
			.append(", adaptiveMinBaseFps=").append(c.adaptiveMinBaseFps)
			.append(", lowLatencyFg=").append(c.lowLatencyFg)
			.append(", ecoMode=").append(c.ecoMode).append('\n');
		sb.append("upscaleMode=").append(c.upscaleMode)
			.append(", upscaleQuality=").append(c.upscaleQuality)
			.append(", customRenderScale=").append(String.format(Locale.ROOT, "%.2f", c.customRenderScale))
			.append(", targetDynamicFps=").append(c.targetDynamicFps).append('\n');
		sb.append("rcasSharpness=").append(String.format(Locale.ROOT, "%.2f", c.rcasSharpness))
			.append(", rcasAtNative=").append(c.rcasAtNative)
			.append(", motionBlurStrength=").append(String.format(Locale.ROOT, "%.2f", c.motionBlurStrength)).append('\n');
		sb.append("useDepthReprojection=").append(c.useDepthReprojection)
			.append(" (").append(c.triUseDepthReprojection).append(')')
			.append(", opticalFlowRefinement=").append(c.opticalFlowRefinement)
			.append(" (").append(c.triOpticalFlowRefinement).append(')')
			.append(", fastOpticalFlow=").append(c.fastOpticalFlow)
			.append(" (").append(c.triFastOpticalFlow).append(')')
			.append(", flowConfidenceStrength=").append(String.format(Locale.ROOT, "%.2f", c.flowConfidenceStrength)).append('\n');
		sb.append("subPixelJitter=").append(c.subPixelJitter)
			.append(" (").append(c.triSubPixelJitter).append(')')
			.append(", negativeMipBias=").append(c.negativeMipBias)
			.append(" (").append(c.triNegativeMipBias).append(")\n");
		sb.append("splitScreenCompare=").append(c.splitScreenCompare)
			.append(", splitScreenPosition=").append(String.format(Locale.ROOT, "%.2f", c.splitScreenPosition))
			.append(", showF3DebugInfo=").append(c.showF3DebugInfo)
			.append(", showHudOverlay=").append(c.showHudOverlay)
			.append(", showFrameTimeGraph=").append(c.showFrameTimeGraph)
			.append(", debugShowMotionVectors=").append(c.debugShowMotionVectors).append('\n');
		return sanitize(sb.toString(), osUserName);
	}

	public static String stripColorCodes(String text) {
		if (text == null || text.isEmpty()) {
			return "";
		}
		return MC_COLOR_CODES.matcher(text).replaceAll("");
	}

	/**
	 * Strips Windows/Unix paths, IPv4/IPv6 addresses, and OS username occurrences from diagnostic output.
	 */
	public static String sanitize(String raw, String osUserName) {
		if (raw == null || raw.isEmpty()) {
			return "";
		}
		String out = raw;
		out = WIN_PATH.matcher(out).replaceAll("<path>");
		out = UNIX_HOME_PATH.matcher(out).replaceAll("<path>");
		out = IPV4.matcher(out).replaceAll("<ip>");
		out = IPV6.matcher(out).replaceAll("<ip>");
		if (osUserName != null && osUserName.length() >= 3) {
			Pattern userPat = Pattern.compile("(?i)\\b" + Pattern.quote(osUserName) + "\\b");
			out = userPat.matcher(out).replaceAll("<user>");
		}
		return out;
	}

	private static String safeField(String val, String osUserName) {
		if (val == null || val.isBlank()) {
			return "unknown";
		}
		return sanitize(val.replace('\r', ' ').replace('\n', ' ').trim(), osUserName);
	}

	/**
	 * Safely reads GPU name & driver version via RenderPearl DeviceInfo on MC 26.4+ (reflection)
	 * or GL11 when an OpenGL context is current (never calls GL11 on Vulkan).
	 */
	public static String[] detectGpuAndDriver(PixelScaleEngine engine) {
		String gpu = "";
		String driver = "";
		try {
			Class<?> rs = Class.forName("com.mojang.blaze3d.systems.RenderSystem");
			Method tryGetDevice = rs.getMethod("tryGetDevice");
			Object dev = tryGetDevice.invoke(null);
			// Loader initialization can precede creation of the render device.
			if (dev == null) return new String[] { "unknown", "unknown" };
			Object info = dev.getClass().getMethod("getDeviceInfo").invoke(dev);
			if (info != null) {
				gpu = invokeStringMethod(info, "name");
				String vendor = invokeStringMethod(info, "vendorName");
				if (vendor.isEmpty()) {
					vendor = invokeStringMethod(info, "vendor");
				}
				String ver = invokeStringMethod(info, "driverInfo");
				if (ver.isEmpty()) {
					ver = invokeStringMethod(info, "version");
				}
				if (!vendor.isEmpty() && !ver.isEmpty()) {
					driver = ver.contains(vendor) ? ver : (vendor + " " + ver);
				} else if (!ver.isEmpty()) {
					driver = ver;
				} else if (!vendor.isEmpty()) {
					driver = vendor;
				}
			}
		} catch (Throwable ignored) {
		}
		if (gpu.isEmpty() && engine != null && !engine.isCustomGpuBackendActive() && !engine.isNonGlBackendActive()) {
			try {
				if (GL.getCapabilities() != null) {
					String r = GL11.glGetString(GL11.GL_RENDERER);
					String v = GL11.glGetString(GL11.GL_VERSION);
					if (r != null) gpu = r;
					if (v != null) driver = v;
				}
			} catch (Throwable ignored) {
			}
		}
		return new String[] {
			gpu.isEmpty() ? "unknown" : gpu,
			driver.isEmpty() ? "unknown" : driver
		};
	}

	private static String invokeStringMethod(Object target, String name) {
		try {
			Method m = target.getClass().getMethod(name);
			Object res = m.invoke(target);
			return res != null ? res.toString().trim() : "";
		} catch (Throwable ignored) {
			return "";
		}
	}
}
