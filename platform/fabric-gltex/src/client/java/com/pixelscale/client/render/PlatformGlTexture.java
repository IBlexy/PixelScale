package com.pixelscale.client.render;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Shared Blaze3D GlTexture backend for Minecraft 1.21.5 through 1.21.11 (classic OpenGL depth convention).
 */
public final class PlatformGlTexture implements PixelScalePlatform {
	@Override
	public boolean isGlRenderTarget(Object renderTarget) {
		return renderTarget instanceof RenderTarget rt && rt.getColorTexture() instanceof GlTexture;
	}

	@Override
	public int getColorTextureId(Object renderTarget) {
		if (renderTarget instanceof RenderTarget rt && rt.getColorTexture() instanceof GlTexture tex) {
			return tex.glId();
		}
		return 0;
	}

	@Override
	public int getDepthTextureId(Object renderTarget) {
		if (renderTarget instanceof RenderTarget rt && rt.getDepthTexture() instanceof GlTexture tex) {
			return tex.glId();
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
		if (target == null) {
			return new TextureTarget("PixelScaleWorld", width, height, true);
		}
		if (target.width != width || target.height != height) {
			target.resize(width, height);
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
		return false;
	}

	@Override
	public boolean isReverseZ() {
		return false;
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
		int hz = mc.getWindow().getRefreshRate();
		return (hz >= 30 && hz <= 480) ? hz : 60;
	}

	private static boolean atlasReflectionInit;
	private static Object blocksAtlasLocation;
	private static Method getTextureMethod;
	private static Method getSamplerMethod;
	private static Method glSamplerGetIdMethod;

	private static AbstractTexture resolveBlockAtlas() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.getTextureManager() == null) {
			return null;
		}
		if (!atlasReflectionInit) {
			atlasReflectionInit = true;
			try {
				Field locField = TextureAtlas.class.getField("LOCATION_BLOCKS");
				blocksAtlasLocation = locField.get(null);
				if (blocksAtlasLocation != null) {
					getTextureMethod = TextureManager.class.getMethod("getTexture", locField.getType());
				}
			} catch (Throwable ignored) {
			}
			try {
				getSamplerMethod = AbstractTexture.class.getMethod("getSampler");
				Class<?> glSamplerCls = Class.forName("com.mojang.blaze3d.opengl.GlSampler");
				glSamplerGetIdMethod = glSamplerCls.getMethod("getId");
			} catch (Throwable ignored) {
			}
		}
		if (blocksAtlasLocation == null || getTextureMethod == null) {
			return null;
		}
		try {
			Object res = getTextureMethod.invoke(mc.getTextureManager(), blocksAtlasLocation);
			return (res instanceof AbstractTexture at) ? at : null;
		} catch (Throwable ignored) {
			return null;
		}
	}

	@Override
	public int getBlockAtlasTextureId() {
		AbstractTexture at = resolveBlockAtlas();
		if (at != null && at.getTexture() instanceof GlTexture glTex) {
			return glTex.glId();
		}
		return 0;
	}

	@Override
	public int getBlockAtlasSamplerId() {
		if (getSamplerMethod == null || glSamplerGetIdMethod == null) {
			return 0;
		}
		AbstractTexture at = resolveBlockAtlas();
		if (at == null) {
			return 0;
		}
		try {
			Object sampler = getSamplerMethod.invoke(at);
			if (sampler != null && glSamplerGetIdMethod.getDeclaringClass().isInstance(sampler)) {
				return (Integer) glSamplerGetIdMethod.invoke(sampler);
			}
		} catch (Throwable ignored) {
		}
		return 0;
	}

	@Override
	public boolean isGuiScreenOpen() {
		Minecraft mc = Minecraft.getInstance();
		return mc != null && mc.screen != null && !mc.screen.getClass().getName().endsWith("PixelScaleScreen");
	}
}
