package com.nstut.simplymirrors.client.mixin;

import com.nstut.simplymirrors.client.MirrorRenderer;
import net.minecraft.client.CameraType;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** YSM selects first-person body layers via Options even for detached cameras. */
@Mixin(Options.class)
public abstract class YsmPerspectiveMixin {
    @Inject(method="getCameraType",at=@At("RETURN"),cancellable=true)
    private void simplymirrors$worldBody(CallbackInfoReturnable<CameraType> result) {
        if (MirrorRenderer.reflectedModelView() && result.getReturnValue()==CameraType.FIRST_PERSON)
            result.setReturnValue(CameraType.THIRD_PERSON_BACK);
    }
}
