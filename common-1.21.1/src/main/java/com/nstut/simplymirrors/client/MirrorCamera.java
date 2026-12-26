package com.nstut.simplymirrors.client;

import com.nstut.simplymirrors.math.ReflectionPlan;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;

final class MirrorCamera extends Camera {
    private ReflectedBasis basis;

    void reflect(Camera main,ReflectionPlan.View pass,Vec3 eye) {
        setPosition(eye);
        if(!SableMirrors.present()) {
            setRotation(pass.yaw,pass.pitch);
            return;
        }
        // Sable can rotate riders, sleeping players and custom camera entities even
        // at fixed mirrors. Reflect the actual world basis without replaying its hooks.
        basis=new ReflectedBasis(pass,main.getLookVector(),main.getUpVector());
        rotation().set(basis.rotation);
        getLookVector().set(basis.forward);
        getUpVector().set(basis.up);
        getLeftVector().set(basis.left);
    }

    @Override public float getYRot() { return basis==null?super.getYRot():basis.yaw; }
    @Override public float getXRot() { return basis==null?super.getXRot():basis.pitch; }
    // NeoForge exposes this additional getter. Vanilla and Fabric only use the quaternion.
    public float getRoll() { return basis==null?0:basis.roll; }
}
