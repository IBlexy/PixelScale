package com.pixelscale.client;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod(PixelScaleClient.MOD_ID)
public class PixelScaleClient {
	public static final String MOD_ID = "pixelscale";

	public PixelScaleClient() {
		if (FMLEnvironment.dist == Dist.CLIENT) {
			PixelScaleForge1201Client.init();
		}
	}
}
