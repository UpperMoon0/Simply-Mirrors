package com.nstut.simplymirrors.client.mixin;

import com.nstut.simplymirrors.client.MirrorRenderer;
import com.nstut.simplymirrors.math.MirrorCameraCube;
import net.minecraft.client.renderer.culling.Frustum;
import org.joml.FrustumIntersection;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Keep vanilla's ordinary camera path untouched; never loop forever in a mirror pass. */
@Mixin(Frustum.class)
public abstract class ReflectionFrustumMixin {
    @Shadow @Final private FrustumIntersection intersection;
    @Shadow private Vector4f viewVector;
    @Shadow private double camX,camY,camZ;
    @Unique private boolean simplymirrors$unfittable;

    @Inject(method="offsetToFullyIncludeCameraCube",at=@At("HEAD"),cancellable=true)
    private void simplymirrors$fitCameraCube(int size, CallbackInfoReturnable<Frustum> cir) {
        if(MirrorRenderer.redirect==null)return;
        double[] position=MirrorCameraCube.fit(size,camX,camY,camZ,viewVector.x(),viewVector.y(),viewVector.z(),
                (x0,y0,z0,x1,y1,z1)->intersection.intersectAab(x0,y0,z0,x1,y1,z1)==FrustumIntersection.INSIDE);
        simplymirrors$unfittable=position==null;
        if(position!=null){camX=position[0];camY=position[1];camZ=position[2];}
        // On an impossible fit, conservatively retain loaded render-distance sections
        // instead of moving the frustum arbitrarily or dropping reflected terrain.
        cir.setReturnValue((Frustum)(Object)this);
    }

    @Inject(method="prepare",at=@At("HEAD"))
    private void simplymirrors$resetFit(double x,double y,double z,CallbackInfo ci) {
        simplymirrors$unfittable=false;
    }

    @Inject(method="cubeInFrustum",at=@At("HEAD"),cancellable=true)
    private void simplymirrors$conservativeFallback(double x0,double y0,double z0,double x1,double y1,double z1,
                                                      CallbackInfoReturnable<Boolean> cir) {
        if(MirrorRenderer.redirect!=null && simplymirrors$unfittable)cir.setReturnValue(true);
    }
}
