package com.pixelscale.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.backend.opengl.GlSampler;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;

public final class PlatformV26_3 implements PixelScalePlatform {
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
			return new TextureTarget("PixelScaleWorld", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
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
		return RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
	}

	@Override
	public boolean isReverseZ() {
		// Minecraft 26.2+ uses Reverse-Z by default (Iris UndoReverseZ is auto-detected from currProj.m32)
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
		AbstractTexture tex = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
		if (tex != null && tex.getTexture() instanceof GlTexture glTex) {
			return glTex.glId();
		}
		return 0;
	}

	@Override
	public int getBlockAtlasSamplerId() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.getTextureManager() == null) {
			return 0;
		}
		AbstractTexture tex = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
		if (tex != null && tex.getSampler() instanceof GlSampler glSampler) {
			return glSampler.getId();
		}
		return 0;
	}

	@Override
	public boolean isGuiScreenOpen() {
		Minecraft mc = Minecraft.getInstance();
		return mc != null && mc.gui != null && mc.gui.screen() != null
			&& !mc.gui.screen().getClass().getName().endsWith("PixelScaleScreen");
	}
}
