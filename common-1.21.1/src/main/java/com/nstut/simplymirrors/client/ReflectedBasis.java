package com.nstut.simplymirrors.client;

import com.nstut.simplymirrors.math.MirrorSurface;
import com.nstut.simplymirrors.math.ReflectionPlan;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** Camera-facing effects need a proper rotation, even for an odd number of reflections. */
final class ReflectedBasis {
    final Vector3f forward,up,left;
    final Quaternionf rotation;
    final float yaw,pitch,roll;

    ReflectedBasis(ReflectionPlan.View pass,Vector3fc look,Vector3fc vertical) {
        forward=new Vector3f(look);
        up=new Vector3f(vertical);
        reflectPath(pass);
        forward.normalize();
        left=new Vector3f(up).cross(forward).normalize();
        forward.cross(left,up).normalize();
        rotation=new Quaternionf().lookAlong(forward,up).conjugate().normalize();
        double heading=Math.atan2(-forward.x,forward.z);
        yaw=(float)Math.toDegrees(heading);
        pitch=(float)Math.toDegrees(Math.atan2(-forward.y,Math.hypot(forward.x,forward.z)));
        roll=(float)Math.toDegrees(Math.atan2(-up.x*Math.cos(heading)-up.z*Math.sin(heading),
                left.x*Math.cos(heading)+left.z*Math.sin(heading)));
    }

    private void reflectPath(ReflectionPlan.View pass) {
        if(pass.depth>0)reflectPath(pass.parent);
        MirrorSurface face=pass.faces.get(0);
        float x=(float)face.worldNx,y=(float)face.worldNy,z=(float)face.worldNz;
        forward.reflect(x,y,z);
        up.reflect(x,y,z);
    }
}
