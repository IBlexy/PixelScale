package com.pixelscale.client.render;

/**
 * Version-specific Minecraft / Blaze3D bridge implemented by each game-version adapter.
 */
public interface PixelScalePlatform {
	boolean isGlRenderTarget(Object renderTarget);

	int getColorTextureId(Object renderTarget);

	int getDepthTextureId(Object renderTarget);

	int getTargetWidth(Object renderTarget);

	int getTargetHeight(Object renderTarget);

	Object getOrResizeScaledWorldTarget(Object existing, int width, int height);

	void destroyScaledWorldTarget(Object target);

	boolean isZZeroToOne();

	boolean isReverseZ();

	default boolean isVsyncEnabled() {
		return false;
	}

	default int getFramerateLimit() {
		return 260;
	}

	default int getMonitorRefreshRateHz() {
		return 60;
	}

	/**
	 * OpenGL texture name of Minecraft's block atlas, used to apply a negative mip LOD bias while the
	 * world renders at reduced resolution. Returns 0 when unavailable.
	 */
	default int getBlockAtlasTextureId() {
		return 0;
	}

	/**
	 * OpenGL sampler object bound with Minecraft's block atlas (1.21.11+ / 26.x), or 0 when texture-level
	 * parameters are used.
	 */
	default int getBlockAtlasSamplerId() {
		return 0;
	}

	/**
	 * True when an inventory, chat, pause, or other modal GUI screen is open (excluding PixelScaleScreen
	 * live split-screen preview), allowing the optical flow pyramid to be bypassed to save GPU power.
	 */
	default boolean isGuiScreenOpen() {
		return false;
	}

	/**
	 * Backend-agnostic GPU renderer name (works on both OpenGL and Vulkan in MC 26.4+ without touching GL11).
	 */
	default String getGpuRendererName() {
		return "";
	}

	/**
	 * Active graphics backend label (e.g. "OpenGL" or "Vulkan").
	 */
	default String getGraphicsBackendName() {
		return "OpenGL";
	}

	/**
	 * Optional backend-agnostic GPU executor (e.g. MC 26.4+ RenderPearl for Vulkan).
	 * When non-null and {@link #isGlRenderTarget(Object)} is false, {@link PixelScaleEngine} delegates
	 * all shader passes and GPU resources to this backend instead of entering passthrough.
	 */
	default PixelScaleGpuBackend getGpuBackend() {
		return null;
	}

	/**
	 * Stable identity token for a render target's color or depth attachment so Iris target sync detects
	 * buffer recreation on both OpenGL (texture ID) and Vulkan (GpuTexture identity hash).
	 */
	default int getTargetResourceKey(Object renderTarget, boolean depth) {
		return depth ? getDepthTextureId(renderTarget) : getColorTextureId(renderTarget);
	}
}
