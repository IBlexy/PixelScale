package com.pixelscale.client.compat;

import com.pixelscale.client.gui.PixelScaleScreen;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

public final class ModMenuCompat implements ModMenuApi {
	@Override
	public ConfigScreenFactory<?> getModConfigScreenFactory() {
		return PixelScaleScreen::new;
	}
}
