package io.github.theword.mcqq.forge.mixin;

import io.github.lolens.showcaser.api.sharecontext.ShareContext;
import io.github.lolens.showcaser.network.message.s2c.ShareDisplayMessage;
import io.github.theword.mcqq.forge.compat.ShowcaserBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ShareDisplayMessage.class, remap = false)
public class MixinShareDisplayMessage {
    @Inject(
        method = "<init>(Lio/github/lolens/showcaser/api/sharecontext/ShareContext;Ljava/lang/String;)V",
        at = @At("TAIL"),
        require = 0
    )
    private void mcqq$onShareDisplayConstruct(ShareContext context, String senderName, CallbackInfo ci) {
        ShowcaserBridge.onShareDisplay(context, senderName);
    }
}
