package com.pixelscale.client.gl;

import org.lwjgl.opengl.GL20;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

public final class GlShaderProgram implements AutoCloseable {
	private final int programId;
	private final Map<String, Integer> uniformLocations = new HashMap<>();

	private GlShaderProgram(int programId) {
		this.programId = programId;
	}

	public static GlShaderProgram loadFromResources(String vertPath, String fragPath) {
		String vertSrc = readResource(vertPath);
		String fragSrc = readResource(fragPath);

		MobileGlCompat.Profile compat = MobileGlCompat.get();
		if (compat.preferGles300Shader()) {
			try {
				return compileAndLink(
					MobileGlCompat.translateToGles300(vertSrc, false),
					MobileGlCompat.translateToGles300(fragSrc, true),
					vertPath,
					fragPath
				);
			} catch (RuntimeException primaryErr) {
				return compileAndLink(vertSrc, fragSrc, vertPath, fragPath);
			}
		}
		try {
			return compileAndLink(vertSrc, fragSrc, vertPath, fragPath);
		} catch (RuntimeException desktopErr) {
			try {
				return compileAndLink(
					MobileGlCompat.translateToGles300(vertSrc, false),
					MobileGlCompat.translateToGles300(fragSrc, true),
					vertPath,
					fragPath
				);
			} catch (RuntimeException glesErr) {
				desktopErr.addSuppressed(glesErr);
				throw desktopErr;
			}
		}
	}

	private static GlShaderProgram compileAndLink(String vertSrc, String fragSrc, String vertPath, String fragPath) {
		int vertId = compileShader(GL20.GL_VERTEX_SHADER, vertSrc, vertPath);
		int fragId;
		try {
			fragId = compileShader(GL20.GL_FRAGMENT_SHADER, fragSrc, fragPath);
		} catch (RuntimeException e) {
			GL20.glDeleteShader(vertId);
			throw e;
		}

		int progId = GL20.glCreateProgram();
		GL20.glAttachShader(progId, vertId);
		GL20.glAttachShader(progId, fragId);
		GL20.glBindAttribLocation(progId, 0, "aPos");
		GL20.glLinkProgram(progId);

		int linked = GL20.glGetProgrami(progId, GL20.GL_LINK_STATUS);
		GL20.glDeleteShader(vertId);
		GL20.glDeleteShader(fragId);

		if (linked == 0) {
			String log = GL20.glGetProgramInfoLog(progId);
			GL20.glDeleteProgram(progId);
			throw new IllegalStateException("Failed to link PixelScale shader (" + vertPath + " + " + fragPath + "): " + log);
		}

		return new GlShaderProgram(progId);
	}

	private static int compileShader(int type, String source, String name) {
		int shader = GL20.glCreateShader(type);
		GL20.glShaderSource(shader, source);
		GL20.glCompileShader(shader);
		if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
			String log = GL20.glGetShaderInfoLog(shader);
			GL20.glDeleteShader(shader);
			throw new IllegalStateException("Failed to compile PixelScale shader " + name + ": " + log);
		}
		return shader;
	}

	private static String readResource(String path) {
		try (InputStream stream = GlShaderProgram.class.getResourceAsStream(path)) {
			if (stream == null) {
				throw new IllegalStateException("Missing PixelScale shader resource: " + path);
			}
			return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new IllegalStateException("Failed reading PixelScale shader resource: " + path, e);
		}
	}

	public void bind() {
		GL20.glUseProgram(programId);
	}

	public int getUniformLocation(String name) {
		return uniformLocations.computeIfAbsent(name, n -> GL20.glGetUniformLocation(programId, n));
	}

	public void setInt(String name, int value) {
		int loc = getUniformLocation(name);
		if (loc >= 0) {
			GL20.glUniform1i(loc, value);
		}
	}

	public void setFloat(String name, float value) {
		int loc = getUniformLocation(name);
		if (loc >= 0) {
			GL20.glUniform1f(loc, value);
		}
	}

	public void setVec2(String name, float x, float y) {
		int loc = getUniformLocation(name);
		if (loc >= 0) {
			GL20.glUniform2f(loc, x, y);
		}
	}

	public void setVec3(String name, float x, float y, float z) {
		int loc = getUniformLocation(name);
		if (loc >= 0) {
			GL20.glUniform3f(loc, x, y, z);
		}
	}

	public void setMat4(String name, float[] columnMajor16) {
		int loc = getUniformLocation(name);
		if (loc >= 0) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				FloatBuffer fb = stack.mallocFloat(16);
				fb.put(columnMajor16).flip();
				GL20.glUniformMatrix4fv(loc, false, fb);
			}
		}
	}

	@Override
	public void close() {
		GL20.glDeleteProgram(programId);
	}
}
