package com.pixelscale.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.pixelscale.client.config.PixelScaleAutoResolver;
import com.pixelscale.client.diagnostics.PixelScaleClientTickHelper;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.gui.PixelScaleHud;
import com.pixelscale.client.gui.PixelScaleScreen;
import com.pixelscale.client.render.PixelScaleEngine;
import com.pixelscale.client.render.PlatformGlTexture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

public class PixelScaleClient implements ClientModInitializer {
	public static final String MOD_ID = "pixelscale";

	private static KeyMapping openConfigKey;
	private static KeyMapping toggleKey;
	private static KeyMapping splitCompareKey;

	@Override
	public void onInitializeClient() {
		PixelScaleConfig.get();
		PixelScaleEngine.get().setPlatform(new PlatformGlTexture());
		PixelScaleAutoResolver.syncOnBackendInit();

		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "general"));
		openConfigKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
			"key.pixelscale.open_config",
			InputConstants.Type.KEYSYM,
			InputConstants.KEY_F8,
			category
		));
		toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
			"key.pixelscale.toggle",
			InputConstants.Type.KEYSYM,
			InputConstants.KEY_F7,
			category
		));
		splitCompareKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
			"key.pixelscale.split_compare",
			InputConstants.Type.KEYSYM,
			InputConstants.KEY_F9,
			category
		));

		PixelScaleHud.register();

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			PixelScaleAutoResolver.tickRuntime();
			while (openConfigKey.consumeClick()) {
				client.setScreen(new PixelScaleScreen(client.screen));
			}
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
			while (splitCompareKey.consumeClick()) {
				boolean on = PixelScaleConfig.get().toggleSplitScreenCompare();
				if (client.player != null) {
					client.player.displayClientMessage(Component.translatable("pixelscale.toast.split_compare", Component.translatable(on ? "pixelscale.state.on" : "pixelscale.state.off")), true);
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
		});

		PixelScaleLog.LOGGER.info("PixelScale initialized (F8: Settings, F7: Toggle, F9: Split-Screen).");
	}
}
