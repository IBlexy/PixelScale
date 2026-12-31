package com.pixelscale.client.compat;

import com.pixelscale.client.PixelScaleClient;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.config.PixelScaleMetadata;
import com.pixelscale.client.config.PixelScaleSettingRegistry;
import com.pixelscale.client.config.SettingDef;
import com.pixelscale.client.gui.PixelScaleScreen;
import com.pixelscale.client.render.PixelScaleEngine;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.option.OptionImpact;
import net.caffeinemc.mods.sodium.api.config.structure.BooleanOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.EnumOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.IntegerOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionGroupBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.List;

public final class PixelScaleSodiumConfig implements ConfigEntryPoint {
	private static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(PixelScaleClient.MOD_ID, path);
	}

	private static OptionImpact mapImpact(SettingDef.Impact impact) {
		return switch (impact) {
			case HIGH -> OptionImpact.HIGH;
			case MEDIUM -> OptionImpact.MEDIUM;
			case LOW -> OptionImpact.LOW;
			case NONE -> null;
		};
	}

	@Override
	public void registerConfigLate(ConfigBuilder builder) {
		PixelScaleConfig cfg = PixelScaleConfig.get();
		List<SettingDef<?>> basicDefs = PixelScaleSettingRegistry.entriesForTab(
			PixelScaleSettingRegistry.create(cfg),
			SettingDef.Tab.BASIC
		);

		OptionGroupBuilder basicGroup = builder.createOptionGroup();
		for (SettingDef<?> rawDef : basicDefs) {
			addBasicOption(builder, basicGroup, cfg, rawDef);
		}

		builder.registerOwnModOptions()
			.setName(Component.translatable("pixelscale.mod_name").getString())
			.setVersion(PixelScaleMetadata.getVersion())
			.setColorTheme(builder.createColorTheme().setBaseThemeRGB(0xFF4FD8B0))
			.addPage(
				builder.createOptionPage()
					.setName(Component.translatable("pixelscale.mod_name"))
					.addOptionGroup(
						builder.createOptionGroup()
							.addOption(
								builder.createExternalButtonOption(id("open_ui"))
									.setName(Component.translatable("pixelscale.sodium.open_ui"))
									.setTooltip(Component.translatable("pixelscale.sodium.open_ui.tooltip"))
									.setScreenConsumer(parent -> Minecraft.getInstance().gui.setScreen(new PixelScaleScreen(parent)))
							)
					)
					.addOptionGroup(basicGroup)
			);
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static void addBasicOption(ConfigBuilder builder, OptionGroupBuilder group, PixelScaleConfig cfg, SettingDef<?> rawDef) {
		OptionImpact impact = mapImpact(rawDef.performanceImpact());
		switch (rawDef.kind()) {
			case BOOL -> {
				SettingDef<Boolean> def = (SettingDef<Boolean>) rawDef;
				BooleanOptionBuilder opt = builder.createBooleanOption(id(def.id()))
					.setName(Component.translatable(def.labelKey()))
					.setTooltip(Component.translatable(def.tooltipKey()))
					.setDefaultValue(Boolean.TRUE.equals(def.defaultValue()))
					.setBinding(val -> {
						def.setter().accept(val);
						if (def.invalidatesHistory()) PixelScaleEngine.get().invalidateHistory();
					}, def.getter())
					.setStorageHandler(cfg::save);
				if (impact != null) opt.setImpact(impact);
				group.addOption(opt);
			}
			case ENUM -> addEnumOption(builder, group, cfg, rawDef, impact);
			case PERCENT -> {
				SettingDef<Float> def = (SettingDef<Float>) rawDef;
				int minPct = Math.round(def.min() * 100.0f);
				int maxPct = Math.round(def.max() * 100.0f);
				int defPct = Math.round((def.defaultValue() != null ? def.defaultValue() : def.min()) * 100.0f);
				IntegerOptionBuilder opt = builder.createIntegerOption(id(def.id()))
					.setName(Component.translatable(def.labelKey()))
					.setTooltip(Component.translatable(def.tooltipKey()))
					.setRange(minPct, maxPct, 1)
					.setDefaultValue(defPct)
					.setValueFormatter(v -> Component.translatable("pixelscale.format.percent_value", v))
					.setBinding(val -> {
						def.setter().accept(val / 100.0f);
						if (def.invalidatesHistory()) PixelScaleEngine.get().invalidateHistory();
					}, () -> Math.round((def.getter().get() != null ? def.getter().get() : def.min()) * 100.0f))
					.setStorageHandler(cfg::save);
				if (impact != null) opt.setImpact(impact);
				group.addOption(opt);
			}
			case INT -> {
				SettingDef<Integer> def = (SettingDef<Integer>) rawDef;
				IntegerOptionBuilder opt = builder.createIntegerOption(id(def.id()))
					.setName(Component.translatable(def.labelKey()))
					.setTooltip(Component.translatable(def.tooltipKey()))
					.setRange((int) def.min(), (int) def.max(), 1)
					.setDefaultValue(def.defaultValue() != null ? def.defaultValue() : (int) def.min())
					.setBinding(val -> {
						def.setter().accept(val);
						if (def.invalidatesHistory()) PixelScaleEngine.get().invalidateHistory();
					}, def.getter())
					.setStorageHandler(cfg::save);
				if (impact != null) opt.setImpact(impact);
				group.addOption(opt);
			}
			default -> {
				// ACTION controls (recommended_preset) live inside the full PixelScaleScreen
			}
		}
	}

	@SuppressWarnings("unchecked")
	private static <E extends Enum<E>> void addEnumOption(
		ConfigBuilder builder,
		OptionGroupBuilder group,
		PixelScaleConfig cfg,
		SettingDef<?> rawDef,
		OptionImpact impact
	) {
		SettingDef<E> def = (SettingDef<E>) rawDef;
		EnumOptionBuilder<E> opt = builder.createEnumOption(id(def.id()), def.valueType())
			.setName(Component.translatable(def.labelKey()))
			.setTooltip(Component.translatable(def.tooltipKey()))
			.setDefaultValue(def.defaultValue())
			.setElementNameProvider(v -> Component.translatable(PixelScaleSettingRegistry.enumTranslationKey(v)))
			.setBinding(val -> {
				def.setter().accept(val);
				if (def.invalidatesHistory()) PixelScaleEngine.get().invalidateHistory();
			}, def.getter())
			.setStorageHandler(cfg::save);
		if (impact != null) opt.setImpact(impact);
		group.addOption(opt);
	}
}
