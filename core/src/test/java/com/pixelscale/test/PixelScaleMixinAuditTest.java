package com.pixelscale.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Automated ASM bytecode verifier that audits every Mixin class declared in
 * {@code pixelscale.client.mixins.json} against the actual compiled Minecraft classes
 * on the active loader's test classpath (Fabric, NeoForge, or Forge).
 */
class PixelScaleMixinAuditTest {
	private static final String MIXIN_DESC = "Lorg/spongepowered/asm/mixin/Mixin;";
	private static final String ACCESSOR_DESC = "Lorg/spongepowered/asm/mixin/gen/Accessor;";
	private static final String INJECT_DESC = "Lorg/spongepowered/asm/mixin/injection/Inject;";
	private static final String MODIFY_VAR_DESC = "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;";
	private static final String REDIRECT_DESC = "Lorg/spongepowered/asm/mixin/injection/Redirect;";

	@Test
	void allDeclaredMixinsMatchTargetMinecraftBytecode() throws Exception {
		JsonObject config;
		try (InputStream stream = PixelScaleMixinAuditTest.class.getResourceAsStream("/pixelscale.client.mixins.json")) {
			assertNotNull(stream, "Missing pixelscale.client.mixins.json on test classpath");
			config = JsonParser.parseString(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
		}

		String pkg = config.get("package").getAsString().replace('.', '/');
		JsonArray clientMixins = config.getAsJsonArray("client");
		assertNotNull(clientMixins, "pixelscale.client.mixins.json must contain a 'client' array");
		assertFalse(clientMixins.isEmpty(), "pixelscale.client.mixins.json 'client' array must not be empty");

		ClassLoader cl = PixelScaleMixinAuditTest.class.getClassLoader();
		boolean hasSodium = cl.getResource("net/caffeinemc/mods/sodium/client/gui/SodiumOptionsGUI.class") != null
			|| cl.getResource("me/jellysquid/mods/sodium/client/gui/SodiumOptionsGUI.class") != null;

		int verifiedTargets = 0;
		for (JsonElement elem : clientMixins) {
			String simpleOrRel = elem.getAsString().replace('.', '/');
			if (simpleOrRel.endsWith("MixinSodiumOptionsGUI") && !hasSodium) {
				continue;
			}
			String mixinInternal = pkg + "/" + simpleOrRel;
			ClassNode mixinNode = readClassNode(cl, mixinInternal);
			assertNotNull(mixinNode, "Missing compiled mixin class: " + mixinInternal);

			AnnotationNode mixinAnn = findAnnotation(mixinNode.visibleAnnotations, mixinNode.invisibleAnnotations, MIXIN_DESC);
			assertNotNull(mixinAnn, "Declared mixin missing @Mixin annotation: " + mixinInternal);

			List<String> targetInternals = extractMixinTargets(mixinAnn);
			assertFalse(targetInternals.isEmpty(), "@Mixin has no target classes on: " + mixinInternal);

			for (String targetInternal : targetInternals) {
				ClassNode targetNode = readClassNode(cl, targetInternal);
				assertNotNull(targetNode, "Missing @Mixin target class '" + targetInternal + "' for " + mixinInternal);
				verifyMixinAgainstTarget(cl, mixinNode, targetNode);
				verifiedTargets++;
			}
		}

		assertTrue(verifiedTargets >= 2, "Expected at least 2 verified mixin targets, found " + verifiedTargets);
		verifyEntityOutlineScalingHooks(cl, pkg);
	}

	private static void verifyEntityOutlineScalingHooks(ClassLoader cl, String pkg) throws Exception {
		ClassNode lrNode = readClassNode(cl, "net/minecraft/client/renderer/LevelRenderer");
		if (lrNode == null || lrNode.methods == null) {
			return;
		}
		boolean doEntityOutlineTakesExplicitWindowDims = false;
		for (MethodNode m : lrNode.methods) {
			if ("doEntityOutline".equals(m.name) && "()V".equals(m.desc)) {
				for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
					if (insn instanceof MethodInsnNode mi
						&& ("(IIZ)V".equals(mi.desc) || "(II)V".equals(mi.desc))
						&& (mi.name.contains("blit") || mi.name.startsWith("method_"))) {
						doEntityOutlineTakesExplicitWindowDims = true;
						break;
					}
				}
			}
		}
		if (doEntityOutlineTakesExplicitWindowDims) {
			ClassNode grMixin = readClassNode(cl, pkg + "/MixinGameRenderer");
			assertNotNull(grMixin, "MixinGameRenderer must exist");
			boolean hasOutlineRedirect = false;
			if (grMixin.methods != null) {
				for (MethodNode m : grMixin.methods) {
					AnnotationNode redir = findAnnotation(m.visibleAnnotations, m.invisibleAnnotations, REDIRECT_DESC);
					if (redir != null && "pixelscale$doEntityOutlineScaled".equals(m.name)) {
						hasOutlineRedirect = true;
						break;
					}
				}
			}
			assertTrue(
				hasOutlineRedirect,
				"MixinGameRenderer must redirect LevelRenderer.doEntityOutline() when doEntityOutline blits with explicit window dimensions"
			);
		}
	}

	private static void verifyMixinAgainstTarget(ClassLoader cl, ClassNode mixinNode, ClassNode targetNode) throws Exception {
		String ctx = mixinNode.name + " -> " + targetNode.name;
		if (mixinNode.methods == null) {
			return;
		}
		for (MethodNode method : mixinNode.methods) {
			AnnotationNode accessorAnn = findAnnotation(method.visibleAnnotations, method.invisibleAnnotations, ACCESSOR_DESC);
			if (accessorAnn != null) {
				String fieldName = getAnnotationValue(accessorAnn, "value", String.class);
				assertNotNull(fieldName, "@Accessor must declare explicit field name in " + ctx + "#" + method.name);
				assertTrue(
					hasFieldInHierarchy(cl, targetNode, fieldName),
					"@Accessor field '" + fieldName + "' not found on " + targetNode.name + " (" + ctx + ")"
				);
			}

			for (String hookDesc : List.of(INJECT_DESC, MODIFY_VAR_DESC, REDIRECT_DESC)) {
				AnnotationNode hookAnn = findAnnotation(method.visibleAnnotations, method.invisibleAnnotations, hookDesc);
				if (hookAnn == null) {
					continue;
				}
				List<String> targetMethodSpecs = getStringOrStringList(hookAnn, "method");
				assertFalse(targetMethodSpecs.isEmpty(), "Missing 'method' on " + ctx + "#" + method.name);

				List<AnnotationNode> atNodes = extractAtNodes(hookAnn);
				for (String methodSpec : targetMethodSpecs) {
					List<MethodNode> matchedMethods = findTargetMethods(targetNode, methodSpec);
					assertFalse(
						matchedMethods.isEmpty(),
						"Target method '" + methodSpec + "' not found in " + targetNode.name + " (" + ctx + "#" + method.name + ")"
					);

					for (AnnotationNode atNode : atNodes) {
						verifyAtTarget(atNode, matchedMethods, ctx + "#" + method.name + " in " + methodSpec);
					}

					if (MODIFY_VAR_DESC.equals(hookDesc)) {
						verifyModifyVariable(hookAnn, method, matchedMethods, ctx + "#" + method.name);
					}
				}
			}
		}
	}

	private static void verifyAtTarget(AnnotationNode atNode, List<MethodNode> targetMethods, String where) {
		String value = getAnnotationValue(atNode, "value", String.class);
		if (value == null) {
			return;
		}
		String insnTarget = getAnnotationValue(atNode, "target", String.class);
		if (insnTarget == null || insnTarget.isEmpty()) {
			return;
		}

		if ("INVOKE".equals(value) || "INVOKE_ASSIGN".equals(value)) {
			ParsedMember parsed = ParsedMember.parseMethod(insnTarget);
			assertNotNull(parsed, "Unparseable INVOKE target '" + insnTarget + "' at " + where);
			boolean found = false;
			for (MethodNode tm : targetMethods) {
				for (AbstractInsnNode insn = tm.instructions.getFirst(); insn != null; insn = insn.getNext()) {
					if (insn instanceof MethodInsnNode mi) {
						if (mi.owner.equals(parsed.owner)
							&& mi.name.equals(parsed.name)
							&& (parsed.desc == null || mi.desc.equals(parsed.desc))) {
							found = true;
							break;
						}
					}
				}
				if (found) break;
			}
			assertTrue(found, "Expected INVOKE instruction '" + insnTarget + "' not found at " + where);
		} else if ("FIELD".equals(value)) {
			ParsedMember parsed = ParsedMember.parseField(insnTarget);
			assertNotNull(parsed, "Unparseable FIELD target '" + insnTarget + "' at " + where);
			boolean found = false;
			for (MethodNode tm : targetMethods) {
				for (AbstractInsnNode insn = tm.instructions.getFirst(); insn != null; insn = insn.getNext()) {
					if (insn instanceof FieldInsnNode fi) {
						if (fi.owner.equals(parsed.owner)
							&& fi.name.equals(parsed.name)
							&& (parsed.desc == null || fi.desc.equals(parsed.desc))) {
							found = true;
							break;
						}
					}
				}
				if (found) break;
			}
			assertTrue(found, "Expected FIELD instruction '" + insnTarget + "' not found at " + where);
		}
	}

	private static void verifyModifyVariable(AnnotationNode hookAnn, MethodNode mixinMethod, List<MethodNode> targetMethods, String where) {
		Integer ordinal = getAnnotationValue(hookAnn, "ordinal", Integer.class);
		if (ordinal == null || ordinal < 0) {
			return;
		}
		Boolean argsOnlyObj = getAnnotationValue(hookAnn, "argsOnly", Boolean.class);
		boolean argsOnly = Boolean.TRUE.equals(argsOnlyObj);

		Type[] argTypes = Type.getArgumentTypes(mixinMethod.desc);
		assertTrue(argTypes.length >= 1, "@ModifyVariable must accept modified variable as first param at " + where);
		String expectedDesc = argTypes[0].getDescriptor();

		for (MethodNode tm : targetMethods) {
			if (argsOnly) {
				Type[] targetArgs = Type.getArgumentTypes(tm.desc);
				int count = 0;
				for (Type t : targetArgs) {
					if (t.getDescriptor().equals(expectedDesc)) {
						count++;
					}
				}
				assertTrue(
					ordinal < count,
					"@ModifyVariable(argsOnly=true, ordinal=" + ordinal + ") out of bounds (" + count + " matching args) at " + where
				);
			} else if (tm.localVariables != null && !tm.localVariables.isEmpty()) {
				// Count distinct local slots with matching descriptor up to ordinal
				Set<Integer> matchingSlots = new HashSet<>();
				int paramCursor = ((tm.access & Opcodes.ACC_STATIC) != 0) ? 0 : 1;
				for (Type pt : Type.getArgumentTypes(tm.desc)) {
					if (pt.getDescriptor().equals(expectedDesc)) {
						matchingSlots.add(paramCursor);
					}
					paramCursor += pt.getSize();
				}
				for (LocalVariableNode lv : tm.localVariables) {
					if (lv.desc != null && lv.desc.equals(expectedDesc)) {
						matchingSlots.add(lv.index);
					}
				}
				assertTrue(
					ordinal < matchingSlots.size(),
					"@ModifyVariable(ordinal=" + ordinal + ") exceeds local slots of type " + expectedDesc
						+ " (found " + matchingSlots.size() + ") in " + tm.name + tm.desc + " at " + where
				);
			} else {
				// LVT absent fallback: verify at least (ordinal + 1) distinct local slots accessed
				Set<Integer> accessedSlots = new HashSet<>();
				int paramCursor = ((tm.access & Opcodes.ACC_STATIC) != 0) ? 0 : 1;
				for (Type pt : Type.getArgumentTypes(tm.desc)) {
					if (pt.getDescriptor().equals(expectedDesc)) {
						accessedSlots.add(paramCursor);
					}
					paramCursor += pt.getSize();
				}
				for (AbstractInsnNode insn = tm.instructions.getFirst(); insn != null; insn = insn.getNext()) {
					if (insn instanceof VarInsnNode vi) {
						accessedSlots.add(vi.var);
					}
				}
				assertTrue(ordinal < accessedSlots.size(), "@ModifyVariable fallback local slot check failed at " + where);
			}
		}
	}

	private static boolean hasFieldInHierarchy(ClassLoader cl, ClassNode node, String fieldName) throws Exception {
		ClassNode cur = node;
		while (cur != null) {
			if (cur.fields != null) {
				for (FieldNode f : cur.fields) {
					if (f.name.equals(fieldName)) {
						return true;
					}
				}
			}
			if (cur.superName == null || "java/lang/Object".equals(cur.superName)) {
				break;
			}
			cur = readClassNode(cl, cur.superName);
		}
		return false;
	}

	private static List<MethodNode> findTargetMethods(ClassNode targetNode, String methodSpec) {
		List<MethodNode> matches = new ArrayList<>();
		if (targetNode.methods == null) {
			return matches;
		}
		int parenIdx = methodSpec.indexOf('(');
		String expectedName = (parenIdx >= 0) ? methodSpec.substring(0, parenIdx) : methodSpec;
		String expectedDesc = (parenIdx >= 0) ? methodSpec.substring(parenIdx) : null;
		for (MethodNode m : targetNode.methods) {
			if (m.name.equals(expectedName) && (expectedDesc == null || m.desc.equals(expectedDesc))) {
				matches.add(m);
			}
		}
		return matches;
	}

	private static List<String> extractMixinTargets(AnnotationNode mixinAnn) {
		List<String> targets = new ArrayList<>();
		Map<String, Object> map = toMap(mixinAnn);
		Object val = map.get("value");
		if (val instanceof List<?> list) {
			for (Object o : list) {
				if (o instanceof Type t) {
					targets.add(t.getInternalName());
				}
			}
		} else if (val instanceof Type t) {
			targets.add(t.getInternalName());
		}
		Object targetStrs = map.get("targets");
		if (targetStrs instanceof List<?> list) {
			for (Object o : list) {
				if (o instanceof String s) {
					targets.add(s.replace('.', '/'));
				}
			}
		} else if (targetStrs instanceof String s) {
			targets.add(s.replace('.', '/'));
		}
		return targets;
	}

	private static List<AnnotationNode> extractAtNodes(AnnotationNode hookAnn) {
		List<AnnotationNode> out = new ArrayList<>();
		Object atVal = toMap(hookAnn).get("at");
		if (atVal instanceof AnnotationNode an) {
			out.add(an);
		} else if (atVal instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof AnnotationNode an) {
					out.add(an);
				}
			}
		}
		return out;
	}

	private static List<String> getStringOrStringList(AnnotationNode ann, String key) {
		List<String> out = new ArrayList<>();
		Object val = toMap(ann).get(key);
		if (val instanceof String s) {
			out.add(s);
		} else if (val instanceof List<?> list) {
			for (Object o : list) {
				if (o instanceof String s) {
					out.add(s);
				}
			}
		}
		return out;
	}

	private static <T> T getAnnotationValue(AnnotationNode ann, String key, Class<T> type) {
		Object val = toMap(ann).get(key);
		if (type.isInstance(val)) {
			return type.cast(val);
		}
		return null;
	}

	private static Map<String, Object> toMap(AnnotationNode ann) {
		Map<String, Object> map = new HashMap<>();
		if (ann.values == null) {
			return map;
		}
		for (int i = 0; i + 1 < ann.values.size(); i += 2) {
			map.put(String.valueOf(ann.values.get(i)), ann.values.get(i + 1));
		}
		return map;
	}

	private static AnnotationNode findAnnotation(List<AnnotationNode> visible, List<AnnotationNode> invisible, String desc) {
		if (visible != null) {
			for (AnnotationNode an : visible) {
				if (desc.equals(an.desc)) {
					return an;
				}
			}
		}
		if (invisible != null) {
			for (AnnotationNode an : invisible) {
				if (desc.equals(an.desc)) {
					return an;
				}
			}
		}
		return null;
	}

	private static ClassNode readClassNode(ClassLoader cl, String internalName) throws Exception {
		try (InputStream is = cl.getResourceAsStream(internalName + ".class")) {
			if (is == null) {
				return null;
			}
			ClassReader reader = new ClassReader(is);
			ClassNode node = new ClassNode();
			reader.accept(node, 0);
			return node;
		}
	}

	private record ParsedMember(String owner, String name, String desc) {
		static ParsedMember parseMethod(String raw) {
			int semi = raw.indexOf(';');
			if (semi <= 1 || !raw.startsWith("L")) {
				return null;
			}
			String owner = raw.substring(1, semi);
			String rest = raw.substring(semi + 1);
			int paren = rest.indexOf('(');
			if (paren < 0) {
				return new ParsedMember(owner, rest, null);
			}
			return new ParsedMember(owner, rest.substring(0, paren), rest.substring(paren));
		}

		static ParsedMember parseField(String raw) {
			int semi = raw.indexOf(';');
			if (semi <= 1 || !raw.startsWith("L")) {
				return null;
			}
			String owner = raw.substring(1, semi);
			String rest = raw.substring(semi + 1);
			int colon = rest.indexOf(':');
			if (colon < 0) {
				return new ParsedMember(owner, rest, null);
			}
			return new ParsedMember(owner, rest.substring(0, colon), rest.substring(colon + 1));
		}
	}

	@Test
	void pixelScaleScreenSyncsInPlaceWithoutRebuildWidgets() throws Exception {
		ClassLoader cl = PixelScaleMixinAuditTest.class.getClassLoader();
		ClassNode screen = readClassNode(cl, "com/pixelscale/client/gui/PixelScaleScreen");
		assertNotNull(screen, "PixelScaleScreen must exist on test classpath");

		final ClassNode impl;
		if ("com/pixelscale/client/gui/AbstractLegacyPixelScaleScreen".equals(screen.superName)) {
			ClassNode legacy = readClassNode(cl, screen.superName);
			assertNotNull(legacy, "AbstractLegacyPixelScaleScreen must exist on test classpath");
			impl = legacy;
		} else {
			impl = screen;
		}

		boolean hasSyncMethod = false;
		for (MethodNode mn : impl.methods) {
			if ("syncWidgetsFromConfig".equals(mn.name) && "()V".equals(mn.desc)) {
				hasSyncMethod = true;
			}
			for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
				if (insn instanceof MethodInsnNode min) {
					assertFalse(
						"rebuildWidgets".equals(min.name) || "m_169413_".equals(min.name) || "method_37063".equals(min.name),
						() -> impl.name + "." + mn.name + " must not call rebuildWidgets() (duplicates OptionsSubScreen list); found call to " + min.owner + "." + min.name
					);
				}
			}
		}
		assertTrue(hasSyncMethod, impl.name + " must define syncWidgetsFromConfig()V for in-place preset updates");
	}
}