package com.pixelscale.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureHandle;

import java.lang.reflect.Method;

public final class PlatformV26_4 implements PixelScalePlatform {
	private static final String GL_TEXTURE_CLASS = "com.mojang.renderpearl.backend.opengl.GlTexture";
	private static final String GL_SAMPLER_CLASS = "com.mojang.renderpearl.backend.opengl.GlSampler";

	private static volatile Method glTextureIdMethod;
	private static volatile Method glSamplerIdMethod;

	private final RenderPearlBackendV26_4 gpuBackend = new RenderPearlBackendV26_4();

	private static Class<?> findClassInHierarchy(Object obj, String exactName) {
		if (obj == null) {
			return null;
		}
		for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
			if (exactName.equals(c.getName())) {
				return c;
			}
		}
		return null;
	}

	private static int extractGlTextureId(Object obj) {
		Class<?> glTexClass = findClassInHierarchy(obj, GL_TEXTURE_CLASS);
		if (glTexClass == null) {
			return 0;
		}
		try {
			Method m = glTextureIdMethod;
			if (m == null) {
				m = glTexClass.getDeclaredMethod("glId");
				m.setAccessible(true);
				glTextureIdMethod = m;
			}
			return ((Integer) m.invoke(obj)).intValue();
		} catch (Throwable ignored) {
			return 0;
		}
	}

	private static int extractGlSamplerId(Object obj) {
		Class<?> glSamplerClass = findClassInHierarchy(obj, GL_SAMPLER_CLASS);
		if (glSamplerClass == null) {
			return 0;
		}
		try {
			Method m = glSamplerIdMethod;
			if (m == null) {
				m = glSamplerClass.getDeclaredMethod("getId");
				m.setAccessible(true);
				glSamplerIdMethod = m;
			}
			return ((Integer) m.invoke(obj)).intValue();
		} catch (Throwable ignored) {
			return 0;
		}
	}

	@Override
	public boolean isGlRenderTarget(Object renderTarget) {
		return renderTarget instanceof RenderTarget rt && findClassInHierarchy(rt.getColorTexture(), GL_TEXTURE_CLASS) != null;
	}

	@Override
	public int getColorTextureId(Object renderTarget) {
		if (renderTarget instanceof RenderTarget rt) {
			return extractGlTextureId(rt.getColorTexture());
		}
		return 0;
	}

	@Override
	public int getDepthTextureId(Object renderTarget) {
		if (renderTarget instanceof RenderTarget rt) {
			return extractGlTextureId(rt.getDepthTexture());
		}
		return 0;
	}

	@Override
	public int getTargetWidth(Object renderTarget) {
		return (renderTarget instanceof RenderTarget rt) ? rt.width : 0;
	}

	@Override
	public int getTargetHeight(Object renderTarget) {
		return (renderTarget instanceof RenderTarget rt) ? rt.height : 0;
	}

	@Override
	public Object getOrResizeScaledWorldTarget(Object existing, int width, int height) {
		TextureTarget target = (existing instanceof TextureTarget t) ? t : null;
		boolean needsInitClear = false;
		if (target == null) {
			target = new TextureTarget("PixelScaleWorld", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
			needsInitClear = true;
		} else if (target.width != width || target.height != height) {
			target.resize(width, height);
			needsInitClear = true;
		}
		if (needsInitClear && target.getColorTexture() != null && target.getDepthTexture() != null) {
			// Initialize newly allocated Vulkan/GL images once (Reverse-Z far = 0.0) so scaled frames avoid per-frame clear drains.
			RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
				target.getColorTexture(),
				new org.joml.Vector4f(0.0f, 0.0f, 0.0f, 1.0f),
				target.getDepthTexture(),
				0.0D
			);
		}
		return target;
	}

	@Override
	public void destroyScaledWorldTarget(Object target) {
		if (target instanceof TextureTarget tt) {
			tt.destroyBuffers();
		}
	}

	@Override
	public boolean isZZeroToOne() {
		return RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
	}

	@Override
	public boolean isReverseZ() {
		return true;
	}

	@Override
	public boolean isVsyncEnabled() {
		Minecraft mc = Minecraft.getInstance();
		return mc != null && mc.options != null && Boolean.TRUE.equals(mc.options.enableVsync().get());
	}

	@Override
	public int getFramerateLimit() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.options == null) {
			return 260;
		}
		Integer limit = mc.options.framerateLimit().get();
		return (limit != null) ? limit : 260;
	}

	@Override
	public int getMonitorRefreshRateHz() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.getWindow() == null) {
			return 60;
		}
		Monitor monitor = mc.getWindow().findBestMonitor();
		if (monitor != null) {
			VideoMode mode = monitor.currentMode();
			if (mode != null) {
				int hz = Math.round(mode.getRefreshRate());
				if (hz >= 30 && hz <= 480) {
					return hz;
				}
			}
		}
		return 60;
	}

	@Override
	public int getBlockAtlasTextureId() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.getTextureManager() == null) {
			return 0;
		}
		TextureHandle handle = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
		GpuTextureView view = (handle != null) ? handle.textureView() : null;
		return (view != null) ? extractGlTextureId(view.texture()) : 0;
	}

	@Override
	public int getBlockAtlasSamplerId() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.getTextureManager() == null) {
			return 0;
		}
		TextureHandle handle = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
		return (handle != null) ? extractGlSamplerId(handle.sampler()) : 0;
	}

	@Override
	public boolean isGuiScreenOpen() {
		Minecraft mc = Minecraft.getInstance();
		return mc != null && mc.gui != null && mc.gui.screen() != null
			&& !mc.gui.screen().getClass().getName().endsWith("PixelScaleScreen");
	}

	@Override
	public String getGpuRendererName() {
		try {
			var dev = RenderSystem.tryGetDevice();
			if (dev != null && dev.getDeviceInfo() != null && dev.getDeviceInfo().name() != null) {
				return dev.getDeviceInfo().name();
			}
		} catch (Throwable ignored) {
		}
		return "";
	}

	@Override
	public String getGraphicsBackendName() {
		try {
			var dev = RenderSystem.tryGetDevice();
			if (dev != null && dev.getDeviceInfo() != null && dev.getDeviceInfo().backendName() != null) {
				return dev.getDeviceInfo().backendName();
			}
		} catch (Throwable ignored) {
		}
		return "OpenGL";
	}

	@Override
	public PixelScaleGpuBackend getGpuBackend() {
		return gpuBackend;
	}

	@Override
	public int getTargetResourceKey(Object renderTarget, boolean depth) {
		if (renderTarget instanceof RenderTarget rt) {
			Object tex = depth ? rt.getDepthTexture() : rt.getColorTexture();
			int glId = extractGlTextureId(tex);
			if (glId > 0) {
				return glId;
			}
			return System.identityHashCode(tex);
		}
		return 0;
	}
}
