package com.pixelscale.client.config;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Pure, Minecraft-free single-source definition for every PixelScale setting and action.
 * Used to generate the tabbed settings screen, Sodium config page, and sync/state logic.
 */
public record SettingDef<T>(
	String id,
	Tab tab,
	Kind kind,
	String labelKey,
	String tooltipKey,
	Supplier<T> getter,
	Consumer<T> setter,
	BooleanSupplier visible,
	Supplier<String> inactiveReasonKey,
	Impact performanceImpact,
	Impact qualityImpact,
	boolean profileManaged,
	boolean riskyChange,
	Class<T> valueType,
	float min,
	float max,
	T defaultValue,
	boolean invalidatesHistory
) {
	public enum Tab {
		BASIC("pixelscale.tab.basic"),
		ADVANCED("pixelscale.tab.advanced"),
		EXPERT("pixelscale.tab.expert"),
		TOOLS("pixelscale.tab.tools");

		public final String translationKey;

		Tab(String translationKey) {
			this.translationKey = translationKey;
		}
	}

	public enum Kind {
		ACTION,
		BOOL,
		TRI,
		ENUM,
		PERCENT,
		INT
	}

	public enum Impact {
		NONE("pixelscale.impact.none"),
		LOW("pixelscale.impact.low"),
		MEDIUM("pixelscale.impact.medium"),
		HIGH("pixelscale.impact.high");

		public final String translationKey;

		Impact(String translationKey) {
			this.translationKey = translationKey;
		}
	}

	public boolean isActive() {
		return inactiveReasonKey == null || inactiveReasonKey.get() == null;
	}

	public String getInactiveReasonKey() {
		return inactiveReasonKey != null ? inactiveReasonKey.get() : null;
	}
}
