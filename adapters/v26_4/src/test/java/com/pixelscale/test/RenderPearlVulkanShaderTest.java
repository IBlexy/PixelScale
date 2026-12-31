package com.pixelscale.test;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.DeviceLimits;
import com.mojang.renderpearl.api.device.DeviceType;
import com.mojang.renderpearl.api.device.HintsAndWorkarounds;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.frontend.shaders.PipelineValidator;
import com.mojang.renderpearl.frontend.shaders.SPIRVModule;
import com.pixelscale.client.render.RenderPearlShaderCompiler;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcReflectedResource;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderPearlVulkanShaderTest {
	private static final String[] CORE_FRAG_SHADERS = {
		"/assets/pixelscale/shaders/fsr_easu.frag",
		"/assets/pixelscale/shaders/fsr_temporal.frag",
		"/assets/pixelscale/shaders/xess_temporal.frag",
		"/assets/pixelscale/shaders/fsr_rcas.frag",
		"/assets/pixelscale/shaders/flow_downsample.frag",
		"/assets/pixelscale/shaders/flow_est.frag",
		"/assets/pixelscale/shaders/flow_smooth.frag",
		"/assets/pixelscale/shaders/flow_interpolate.frag",
		"/assets/pixelscale/shaders/hand_mask.frag",
		"/assets/pixelscale/shaders/motion_blur.frag"
	};

	@Test
	void allShadersTranslateCompileValidateAndReflectForRenderPearlVulkan() throws Exception {
		RenderPassLayout rgba8Layout = RenderPassLayout.simple("Test RGBA8", GpuFormat.RGBA8_UNORM);
		RenderPassLayout rgba16fLayout = RenderPassLayout.simple("Test RGBA16F", GpuFormat.RGBA16_FLOAT);
		DeviceInfo stubInfo = createStubDeviceInfo();

		List<RenderPearlShaderCompiler.TranslatedFragment> translated = new ArrayList<>();
		for (String path : CORE_FRAG_SHADERS) {
			translated.add(RenderPearlShaderCompiler.loadAndTranslateFragment(path));
		}
		translated.add(RenderPearlShaderCompiler.translateFragment330To450("pixelscale:blit", RenderPearlShaderCompiler.BLIT_FRAG_330));

		for (RenderPearlShaderCompiler.TranslatedFragment spec : translated) {
			assertTrue(spec.glsl450Source().startsWith("#version 450"), "Expected GLSL 450 for " + spec.name());
			assertFalse(spec.samplers().isEmpty(), "Expected at least 1 sampler in " + spec.name());

			ByteBuffer vertSpv = RenderPearlShaderCompiler.compileGlslToSpirv(
				spec.name() + ".vert", RenderPearlShaderCompiler.FULLSCREEN_VERT_450, ShaderType.VERTEX
			);
			ByteBuffer fragSpv = RenderPearlShaderCompiler.compileGlslToSpirv(
				spec.name(), spec.glsl450Source(), ShaderType.FRAGMENT
			);

			try (SPIRVModule vertMod = new SPIRVModule(spec.name() + ".vert", vertSpv, ShaderType.VERTEX, "main");
				 SPIRVModule fragMod = new SPIRVModule(spec.name(), fragSpv, ShaderType.FRAGMENT, "main")) {

				List<SpvModule.Reflection.Descriptor> descriptors = fragMod.reflect().descriptors();
				assertFalse(descriptors.isEmpty(), "Expected reflected descriptors in " + spec.name());

				List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms = new ArrayList<>();
				boolean sawUbo = false;
				int samplerCount = 0;
				for (SpvModule.Reflection.Descriptor d : descriptors) {
					assertEquals(0, d.descriptorSetIndex(), "Descriptor set must be 0 in " + spec.name());
					boolean isUbo = (d.binding() == 0 && d.resourceType() == 1);
					if (isUbo) {
						sawUbo = true;
						assertEquals("Params", d.name(), "UBO block name mismatch in " + spec.name());
					} else {
						samplerCount++;
					}
					uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(
						d.name(),
						0,
						d.binding(),
						isUbo ? UniformType.UNIFORM_BUFFER : UniformType.COMBINED_IMAGE_SAMPLER,
						null
					));
				}

				if (spec.uboSize() > 0) {
					assertTrue(sawUbo, "Expected reflected Params UBO for " + spec.name());
					assertEquals(0, spec.uboSize() % 16, "UBO size must be 16-byte aligned for " + spec.name());
					assertTrue(spec.uboSize() <= 1024, "UBO size exceeds scratch buffer for " + spec.name());
				}
				assertEquals(spec.samplers().size(), samplerCount, "Reflected sampler count mismatch for " + spec.name());
				for (RenderPearlShaderCompiler.SamplerSpec s : spec.samplers()) {
					boolean matched = descriptors.stream().anyMatch(
						d -> d.binding() == s.binding() && s.name().equals(d.name())
					);
					assertTrue(matched, "Missing reflected sampler " + s.name() + " at binding " + s.binding() + " in " + spec.name());
				}

				RenderPassLayout layout = (spec.name().contains("flow_est") || spec.name().contains("flow_smooth"))
					? rgba16fLayout
					: rgba8Layout;
				CompiledRenderPipeline.CreateInfo createInfo = new CompiledRenderPipeline.CreateInfo(
					"pixelscale:" + spec.name(),
					List.of(vertMod, fragMod),
					List.of(),
					List.of(),
					List.copyOf(uniforms),
					0,
					null,
					PolygonMode.FILL,
					false,
					List.of(ColorTargetState.DEFAULT),
					PrimitiveTopology.TRIANGLES,
					layout.subpass(0)
				);
				PipelineValidator.validatePipelineCreateInfo(stubInfo, createInfo);

				if (spec.uboSize() > 0) {
					assertSpirvUboLayoutMatchesSpec(spec, fragSpv);
				}
			}
		}
	}

	private static void assertSpirvUboLayoutMatchesSpec(RenderPearlShaderCompiler.TranslatedFragment spec, ByteBuffer fragSpv) {
		IntBuffer spvWords = fragSpv.asIntBuffer();
		long ctx = 0L;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer ptr = stack.callocPointer(1);
			assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_context_create(ptr));
			ctx = ptr.get(0);
			assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_context_parse_spirv(ctx, spvWords, spvWords.remaining(), ptr));
			long ir = ptr.get(0);
			assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_context_create_compiler(ctx, Spvc.SPVC_BACKEND_NONE, ir, Spvc.SPVC_CAPTURE_MODE_COPY, ptr));
			long compiler = ptr.get(0);
			assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_compiler_create_shader_resources(compiler, ptr));
			long resources = ptr.get(0);

			PointerBuffer listPtr = stack.callocPointer(1);
			PointerBuffer countPtr = stack.callocPointer(1);
			assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_resources_get_resource_list_for_type(resources, Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER, listPtr, countPtr));
			assertEquals(1L, countPtr.get(0), "Expected exactly 1 UBO in " + spec.name());

			SpvcReflectedResource ubo = SpvcReflectedResource.create(listPtr.get(0), 1).get(0);
			long baseType = Spvc.spvc_compiler_get_type_handle(compiler, ubo.base_type_id());
			assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_compiler_get_declared_struct_size(compiler, baseType, ptr));
			long spvStructSize = ptr.get(0);
			assertTrue(spvStructSize <= spec.uboSize(), "SPIR-V struct size " + spvStructSize + " > uboSize " + spec.uboSize() + " in " + spec.name());

			int memberCount = Spvc.spvc_type_get_num_member_types(baseType);
			IntBuffer offsetOut = stack.callocInt(1);
			for (int i = 0; i < memberCount; i++) {
				String memberName = Spvc.spvc_compiler_get_member_name(compiler, ubo.base_type_id(), i);
				if (memberName != null && memberName.startsWith("_ps_pad")) {
					continue;
				}
				assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_compiler_type_struct_member_offset(compiler, baseType, i, offsetOut));
				int actualOffset = offsetOut.get(0);
				RenderPearlShaderCompiler.UniformField expected = spec.uboFields().get(memberName);
				assertNotNull(expected, "Unexpected SPIR-V UBO member " + memberName + " in " + spec.name());
				assertEquals(expected.offset(), actualOffset,
					"SPIR-V UBO offset mismatch for " + memberName + " in " + spec.name());
				if ("mat4".equals(expected.glslType())) {
					IntBuffer strideOut = stack.callocInt(1);
					assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_compiler_type_struct_member_matrix_stride(compiler, baseType, i, strideOut));
					assertEquals(16, strideOut.get(0), "Expected mat4 stride 16 for " + memberName + " in " + spec.name());
				}
			}
			// Verify every spec field exists in SPIR-V
			for (Map.Entry<String, RenderPearlShaderCompiler.UniformField> entry : spec.uboFields().entrySet()) {
				boolean found = false;
				for (int i = 0; i < memberCount; i++) {
					if (entry.getKey().equals(Spvc.spvc_compiler_get_member_name(compiler, ubo.base_type_id(), i))) {
						found = true;
						break;
					}
				}
				assertTrue(found, "Missing SPIR-V member " + entry.getKey() + " in " + spec.name());
			}
		} finally {
			if (ctx != 0L) {
				Spvc.spvc_context_destroy(ctx);
			}
		}
	}

	@Test
	void std140OffsetsAreAlignedAndNonOverlapping() throws Exception {
		RenderPearlShaderCompiler.TranslatedFragment xess =
			RenderPearlShaderCompiler.loadAndTranslateFragment("/assets/pixelscale/shaders/xess_temporal.frag");
		assertNotNull(xess.uboFields().get("uCurrInvProj"));
		assertNotNull(xess.uboFields().get("uCameraDelta"));
		assertNotNull(xess.uboFields().get("uOutputSize"));
		assertNotNull(xess.uboFields().get("uReactiveStrength"));

		int prevEnd = 0;
		for (RenderPearlShaderCompiler.UniformField f : xess.uboFields().values()) {
			assertTrue(f.offset() >= prevEnd, "Overlapping std140 field " + f.name());
			int reqAlign = switch (f.glslType()) {
				case "mat4", "vec4", "vec3" -> 16;
				case "vec2" -> 8;
				default -> 4;
			};
			assertEquals(0, f.offset() % reqAlign, "Misaligned std140 field " + f.name());
			prevEnd = f.offset() + f.size();
		}
		assertTrue(prevEnd <= xess.uboSize());
	}

	private static DeviceInfo createStubDeviceInfo() {
		DeviceLimits limits = new DeviceLimits(16, 256, 16384, 1024L * 1024L * 1024L, 1024, 1024, 65536);
		DeviceFeatures features = new DeviceFeatures(false, false, false, false, false, false, false, false, false);
		HintsAndWorkarounds hints = new HintsAndWorkarounds(false, false, false, false);
		return new DeviceInfo(
			"Stub Vulkan GPU", "StubVendor", "1.0", true, "Vulkan", 1.0f,
			limits, features, Set.of(), hints, DeviceType.values()[0]
		);
	}
}
