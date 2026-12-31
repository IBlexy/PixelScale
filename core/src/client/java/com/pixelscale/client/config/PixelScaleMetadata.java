package com.pixelscale.client.config;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.Properties;

/**
 * Resolves the PixelScale mod version dynamically from the active modloader metadata
 * (Fabric, NeoForge, or Forge) with a build-expanded resource fallback.
 */
public final class PixelScaleMetadata {
	private static volatile String cachedVersion;
	private static volatile String cachedMcVersion;
	private static volatile String cachedLoader;

	private PixelScaleMetadata() {
	}

	public static String getVersion() {
		String v = cachedVersion;
		if (v != null) {
			return v;
		}
		v = resolveFromLoader();
		if (v == null || v.isBlank()) {
			v = resolveFromResource("version");
		}
		if (v == null || v.isBlank() || v.contains("${")) {
			v = "1.4.2";
		}
		cachedVersion = v;
		return v;
	}

	public static String getMinecraftVersion() {
		String v = cachedMcVersion;
		if (v != null) {
			return v;
		}
		v = getInstalledModVersion("minecraft");
		if (v == null || v.isBlank()) {
			v = resolveFromResource("mc_version");
		}
		if (v == null || v.isBlank() || v.contains("${")) {
			v = "unknown";
		}
		cachedMcVersion = v;
		return v;
	}

	public static String getLoaderName() {
		String l = cachedLoader;
		if (l != null) {
			return l;
		}
		if (classExists("net.fabricmc.loader.api.FabricLoader")) {
			l = "Fabric";
		} else if (classExists("net.neoforged.fml.ModList")) {
			l = "NeoForge";
		} else if (classExists("net.minecraftforge.fml.ModList")) {
			l = "Forge";
		} else {
			l = "Unknown";
		}
		cachedLoader = l;
		return l;
	}

	public static boolean isModLoaded(String modId) {
		return getInstalledModVersion(modId) != null;
	}

	public static String getFirstInstalledModVersion(String... modIds) {
		if (modIds == null) {
			return null;
		}
		for (String id : modIds) {
			String ver = getInstalledModVersion(id);
			if (ver != null && !ver.isBlank()) {
				return id + " " + ver;
			}
		}
		return null;
	}

	public static String getInstalledModVersion(String modId) {
		if (modId == null || modId.isBlank()) {
			return null;
		}
		try {
			Class<?> cls = Class.forName("net.fabricmc.loader.api.FabricLoader");
			Object inst = cls.getMethod("getInstance").invoke(null);
			Object opt = cls.getMethod("getModContainer", String.class).invoke(inst, modId);
			if (opt instanceof Optional<?> o && o.isPresent()) {
				Object container = o.get();
				Object meta = container.getClass().getMethod("getMetadata").invoke(container);
				Object ver = meta.getClass().getMethod("getVersion").invoke(meta);
				Object str = ver.getClass().getMethod("getFriendlyString").invoke(ver);
				if (str instanceof String s && !s.isBlank()) {
					return s;
				}
			}
		} catch (Throwable ignored) {
		}
		for (String modListClass : new String[] {
			"net.neoforged.fml.ModList",
			"net.minecraftforge.fml.ModList"
		}) {
			try {
				Class<?> cls = Class.forName(modListClass);
				Object inst = cls.getMethod("get").invoke(null);
				if (inst == null) {
					continue;
				}
				Method getContainer = cls.getMethod("getModContainerById", String.class);
				Object opt = getContainer.invoke(inst, modId);
				if (opt instanceof Optional<?> o && o.isPresent()) {
					Object container = o.get();
					Object info = container.getClass().getMethod("getModInfo").invoke(container);
					Object ver = info.getClass().getMethod("getVersion").invoke(info);
					if (ver != null && !ver.toString().isBlank()) {
						return ver.toString();
					}
				}
			} catch (Throwable ignored) {
			}
		}
		return null;
	}

	private static boolean classExists(String name) {
		try {
			Class.forName(name, false, PixelScaleMetadata.class.getClassLoader());
			return true;
		} catch (Throwable ignored) {
			return false;
		}
	}

	private static String resolveFromLoader() {
		// FabricLoader
		try {
			Class<?> cls = Class.forName("net.fabricmc.loader.api.FabricLoader");
			Object inst = cls.getMethod("getInstance").invoke(null);
			Object opt = cls.getMethod("getModContainer", String.class).invoke(inst, "pixelscale");
			if (opt instanceof Optional<?> o && o.isPresent()) {
				Object container = o.get();
				Object meta = container.getClass().getMethod("getMetadata").invoke(container);
				Object ver = meta.getClass().getMethod("getVersion").invoke(meta);
				Object str = ver.getClass().getMethod("getFriendlyString").invoke(ver);
				if (str instanceof String s && !s.isBlank()) {
					return s;
				}
			}
		} catch (Throwable ignored) {
		}
		// NeoForge / Forge ModList
		for (String modListClass : new String[] {
			"net.neoforged.fml.ModList",
			"net.minecraftforge.fml.ModList"
		}) {
			try {
				Class<?> cls = Class.forName(modListClass);
				Object inst = cls.getMethod("get").invoke(null);
				if (inst == null) {
					continue;
				}
				Method getContainer = cls.getMethod("getModContainerById", String.class);
				Object opt = getContainer.invoke(inst, "pixelscale");
				if (opt instanceof Optional<?> o && o.isPresent()) {
					Object container = o.get();
					Object info = container.getClass().getMethod("getModInfo").invoke(container);
					Object ver = info.getClass().getMethod("getVersion").invoke(info);
					if (ver != null && !ver.toString().isBlank()) {
						return ver.toString();
					}
				}
			} catch (Throwable ignored) {
			}
		}
		return null;
	}

	private static String resolveFromResource(String key) {
		try (InputStream is = PixelScaleMetadata.class.getResourceAsStream("/pixelscale-meta.properties")) {
			if (is != null) {
				Properties props = new Properties();
				props.load(is);
				return props.getProperty(key);
			}
		} catch (Throwable ignored) {
		}
		return null;
	}
}
