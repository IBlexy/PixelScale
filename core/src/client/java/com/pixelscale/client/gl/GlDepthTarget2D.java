package com.pixelscale.client.gl;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;

/**
 * Persistent OpenGL depth texture + FBO for snapshotting world depth right before
 * Minecraft clears main depth for 3D hand rendering. Dynamically matches the source
 * depth texture's internal format so {@code glBlitFramebuffer(GL_DEPTH_BUFFER_BIT)}
 * strictly satisfies OpenGL Core specs on AMD, Intel, and NVIDIA drivers.
 */
public final class GlDepthTarget2D implements AutoCloseable {
	private int width;
	private int height;
	private int internalFormat;
	private int fboId;
	private int textureId;

	public GlDepthTarget2D(int width, int height) {
		this(width, height, GL30.GL_DEPTH_COMPONENT32F);
	}

	public GlDepthTarget2D(int width, int height, int internalFormat) {
		allocate(Math.max(1, width), Math.max(1, height), normalizeDepthInternalFormat(internalFormat));
	}

	public static int normalizeDepthInternalFormat(int fmt) {
		return switch (fmt) {
			case GL30.GL_DEPTH_COMPONENT32F,
				GL14.GL_DEPTH_COMPONENT32,
				GL14.GL_DEPTH_COMPONENT24,
				GL14.GL_DEPTH_COMPONENT16,
				GL30.GL_DEPTH24_STENCIL8,
				GL30.GL_DEPTH32F_STENCIL8 -> fmt;
			case GL30.GL_DEPTH_STENCIL -> GL30.GL_DEPTH24_STENCIL8;
			case GL11.GL_DEPTH_COMPONENT -> GL14.GL_DEPTH_COMPONENT24;
			default -> GL30.GL_DEPTH_COMPONENT32F;
		};
	}

	public static boolean isDepthStencilFormat(int fmt) {
		return fmt == GL30.GL_DEPTH24_STENCIL8 || fmt == GL30.GL_DEPTH32F_STENCIL8;
	}

	private void allocate(int w, int h, int normInternalFmt) {
		this.width = w;
		this.height = h;
		this.internalFormat = normInternalFmt;

		int format;
		int type;
		int attachment;
		switch (normInternalFmt) {
			case GL30.GL_DEPTH24_STENCIL8 -> {
				format = GL30.GL_DEPTH_STENCIL;
				type = GL30.GL_UNSIGNED_INT_24_8;
				attachment = GL30.GL_DEPTH_STENCIL_ATTACHMENT;
			}
			case GL30.GL_DEPTH32F_STENCIL8 -> {
				format = GL30.GL_DEPTH_STENCIL;
				type = GL30.GL_FLOAT_32_UNSIGNED_INT_24_8_REV;
				attachment = GL30.GL_DEPTH_STENCIL_ATTACHMENT;
			}
			case GL14.GL_DEPTH_COMPONENT24, GL14.GL_DEPTH_COMPONENT32 -> {
				format = GL11.GL_DEPTH_COMPONENT;
				type = GL11.GL_UNSIGNED_INT;
				attachment = GL30.GL_DEPTH_ATTACHMENT;
			}
			case GL14.GL_DEPTH_COMPONENT16 -> {
				format = GL11.GL_DEPTH_COMPONENT;
				type = GL11.GL_UNSIGNED_SHORT;
				attachment = GL30.GL_DEPTH_ATTACHMENT;
			}
			default -> {
				format = GL11.GL_DEPTH_COMPONENT;
				type = GL11.GL_FLOAT;
				attachment = GL30.GL_DEPTH_ATTACHMENT;
			}
		}

		this.textureId = GL11.glGenTextures();
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
		GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, normInternalFmt, w, h, 0, format, type, (ByteBuffer) null);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_COMPARE_MODE, GL11.GL_NONE);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

		this.fboId = GL30.glGenFramebuffers();
		GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
		GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, attachment, GL11.GL_TEXTURE_2D, textureId, 0);
		if (!MobileGlCompat.get().glesOrMobileWrapper()) {
			GL11.glDrawBuffer(GL11.GL_NONE);
			GL11.glReadBuffer(GL11.GL_NONE);
		}
		int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
		if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
			throw new IllegalStateException("Incomplete PixelScale depth FBO (" + w + "x" + h + ", fmt=0x" + Integer.toHexString(normInternalFmt) + "): status=0x" + Integer.toHexString(status));
		}
		float prevClearDepth = GL11.glGetFloat(GL11.GL_DEPTH_CLEAR_VALUE);
		GL11.glDepthMask(true);
		GL11.glClearDepth(1.0);
		GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
		GL11.glClearDepth(prevClearDepth);
		GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
	}

	public void ensureSize(int newWidth, int newHeight) {
		ensureSizeAndFormat(newWidth, newHeight, this.internalFormat);
	}

	public void ensureSizeAndFormat(int newWidth, int newHeight, int srcInternalFormat) {
		int targetW = Math.max(1, newWidth);
		int targetH = Math.max(1, newHeight);
		int normFmt = normalizeDepthInternalFormat(srcInternalFormat);
		if (targetW == width && targetH == height && normFmt == internalFormat && fboId != 0 && textureId != 0) {
			return;
		}
		close();
		allocate(targetW, targetH, normFmt);
	}

	public void copyFromDepthFbo(int readFboId, int srcWidth, int srcHeight) {
		GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFboId);
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fboId);
		GL30.glBlitFramebuffer(
			0, 0, srcWidth, srcHeight,
			0, 0, width, height,
			GL11.GL_DEPTH_BUFFER_BIT,
			GL11.GL_NEAREST
		);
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

	public int getInternalFormat() {
		return internalFormat;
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
