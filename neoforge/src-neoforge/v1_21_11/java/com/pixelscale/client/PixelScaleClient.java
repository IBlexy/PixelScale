package com.pixelscale.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.pixelscale.client.config.PixelScaleAutoResolver;
import com.pixelscale.client.diagnostics.PixelScaleClientTickHelper;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.gui.PixelScaleHud;
import com.pixelscale.client.gui.PixelScaleScreen;
import com.pixelscale.client.render.PixelScaleEngine;
import com.pixelscale.client.render.PlatformGlTexture;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = PixelScaleClient.MOD_ID, dist = Dist.CLIENT)
public class PixelScaleClient {
	public static final String MOD_ID = "pixelscale";

	private static KeyMapping openConfigKey;
	private static KeyMapping toggleKey;
	private static KeyMapping splitCompareKey;

	public PixelScaleClient(IEventBus modEventBus, ModContainer container) {
		PixelScaleConfig.get();
		PixelScaleEngine.get().setPlatform(new PlatformGlTexture());
		PixelScaleAutoResolver.syncOnBackendInit();

		container.registerExtensionPoint(
			IConfigScreenFactory.class,
			(modContainer, parent) -> new PixelScaleScreen(parent)
		);

		modEventBus.addListener(RegisterKeyMappingsEvent.class, PixelScaleClient::onRegisterKeyMappings);
		modEventBus.addListener(RegisterGuiLayersEvent.class, PixelScaleHud::onRegisterGuiLayers);
		NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, PixelScaleClient::onClientTick);

		PixelScaleLog.LOGGER.info("PixelScale NeoForge initialized (F8: Settings, F7: Toggle, F9: Split-Screen).");
	}

	private static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
		KeyMapping.Category category = new KeyMapping.Category(Identifier.fromNamespaceAndPath(MOD_ID, "general"));
		event.registerCategory(category);
		openConfigKey = new KeyMapping(
			"key.pixelscale.open_config",
			InputConstants.Type.KEYSYM,
			InputConstants.KEY_F8,
			category
		);
		toggleKey = new KeyMapping(
			"key.pixelscale.toggle",
			InputConstants.Type.KEYSYM,
			InputConstants.KEY_F7,
			category
		);
		splitCompareKey = new KeyMapping(
			"key.pixelscale.split_compare",
			InputConstants.Type.KEYSYM,
			InputConstants.KEY_F9,
			category
		);
		event.register(openConfigKey);
		event.register(toggleKey);
		event.register(splitCompareKey);
	}

	private static void onClientTick(ClientTickEvent.Post event) {
		PixelScaleAutoResolver.tickRuntime();
		Minecraft client = Minecraft.getInstance();
		if (openConfigKey != null) {
			while (openConfigKey.consumeClick()) {
				client.setScreen(new PixelScaleScreen(client.screen));
			}
		}
		if (toggleKey != null) {
			while (toggleKey.consumeClick()) {
				PixelScaleConfig cfg = PixelScaleConfig.get();
				cfg.enabled = !cfg.enabled;
				cfg.save();
				PixelScaleEngine.get().invalidateHistory();
				if (client.player != null) {
					client.player.displayClientMessage(
						Component.translatable("pixelscale.toast.toggle", Component.translatable(cfg.enabled ? "pixelscale.state.on" : "pixelscale.state.off")),
						true
					);
				}
			}
		}
		if (splitCompareKey != null) {
			while (splitCompareKey.consumeClick()) {
				boolean on = PixelScaleConfig.get().toggleSplitScreenCompare();
				if (client.player != null) {
					client.player.displayClientMessage(Component.translatable("pixelscale.toast.split_compare", Component.translatable(on ? "pixelscale.state.on" : "pixelscale.state.off")), true);
				}
			}
		}
		if (client.player != null && PixelScaleEngine.get().consumeGlFailureNotice()) {
			client.player.displayClientMessage(
				Component.translatable("pixelscale.chat.gl_failed").withStyle(ChatFormatting.RED),
				false
			);
		}
		PixelScaleClientTickHelper.tick(
			client.level != null && client.player != null,
			client.screen != null,
			client.getFps(),
			msg -> { if (client.player != null) client.player.displayClientMessage(msg, true); },
			msg -> { if (client.player != null) client.player.displayClientMessage(msg, false); },
			() -> client.setScreen(new PixelScaleScreen(null))
		);
	}
}