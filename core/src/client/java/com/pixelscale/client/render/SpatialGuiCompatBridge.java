package com.pixelscale.client.render;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;

/**
 * Reflection/MethodHandle bridge for the Spatial GUI mod ({@code org.tastytrash.spatialGUI}).
 *
 * <p>Spatial GUI renders inventories/containers as 3D world-space quads with deferred unblurred
 * player entities ({@code deferredPlayerRenderState} cleared each frame), world-depth occlusion,
 * camera parallax/close transitions, and captured {@code renderLevel} projection matrices. When a
 * Spatial GUI 3D screen or its close transition is active in the world, PixelScale temporarily
 * yields to native {@code PASSTHROUGH} rendering so {@code renderLevel} executes every frame with
 * native depth and unjittered matrices, preventing screen/player strobe flickering and double-tinting,
 * then resumes Frame Generation and upscaling immediately once the screen finishes closing.
 */
public final class SpatialGuiCompatBridge {
	private static final boolean SPATIAL_GUI_LOADED;
	private static final MethodHandle IS_SCREEN_IN_WORLD;
	private static final MethodHandle IS_ACTIVE;
	private static final MethodHandle IS_CLOSING_SCREEN;
	private static final MethodHandle GET_CURRENT_SCREEN;
	private static final MethodHandle CLIENT_IS_ENABLED;

	private static volatile BooleanSupplier testOverride;

	static {
		MethodHandle isScreenInWorld = null;
		MethodHandle isActive = null;
		MethodHandle isClosingScreen = null;
		MethodHandle getCurrentScreen = null;
		MethodHandle clientIsEnabled = null;
		boolean loaded = false;

		try {
			Class<?> apiClass = Class.forName("org.tastytrash.spatialGUI.api.SpatialGUIAPI");
			MethodHandles.Lookup lookup = MethodHandles.publicLookup();
			loaded = true;

			isScreenInWorld = unreflectBooleanStatic(lookup, apiClass, "isScreenInWorld");
			isActive = unreflectBooleanStatic(lookup, apiClass, "isActive");
			isClosingScreen = unreflectBooleanStatic(lookup, apiClass, "isClosingScreen");
			try {
				Method m = apiClass.getMethod("getCurrentScreen");
				getCurrentScreen = lookup.unreflect(m).asType(MethodType.methodType(Object.class));
			} catch (Throwable ignored) {
			}
		} catch (Throwable ignored) {
		}

		if (loaded) {
			try {
				Class<?> clientClass = Class.forName("org.tastytrash.spatialGUI.client.SpatialGUIClient");
				clientIsEnabled = unreflectBooleanStatic(MethodHandles.publicLookup(), clientClass, "isEnabled");
			} catch (Throwable ignored) {
			}
		}

		SPATIAL_GUI_LOADED = loaded;
		IS_SCREEN_IN_WORLD = isScreenInWorld;
		IS_ACTIVE = isActive;
		IS_CLOSING_SCREEN = isClosingScreen;
		GET_CURRENT_SCREEN = getCurrentScreen;
		CLIENT_IS_ENABLED = clientIsEnabled;
	}

	private SpatialGuiCompatBridge() {
	}

	private static MethodHandle unreflectBooleanStatic(MethodHandles.Lookup lookup, Class<?> owner, String name) {
		try {
			Method m = owner.getMethod(name);
			if (m.getReturnType() == boolean.class) {
				return lookup.unreflect(m);
			}
		} catch (Throwable ignored) {
		}
		return null;
	}

	public static boolean isSpatialGuiLoaded() {
		return SPATIAL_GUI_LOADED;
	}

	/**
	 * Returns {@code true} while Spatial GUI is actively rendering a 3D screen in the world or
	 * playing its close camera/fade transition (including the pre-{@code updateFrame()} window at
	 * Mixin {@code order = 500} when {@code hookedScreen} is still bound).
	 */
	public static boolean isScreenInWorld() {
		BooleanSupplier override = testOverride;
		if (override != null) {
			return override.getAsBoolean();
		}
		if (!SPATIAL_GUI_LOADED) {
			return false;
		}
		try {
			if (IS_SCREEN_IN_WORLD != null) {
				if ((boolean) IS_SCREEN_IN_WORLD.invokeExact()) {
					return true;
				}
			} else {
				if (IS_ACTIVE != null && (boolean) IS_ACTIVE.invokeExact()) {
					return true;
				}
				if (IS_CLOSING_SCREEN != null && (boolean) IS_CLOSING_SCREEN.invokeExact()) {
					return true;
				}
			}
			// Guard the Mixin order=500 -> order=1000 gap on the frame a screen closes before updateFrame() runs
			if (GET_CURRENT_SCREEN != null) {
				boolean enabled = CLIENT_IS_ENABLED == null || (boolean) CLIENT_IS_ENABLED.invokeExact();
				if (enabled && GET_CURRENT_SCREEN.invokeExact() != null) {
					return true;
				}
			}
		} catch (Throwable ignored) {
		}
		return false;
	}

	/** For unit tests only. Pass {@code null} to restore normal runtime detection. */
	public static void setTestOverride(BooleanSupplier override) {
		testOverride = override;
	}
}
