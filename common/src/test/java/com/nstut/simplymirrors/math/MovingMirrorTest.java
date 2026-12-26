package com.nstut.simplymirrors.math;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class MovingMirrorTest {
    private static final float[] I={1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};
    private static final float[] P={1,0,0,0, 0,1,0,0, 0,0,1,1, 0,0,-.1f,0};

    private MirrorSurface face(int x,String plot,double z,double angle) {
        MirrorSurface local=new MirrorSurface(20000000+x,64,0,0,0,-1);
        double s=Math.sin(angle),c=Math.cos(angle);
        double[] corners=new double[12];
        local.writeCorners(corners);
        for(int i=0;i<12;i+=3) {
            double u=corners[i]-20000000.5,w=corners[i+2];
            corners[i]=.5+c*u+s*w;
            corners[i+1]-=64;
            corners[i+2]=z-s*u+c*w;
        }
        return new MirrorSurface(local,plot,new double[]{.5+c*x,.5,z-s*x},
                new double[]{-s,0,-c},corners);
    }

    private List<ReflectionPlan.Step> plan(MirrorSurface... faces) {
        return new ReflectionPlan().build(Arrays.asList(faces),s->true,I,P,.5,.5,0,0,0,1280,720,6,2,4);
    }

    @Test public void rotatedFaceReflectsInWorldCoordinatesAndKeepsPlotIdentity() {
        MirrorSurface a=face(0,"ship",2,Math.PI/4);
        assertEquals(20000000,a.x);
        assertEquals(a.planeKey(),face(1,"ship",2,Math.PI/4).planeKey());
        assertNotEquals(a.planeKey(),face(0,"other",2,Math.PI/4).planeKey());
        for(double[] point:a.corners())
            assertEquals(.001,a.plane().signedDistance(point[0],point[1],point[2]),1e-7);
        ReflectionPlan.View view=plan(a).get(0).camera;
        assertArrayEquals(new double[]{2.5,.5,2},view.eye,1e-6);
        assertEquals(90,view.yaw,.001);
        assertEquals(0,view.pitch,.001);
    }

    @Test public void shaderHistoryUsesThePriorWorldPlane() {
        MirrorTemporalHistory history=new MirrorTemporalHistory();
        history.advance(I,P,.5,.5,0);
        history.remember(face(0,"ship",2,0));
        MirrorTemporalHistory.Frame previous=history.advance(I,P,.5,.5,0);
        ReflectionPlan.View moved=plan(face(0,"ship",3,Math.PI/4)).get(0).camera;
        assertArrayEquals(new double[]{.5,.5,4},moved.history(previous).eye,1e-6);
        assertArrayEquals(new double[]{3.5,.5,3},moved.eye,1e-6);
        history.reset();
        assertFalse(moved.history(history.advance(I,P,.5,.5,0)).valid);
    }

    @Test public void tiltedChildCanCrossTheParentPlane() {
        MirrorSurface parent=face(0,"first",2,0);
        MirrorSurface tilted=face(0,"second",2.1,Math.PI*.75);
        List<ReflectionPlan.Step> steps=plan(parent,tilted);
        assertTrue(steps.size()>=4);
        assertSame(tilted,steps.get(1).camera.faces.get(0));
        assertEquals(2,plan(parent,face(0,"second",2.5,Math.PI*.75)).size());
        assertEquals(2,plan(parent,face(0,"second",2,Math.PI)).size());
    }

    @Test public void recursiveHistoryRequiresEachMovingPlaneFromLastFrame() {
        MirrorTemporalHistory history=new MirrorTemporalHistory();
        MirrorSurface near=face(0,"first",2,0),far=face(0,"second",-2,Math.PI);
        List<ReflectionPlan.Step> steps=plan(near,far);
        assertEquals(6,steps.size());
        ReflectionPlan.View nested=steps.get(1).camera;
        assertEquals(-8,nested.eye[2],1e-6);
        history.advance(I,P,.5,.5,0);
        history.remember(face(0,"first",3,0));
        history.remember(face(0,"different",-3,Math.PI));
        MirrorTemporalHistory.Frame prior=history.advance(I,P,.5,.5,0);
        assertTrue(steps.get(0).camera.history(prior).valid);
        assertFalse(nested.history(prior).valid);
        assertFalse(steps.get(2).camera.history(prior).valid);

        history.remember(face(0,"first",3,0));
        history.remember(face(0,"second",-3,Math.PI));
        prior=history.advance(I,P,.5,.5,0);
        assertTrue(nested.history(prior).valid);
        assertEquals(-12,nested.history(prior).eye[2],1e-6);
        assertEquals(18,steps.get(2).camera.history(prior).eye[2],1e-6);
        // A skipped frame must not resurrect an older plane when it reappears.
        assertFalse(nested.history(history.advance(I,P,.5,.5,0)).valid);
    }

    @Test public void movingGlassNeverReusesThePreviousTarget() {
        ReflectionReuse reuse=new ReflectionReuse();
        MirrorOptions defaults=new MirrorOptions(new Properties());
        List<ReflectionPlan.Step> steps=plan(face(0,"ship",2,0));
        assertFalse(reuse.begin(steps,defaults,1,5,true,P));
        assertFalse(reuse.begin(steps,defaults,2,5,true,P));
        assertEquals(0,reuse.hits);
        assertEquals(6,plan(face(0,"ship",2,0),new MirrorSurface(0,0,-3,0,0,1)).size());
    }
}
