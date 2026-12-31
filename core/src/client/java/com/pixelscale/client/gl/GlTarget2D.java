package com.pixelscale.client.gl;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;

/**
 * Lightweight persistent OpenGL color texture + FBO pair.
 */
public final class GlTarget2D implements AutoCloseable {
	private final int internalFormat;
	private final int format;
	private final int pixelType;
	private final int filter;

	private int width;
	private int height;
	private int fboId;
	private int textureId;

	public GlTarget2D(int width, int height, int internalFormat, int format, int pixelType, int filter) {
		this.internalFormat = internalFormat;
		this.format = format;
		this.pixelType = pixelType;
		this.filter = filter;
		allocate(Math.max(1, width), Math.max(1, height));
	}

	public static GlTarget2D createRgba8(int width, int height) {
		return new GlTarget2D(width, height, GL11.GL_RGBA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, GL11.GL_LINEAR);
	}

	public static GlTarget2D createRgba16f(int width, int height) {
		return new GlTarget2D(width, height, GL30.GL_RGBA16F, GL11.GL_RGBA, GL30.GL_HALF_FLOAT, GL11.GL_LINEAR);
	}

	private void allocate(int w, int h) {
		this.width = w;
		this.height = h;
		this.textureId = GL11.glGenTextures();
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
		GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat, w, h, 0, format, pixelType, (ByteBuffer) null);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, filter);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, filter);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

		this.fboId = GL30.glGenFramebuffers();
		GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
		GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, textureId, 0);
		int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
		if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
			throw new IllegalStateException("Incomplete PixelScale FBO (" + w + "x" + h + "): status=0x" + Integer.toHexString(status));
		}
		GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
	}

	public void ensureSize(int newWidth, int newHeight) {
		int targetW = Math.max(1, newWidth);
		int targetH = Math.max(1, newHeight);
		if (targetW == width && targetH == height && fboId != 0 && textureId != 0) {
			return;
		}
		close();
		allocate(targetW, targetH);
	}

	public void bindFramebuffer() {
		GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
		GL11.glViewport(0, 0, width, height);
	}

	public void copyFromFbo(int srcFboId, int srcWidth, int srcHeight) {
		GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, srcFboId);
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fboId);
		GL30.glBlitFramebuffer(
			0, 0, srcWidth, srcHeight,
			0, 0, width, height,
			GL11.GL_COLOR_BUFFER_BIT,
			(srcWidth == width && srcHeight == height) ? GL11.GL_NEAREST : GL11.GL_LINEAR
		);
	}

	public int getFboId() {
		return fboId;
	}

	public int getTextureId() {
		return textureId;
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	@Override
	public void close() {
		if (fboId != 0) {
			GL30.glDeleteFramebuffers(fboId);
			fboId = 0;
		}
		if (textureId != 0) {
			GL11.glDeleteTextures(textureId);
			textureId = 0;
		}
	}
}
