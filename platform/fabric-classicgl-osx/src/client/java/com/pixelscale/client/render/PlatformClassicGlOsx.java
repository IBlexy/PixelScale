package com.pixelscale.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;

/**
 * Classic OpenGL RenderTarget backend for Minecraft 1.20.1 through 1.21.1 (with Minecraft.ON_OSX flag).
 */
public final class PlatformClassicGlOsx implements PixelScalePlatform {
	@Override
	public boolean isGlRenderTarget(Object renderTarget) {
		return renderTarget instanceof RenderTarget rt && rt.getColorTextureId() > 0;
	}

	@Override
	public int getColorTextureId(Object renderTarget) {
		return (renderTarget instanceof RenderTarget rt) ? rt.getColorTextureId() : 0;
	}

	@Override
	public int getDepthTextureId(Object renderTarget) {
		return (renderTarget instanceof RenderTarget rt) ? rt.getDepthTextureId() : 0;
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
			return new ScaledTextureTarget(width, height);
		}
		if (target.width != width || target.height != height) {
			target.resize(width, height, Minecraft.ON_OSX);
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

	@Override
	public int getBlockAtlasTextureId() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.getTextureManager() == null) {
			return 0;
		}
		AbstractTexture tex = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
		return (tex != null) ? tex.getId() : 0;
	}

	@Override
	public boolean isGuiScreenOpen() {
		Minecraft mc = Minecraft.getInstance();
		return mc != null && mc.screen != null && !mc.screen.getClass().getName().endsWith("PixelScaleScreen");
	}

	private static final class ScaledTextureTarget extends TextureTarget {
		ScaledTextureTarget(int width, int height) {
			super(width, height, true, Minecraft.ON_OSX);
		}

		@Override
		public void bindWrite(boolean setViewport) {
			if (IrisCompatBridge.isShadowPassActive()) {
				super.bindWrite(false);
				return;
			}
			super.bindWrite(setViewport || !IrisCompatBridge.isShaderPackInUse());
		}
	}
}
