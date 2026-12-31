package com.pixelscale.client.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.SkyRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SkyRenderer.class)
public interface SkyRendererAccessor {
	@Accessor("renderTarget")
	RenderTarget pixelscale$getRenderTarget();

	@Accessor("renderTarget")
	@Mutable
	void pixelscale$setRenderTarget(RenderTarget renderTarget);
}
