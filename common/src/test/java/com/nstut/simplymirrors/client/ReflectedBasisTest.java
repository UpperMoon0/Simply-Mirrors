package com.nstut.simplymirrors.client;

import com.nstut.simplymirrors.math.MirrorSurface;
import com.nstut.simplymirrors.math.ReflectionPlan;
import java.util.Arrays;
import java.util.List;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReflectedBasisTest {
    private static void same(Vector3f expected,Vector3f actual) {
        assertEquals(0,expected.distance(actual),.00001);
    }

    @Test public void mountedCameraReflectsTheWorldBasisOncePerBounce() {
        // A quarter turn in the seat followed by the vehicle's quarter turn looks down +Z.
        Quaternionf mounted=new Quaternionf().rotationY((float)Math.PI/2)
                .rotateY((float)Math.PI/2).rotateZ(.4f);
        Vector3f forward=mounted.transform(new Vector3f(0,0,-1));
        Vector3f up=mounted.transform(new Vector3f(0,1,0));
        float[] view={-1,0,0,0, 0,1,0,0, 0,0,-1,0, 0,0,0,1};
        float[] projection={1,0,0,0, 0,1,0,0, 0,0,-1,-1, 0,0,-.1f,0};
        List<ReflectionPlan.Step> steps=new ReflectionPlan().build(Arrays.asList(
                new MirrorSurface(0,0,2,0,0,-1),new MirrorSurface(0,0,-3,0,0,1)),
                s->true,view,projection,.5,.5,0,90,0,1280,720,6,1,2);
        assertEquals(4,steps.size());
        for(int i=0;i<2;i++) {
            ReflectedBasis basis=new ReflectedBasis(steps.get(i).camera,forward,up);
            same(new Vector3f(0,0,i==0?-1:1),basis.forward);
            same(up,basis.up);
            same(basis.forward,basis.rotation.transform(new Vector3f(0,0,-1)));
            same(basis.up,basis.rotation.transform(new Vector3f(0,1,0)));
            same(basis.left,basis.rotation.transform(new Vector3f(-1,0,0)));
            Quaternionf angles=new Quaternionf().rotationYXZ((float)Math.toRadians(180-basis.yaw),
                    (float)Math.toRadians(-basis.pitch),(float)Math.toRadians(-basis.roll));
            same(basis.up,angles.transform(new Vector3f(0,1,0)));
            same(basis.forward,angles.transform(new Vector3f(0,0,-1)));
        }
        same(new Vector3f(0,0,1),forward);
    }
}
