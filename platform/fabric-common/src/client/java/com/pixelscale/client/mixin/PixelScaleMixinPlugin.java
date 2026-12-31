package com.pixelscale.client.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Safely gates optional compatibility mixins (such as Sodium GUI hooks) when Sodium is absent.
 */
public final class PixelScaleMixinPlugin implements IMixinConfigPlugin {
	private static boolean classExists(String internalName) {
		ClassLoader cl = PixelScaleMixinPlugin.class.getClassLoader();
		return cl != null && cl.getResource(internalName + ".class") != null;
	}

	@Override
	public void onLoad(String mixinPackage) {
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		if (mixinClassName.endsWith("MixinSodiumOptionsGUI")) {
			return classExists("net/caffeinemc/mods/sodium/client/gui/SodiumOptionsGUI")
				|| classExists("me/jellysquid/mods/sodium/client/gui/SodiumOptionsGUI");
		}
		return true;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}
}
