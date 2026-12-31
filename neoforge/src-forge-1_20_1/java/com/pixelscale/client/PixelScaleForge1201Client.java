package com.pixelscale.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.pixelscale.client.config.PixelScaleAutoResolver;
import com.pixelscale.client.diagnostics.PixelScaleClientTickHelper;
import com.pixelscale.client.config.PixelScaleConfig;
import com.pixelscale.client.gui.PixelScaleScreen;
import com.pixelscale.client.render.PixelScaleEngine;
import com.pixelscale.client.render.PlatformClassicGlOsx;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

public final class PixelScaleForge1201Client {
	private static KeyMapping openConfigKey;
	private static KeyMapping toggleKey;
	private static KeyMapping splitCompareKey;

	private PixelScaleForge1201Client() {
	}

	@SuppressWarnings("removal")
	public static void init() {
		PixelScaleConfig.get();
		PixelScaleEngine.get().setPlatform(new PlatformClassicGlOsx());
		PixelScaleAutoResolver.syncOnBackendInit();

		ModLoadingContext ctx = ModLoadingContext.get();
		ctx.registerExtensionPoint(
			IExtensionPoint.DisplayTest.class,
			() -> new IExtensionPoint.DisplayTest(() -> IExtensionPoint.DisplayTest.IGNORESERVERONLY, (a, b) -> true)
		);
		ctx.registerExtensionPoint(
			ConfigScreenHandler.ConfigScreenFactory.class,
			() -> new ConfigScreenHandler.ConfigScreenFactory((mc, parent) -> new PixelScaleScreen(parent))
		);

		IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
		modBus.addListener(PixelScaleForge1201Client::onRegisterKeyMappings);
		MinecraftForge.EVENT_BUS.addListener(PixelScaleForge1201Client::onClientTick);

		PixelScaleLog.LOGGER.info("PixelScale Forge 1.20.1 initialized (F8: Settings, F7: Toggle, F9: Split-Screen).");
	}

	private static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
		openConfigKey = new KeyMapping(
			"key.pixelscale.open_config",
			InputConstants.Type.KEYSYM,
			InputConstants.KEY_F8,
			"key.category.pixelscale"
		);
		toggleKey = new KeyMapping(
			"key.pixelscale.toggle",
			InputConstants.Type.KEYSYM,
			InputConstants.KEY_F7,
			"key.category.pixelscale"
		);
		splitCompareKey = new KeyMapping(
			"key.pixelscale.split_compare",
			InputConstants.Type.KEYSYM,
			InputConstants.KEY_F9,
			"key.category.pixelscale"
		);
		event.register(openConfigKey);
		event.register(toggleKey);
		event.register(splitCompareKey);
	}

	private static void onClientTick(TickEvent.ClientTickEvent event) {
		PixelScaleAutoResolver.tickRuntime();
		if (event.phase != TickEvent.Phase.END) {
			return;
		}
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
			client.player.sendSystemMessage(
				Component.translatable("pixelscale.chat.gl_failed").withStyle(ChatFormatting.RED)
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