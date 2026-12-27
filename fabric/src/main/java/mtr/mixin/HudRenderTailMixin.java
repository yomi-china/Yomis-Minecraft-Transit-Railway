package mtr.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import mtr.render.RenderDrivingOverlay;
import mtr.render.RenderShuntOverlay;
import net.minecraft.client.gui.Gui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * In 1.19.2 Fabric's HudRenderCallback runs before the chat is drawn, so overlays registered there
 * are covered by chat messages. Inject at the end of the vanilla HUD render instead, matching the
 * 1.20.1 Fabric callback timing for both the driving and shunting overlays.
 */
@Mixin(Gui.class)
public abstract class HudRenderTailMixin {

	@Inject(method = "render", at = @At("TAIL"))
	private void mtrRenderOverlaysAfterHud(PoseStack matrices, float tickDelta, CallbackInfo ci) {
		RenderDrivingOverlay.render(matrices);
		RenderShuntOverlay.render(matrices);
	}
}
