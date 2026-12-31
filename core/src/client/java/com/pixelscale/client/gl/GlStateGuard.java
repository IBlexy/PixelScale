package com.pixelscale.client.gl;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/**
 * Captures and restores OpenGL pipeline state around PixelScale fullscreen passes
 * so Iris, Sodium, Minecraft GUI, and mobile OpenGL ES wrappers never get corrupted.
 */
public final class GlStateGuard implements AutoCloseable {
	private final boolean trackSamplers;
	private final boolean trackFramebufferSrgb;
	private final int prevProgram;
	private final int prevVao;
	private final int prevArrayBuffer;
	private final int prevDrawFbo;
	private final int prevReadFbo;
	private final int prevActiveTex;
	private final int[] prevTex2D;
	private final int[] prevSamplers;
	private final boolean hasExtraActiveUnit;
	private final int prevExtraTex2D;
	private final int prevExtraSampler;
	private final int[] prevViewport = new int[4];
	private final boolean prevBlend;
	private final boolean prevDepthTest;
	private final boolean prevStencilTest;
	private final boolean prevCullFace;
	private final boolean prevScissor;
	private final boolean prevFramebufferSrgb;
	private final boolean prevDepthMask;
	private final int prevUnpackAlignment;
	private final int prevPackAlignment;
	private final boolean[] prevColorMask = new boolean[4];

	private GlStateGuard(int units) {
		prevTex2D = new int[units];
		prevSamplers = new int[units];
		MobileGlCompat.Profile compat = MobileGlCompat.get();
		this.trackSamplers = MobileGlCompat.canUseSamplerObjects();
		this.trackFramebufferSrgb = compat.supportsFramebufferSrgb();
		this.prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
		this.prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
		this.prevArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
		this.prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
		this.prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
		this.prevActiveTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
		int activeIdx = this.prevActiveTex - GL13.GL_TEXTURE0;
		if (activeIdx < 0 || activeIdx >= prevTex2D.length) {
			this.hasExtraActiveUnit = true;
			this.prevExtraTex2D = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
			this.prevExtraSampler = queryBoundSamplerSafe();
		} else {
			this.hasExtraActiveUnit = false;
			this.prevExtraTex2D = 0;
			this.prevExtraSampler = 0;
		}

		for (int i = 0; i < prevTex2D.length; i++) {
			GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
			prevTex2D[i] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
			if (this.trackSamplers && MobileGlCompat.canUseSamplerObjects()) {
				prevSamplers[i] = queryBoundSamplerSafe();
			}
		}
		GL13.glActiveTexture(this.prevActiveTex);

		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer vp = stack.mallocInt(4);
			GL11.glGetIntegerv(GL11.GL_VIEWPORT, vp);
			for (int i = 0; i < 4; i++) {
				prevViewport[i] = vp.get(i);
			}

			ByteBuffer cm = stack.malloc(4);
			GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, cm);
			for (int i = 0; i < 4; i++) {
				prevColorMask[i] = cm.get(i) != 0;
			}
		}

		this.prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);
		this.prevDepthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
		this.prevStencilTest = GL11.glIsEnabled(GL11.GL_STENCIL_TEST);
		this.prevCullFace = GL11.glIsEnabled(GL11.GL_CULL_FACE);
		this.prevScissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
		this.prevFramebufferSrgb = this.trackFramebufferSrgb && GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
		this.prevDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
		this.prevUnpackAlignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
		this.prevPackAlignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
	}

	public static GlStateGuard capture() {
		return new GlStateGuard(8);
	}

	public static GlStateGuard capture(int units) {
		if (units < 1 || units > 8) throw new IllegalArgumentException("Invalid texture unit count");
		return new GlStateGuard(units);
	}

	public void prepareFullscreenPass() {
		GL13.glActiveTexture(GL13.GL_TEXTURE0);
		GL11.glDisable(GL11.GL_BLEND);
		GL11.glDisable(GL11.GL_DEPTH_TEST);
		GL11.glDisable(GL11.GL_STENCIL_TEST);
		GL11.glDisable(GL11.GL_CULL_FACE);
		GL11.glDisable(GL11.GL_SCISSOR_TEST);
		if (trackFramebufferSrgb) {
			GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
		}
		GL11.glDepthMask(false);
		GL11.glColorMask(true, true, true, true);
		if (trackSamplers && MobileGlCompat.canUseSamplerObjects()) {
			for (int i = 0; i < prevSamplers.length; i++) {
				bindSamplerSafe(i, 0);
			}
		}
	}

	@Override
	public void close() {
		boolean restoreSamplers = trackSamplers && MobileGlCompat.canUseSamplerObjects();
		for (int i = 0; i < prevTex2D.length; i++) {
			GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex2D[i]);
			if (restoreSamplers) {
				bindSamplerSafe(i, prevSamplers[i]);
			}
		}
		if (hasExtraActiveUnit) {
			GL13.glActiveTexture(prevActiveTex);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevExtraTex2D);
			int extraUnitIdx = prevActiveTex - GL13.GL_TEXTURE0;
			if (restoreSamplers && extraUnitIdx >= 0) {
				bindSamplerSafe(extraUnitIdx, prevExtraSampler);
			}
		}
		GL13.glActiveTexture(prevActiveTex);

		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
		GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
		GL30.glBindVertexArray(prevVao);
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuffer);
		GL20.glUseProgram(prevProgram);

		GL11.glViewport(prevViewport[0], prevViewport[1], prevViewport[2], prevViewport[3]);

		setCap(GL11.GL_BLEND, prevBlend);
		setCap(GL11.GL_DEPTH_TEST, prevDepthTest);
		setCap(GL11.GL_STENCIL_TEST, prevStencilTest);
		setCap(GL11.GL_CULL_FACE, prevCullFace);
		setCap(GL11.GL_SCISSOR_TEST, prevScissor);
		if (trackFramebufferSrgb) {
			setCap(GL30.GL_FRAMEBUFFER_SRGB, prevFramebufferSrgb);
		}

		GL11.glDepthMask(prevDepthMask);
		GL11.glColorMask(prevColorMask[0], prevColorMask[1], prevColorMask[2], prevColorMask[3]);
		GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, prevUnpackAlignment);
		GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, prevPackAlignment);
	}

	private int queryBoundSamplerSafe() {
		if (!this.trackSamplers || !MobileGlCompat.canUseSamplerObjects()) {
			return 0;
		}
		try {
			return GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
		} catch (Throwable ignored) {
			MobileGlCompat.markSamplerObjectsBroken();
			return 0;
		}
	}

	private static void bindSamplerSafe(int unit, int samplerId) {
		if (!MobileGlCompat.canUseSamplerObjects()) {
			return;
		}
		try {
			GL33.glBindSampler(unit, samplerId);
		} catch (Throwable ignored) {
			MobileGlCompat.markSamplerObjectsBroken();
		}
	}

	private static void setCap(int cap, boolean enabled) {
		if (enabled) {
			GL11.glEnable(cap);
		} else {
			GL11.glDisable(cap);
		}
	}
}
