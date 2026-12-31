package com.pixelscale.client.render;

import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.frontend.shaders.PipelineValidator;
import com.mojang.renderpearl.util.ShaderCompileException;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Translates PixelScale's single-source GLSL 330 fragment shaders into Vulkan-compatible GLSL 450
 * (with explicit descriptor set 0 bindings and a std140 {@code Params} uniform block) and compiles
 * them to validated SPIR-V bytecode via LWJGL {@link Shaderc}.
 */
public final class RenderPearlShaderCompiler {
	private static final Pattern VERSION_LINE = Pattern.compile("^\\s*#version\\s+.*$");
	private static final Pattern UNIFORM_LINE = Pattern.compile(
		"^\\s*uniform\\s+(sampler2D|mat4|vec4|vec3|vec2|float|int)\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*;.*$"
	);
	private static final Pattern IN_TEXCOORD = Pattern.compile("^\\s*in\\s+vec2\\s+vTexCoord\\s*;.*$");
	private static final Pattern OUT_FRAGCOLOR = Pattern.compile("^\\s*out\\s+vec4\\s+fragColor\\s*;.*$");

	public static final String FULLSCREEN_VERT_450 = """
		#version 450

		layout(location = 0) out vec2 vTexCoord;

		void main() {
			float x = -1.0 + float((gl_VertexIndex & 1) << 2);
			float y = -1.0 + float((gl_VertexIndex & 2) << 1);
			vTexCoord = vec2(x, y) * 0.5 + 0.5;
			gl_Position = vec4(x, y, 0.0, 1.0);
		}
		""";

	public static final String BLIT_FRAG_330 = """
		#version 330 core

		uniform sampler2D uInputTex;

		in vec2 vTexCoord;
		out vec4 fragColor;

		void main() {
			fragColor = vec4(texture(uInputTex, vTexCoord).rgb, 1.0);
		}
		""";

	public record SamplerSpec(String name, int binding) {
	}

	public record UniformField(String name, String glslType, int offset, int size) {
	}

	public record TranslatedFragment(
		String name,
		String glsl450Source,
		List<SamplerSpec> samplers,
		Map<String, UniformField> uboFields,
		int uboSize
	) {
	}

	private RenderPearlShaderCompiler() {
	}

	public static TranslatedFragment loadAndTranslateFragment(String resourcePath) throws IOException {
		String source;
		try (InputStream in = RenderPearlShaderCompiler.class.getResourceAsStream(resourcePath)) {
			if (in == null) {
				throw new IOException("Missing PixelScale shader resource: " + resourcePath);
			}
			source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		return translateFragment330To450(resourcePath, source);
	}

	public static TranslatedFragment translateFragment330To450(String name, String glsl330Source) {
		List<SamplerSpec> samplers = new ArrayList<>();
		List<RawUniform> rawUniforms = new ArrayList<>();
		StringBuilder body = new StringBuilder(glsl330Source.length() + 256);

		String[] lines = glsl330Source.replace("\r\n", "\n").split("\n", -1);
		int nextSamplerBinding = 1;
		for (int i = 0; i < lines.length; i++) {
			String line = lines[i];
			if (VERSION_LINE.matcher(line).matches()) {
				continue;
			}
			Matcher um = UNIFORM_LINE.matcher(line);
			if (um.matches()) {
				String type = um.group(1);
				String uName = um.group(2);
				if ("sampler2D".equals(type)) {
					samplers.add(new SamplerSpec(uName, nextSamplerBinding++));
				} else {
					rawUniforms.add(new RawUniform(type, uName, rawUniforms.size()));
				}
				continue;
			}
			if (IN_TEXCOORD.matcher(line).matches()) {
				body.append("layout(location = 0) in vec2 vTexCoord;\n");
				continue;
			}
			if (OUT_FRAGCOLOR.matcher(line).matches()) {
				body.append("layout(location = 0) out vec4 fragColor;\n");
				continue;
			}
			body.append(line).append('\n');
		}

		// Sort by descending std140 base alignment so padding is minimal and deterministic
		rawUniforms.sort(Comparator.comparingInt((RawUniform u) -> std140Align(u.type)).reversed()
			.thenComparingInt(u -> u.order));

		StringBuilder header = new StringBuilder(512);
		header.append("#version 450\n\n");

		Map<String, UniformField> fieldMap = new LinkedHashMap<>();
		int offset = 0;
		if (!rawUniforms.isEmpty()) {
			header.append("layout(std140, set = 0, binding = 0) uniform Params {\n");
			int padIdx = 0;
			for (RawUniform u : rawUniforms) {
				int align = std140Align(u.type);
				int size = std140Size(u.type);
				offset = alignUp(offset, align);
				fieldMap.put(u.name, new UniformField(u.name, u.type, offset, size));
				header.append('\t').append(u.type).append(' ').append(u.name).append(";\n");
				offset += size;
				// Pad vec3 explicitly to 16 bytes so no driver disagrees about tail scalar packing
				if ("vec3".equals(u.type)) {
					header.append("\tfloat _ps_pad").append(padIdx++).append(";\n");
					offset += 4;
				}
			}
			header.append("};\n\n");
		}
		int uboSize = rawUniforms.isEmpty() ? 0 : alignUp(offset, 16);

		for (SamplerSpec s : samplers) {
			header.append("layout(set = 0, binding = ").append(s.binding)
				.append(") uniform sampler2D ").append(s.name).append(";\n");
		}
		header.append('\n');
		header.append(body);

		return new TranslatedFragment(
			name,
			header.toString(),
			Collections.unmodifiableList(samplers),
			Collections.unmodifiableMap(fieldMap),
			uboSize
		);
	}

	/**
	 * Compiles Vulkan GLSL 450 source to SPIR-V allocated with {@link MemoryUtil#memAlloc(int)}
	 * (matching {@code SPIRVModule.close()}'s {@code MemoryUtil.memFree} ownership contract) and runs
	 * RenderPearl's {@link PipelineValidator#validateSPIRV}.
	 */
	public static ByteBuffer compileGlslToSpirv(String name, String glsl450Source, ShaderType shaderType) throws ShaderCompileException {
		int kind = (shaderType == ShaderType.FRAGMENT)
			? Shaderc.shaderc_glsl_fragment_shader
			: Shaderc.shaderc_glsl_vertex_shader;

		long compiler = Shaderc.shaderc_compiler_initialize();
		if (compiler == 0L) {
			throw new ShaderCompileException("Failed to initialize shaderc compiler for " + name);
		}
		long options = Shaderc.shaderc_compile_options_initialize();
		if (options == 0L) {
			Shaderc.shaderc_compiler_release(compiler);
			throw new ShaderCompileException("Failed to initialize shaderc compile options for " + name);
		}

		ByteBuffer sourceBuf = MemoryUtil.memUTF8(glsl450Source, false);
		ByteBuffer nameBuf = MemoryUtil.memUTF8(name);
		ByteBuffer entryBuf = MemoryUtil.memUTF8("main");
		long result = 0L;
		try {
			Shaderc.shaderc_compile_options_set_target_env(
				options,
				Shaderc.shaderc_target_env_vulkan,
				Shaderc.shaderc_env_version_vulkan_1_2
			);
			Shaderc.shaderc_compile_options_set_preserve_bindings(options, true);
			Shaderc.shaderc_compile_options_set_generate_debug_info(options);
			Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_performance);

			result = Shaderc.shaderc_compile_into_spv(compiler, sourceBuf, kind, nameBuf, entryBuf, options);
			if (result == 0L) {
				throw new ShaderCompileException("shaderc returned null result for " + name);
			}
			int status = Shaderc.shaderc_result_get_compilation_status(result);
			if (status != Shaderc.shaderc_compilation_status_success) {
				String err = Shaderc.shaderc_result_get_error_message(result);
				throw new ShaderCompileException("shaderc failed for " + name + " (status " + status + "): " + err);
			}
			ByteBuffer spirv = Shaderc.shaderc_result_get_bytes(result);
			if (spirv == null || spirv.remaining() == 0) {
				throw new ShaderCompileException("shaderc produced empty SPIR-V for " + name);
			}
			ByteBuffer copy = MemoryUtil.memAlloc(spirv.remaining());
			MemoryUtil.memCopy(spirv, copy);
			copy.position(0);
			copy.limit(spirv.remaining());
			try {
				PipelineValidator.validateSPIRV(name, copy, shaderType);
			} catch (ShaderCompileException e) {
				MemoryUtil.memFree(copy);
				throw e;
			}
			copy.position(0);
			return copy;
		} finally {
			if (result != 0L) {
				Shaderc.shaderc_result_release(result);
			}
			Shaderc.shaderc_compile_options_release(options);
			Shaderc.shaderc_compiler_release(compiler);
			MemoryUtil.memFree(entryBuf);
			MemoryUtil.memFree(nameBuf);
			MemoryUtil.memFree(sourceBuf);
		}
	}

	public static final class UboScratch {
		private final ByteBuffer buffer = ByteBuffer.allocateDirect(1024).order(ByteOrder.nativeOrder());
		private final float[] matTmp = new float[16];
		private Map<String, UniformField> fields = Map.of();
		private int activeSize;

		public void begin(TranslatedFragment spec) {
			this.fields = spec.uboFields();
			this.activeSize = spec.uboSize();
			buffer.clear();
			for (int i = 0; i < activeSize; i++) {
				buffer.put(i, (byte) 0);
			}
		}

		public void setInt(String name, int value) {
			UniformField f = fields.get(name);
			if (f != null) {
				buffer.putInt(f.offset(), value);
			}
		}

		public void setFloat(String name, float value) {
			UniformField f = fields.get(name);
			if (f != null) {
				buffer.putFloat(f.offset(), value);
			}
		}

		public void setVec2(String name, float x, float y) {
			UniformField f = fields.get(name);
			if (f != null) {
				int off = f.offset();
				buffer.putFloat(off, x);
				buffer.putFloat(off + 4, y);
			}
		}

		public void setVec3(String name, float x, float y, float z) {
			UniformField f = fields.get(name);
			if (f != null) {
				int off = f.offset();
				buffer.putFloat(off, x);
				buffer.putFloat(off + 4, y);
				buffer.putFloat(off + 8, z);
			}
		}

		public void setMat4(String name, Matrix4f m) {
			UniformField f = fields.get(name);
			if (f != null && m != null) {
				m.get(matTmp);
				int off = f.offset();
				for (int i = 0; i < 16; i++) {
					buffer.putFloat(off + i * 4, matTmp[i]);
				}
			}
		}

		public ByteBuffer sliceForUpload() {
			buffer.position(0);
			buffer.limit(activeSize);
			return buffer;
		}
	}

	private static int std140Align(String glslType) {
		return switch (glslType) {
			case "mat4", "vec4", "vec3" -> 16;
			case "vec2" -> 8;
			default -> 4;
		};
	}

	private static int std140Size(String glslType) {
		return switch (glslType) {
			case "mat4" -> 64;
			case "vec4" -> 16;
			case "vec3" -> 12;
			case "vec2" -> 8;
			default -> 4;
		};
	}

	private static int alignUp(int value, int align) {
		return (value + align - 1) & ~(align - 1);
	}

	private record RawUniform(String type, String name, int order) {
	}
}
