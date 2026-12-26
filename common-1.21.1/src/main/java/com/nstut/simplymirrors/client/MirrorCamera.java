package com.nstut.simplymirrors.client;

import com.nstut.simplymirrors.math.ReflectionPlan;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;

final class MirrorCamera extends Camera {
    private ReflectedBasis basis;

    void reflect(Camera main,ReflectionPlan.View pass,Vec3 eye) {
        setPosition(eye);
        if(!main.getEntity().isPassenger() && !movingPath(pass)) {
            setRotation(pass.yaw,pass.pitch);
            return;
        }
        // Camera.setup already included the riding pose. Calling setRotation again
        // with world angles would let Sable apply the same vehicle transform twice.
        basis=new ReflectedBasis(pass,main.getLookVector(),main.getUpVector());
        rotation().set(basis.rotation);
        getLookVector().set(basis.forward);
        getUpVector().set(basis.up);
        getLeftVector().set(basis.left);
    }

    private static boolean movingPath(ReflectionPlan.View pass) {
        for(;pass.depth>=0;pass=pass.parent)if(pass.faces.get(0).moving())return true;
        return false;
    }

    @Override public float getYRot() { return basis==null?super.getYRot():basis.yaw; }
    @Override public float getXRot() { return basis==null?super.getXRot():basis.pitch; }
    // NeoForge exposes this additional getter. Vanilla and Fabric only use the quaternion.
    public float getRoll() { return basis==null?0:basis.roll; }
}
