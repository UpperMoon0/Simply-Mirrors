package com.nstut.simplymirrors.math;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReflectionPlanTest {
    private static final float[] I={1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};
    // Positive Z forward, w=z.
    private static final float[] P={1,0,0,0, 0,1,0,0, 0,0,1,1, 0,0,-.1f,0};
    private static final MirrorSurface A=new MirrorSurface(0,0,2,0,0,-1);
    private static final MirrorSurface B=new MirrorSurface(0,0,-3,0,0,1);
    private final ReflectionPlan planner=new ReflectionPlan();
    private final List<MirrorSurface> hall=Arrays.asList(A,B);
    private List<ReflectionPlan.Step> plan(List<MirrorSurface> mirrors,int depth,int budget) {
        return planner.build(mirrors,s->true,I,P,.5,.5,0,0,0,1280,720,6,depth,budget);
    }
    @Test public void hallAlternatesWithoutSamplingTheActiveTarget() {
        List<ReflectionPlan.Step> steps=plan(hall,2,4);
        assertEquals(6,steps.size());
        for(int i=0;i<3;i++) {
            assertFalse(steps.get(i).composite);
            assertTrue(steps.get(5-i).composite);
            assertSame(steps.get(i).camera,steps.get(5-i).camera);
            assertEquals(i,steps.get(i).camera.depth);
            assertEquals(i-1,steps.get(i).camera.parent.depth);
        }
        assertEquals(4,steps.get(0).camera.eye[2],0);
        assertEquals(-8,steps.get(1).camera.eye[2],0);
        assertEquals(12,steps.get(2).camera.eye[2],0);
        assertArrayEquals(I,steps.get(1).camera.view,0);
        MirrorTemporalHistory history=new MirrorTemporalHistory();
        history.advance(I,P,.5,.5,1);
        MirrorTemporalHistory.Pose previous=steps.get(2).camera.history(history.advance(I,P,.5,.5,0));
        assertEquals(11,previous.eye[2],0);
        assertEquals(1,previous.mainEye[2],0);
        assertTrue(previous.valid);
    }
    @Test public void boundsKeepReverseFacesAndUnrelatedViewsOut() {
        List<MirrorSurface> mirrors=new ArrayList<>();
        Collections.addAll(mirrors,MirrorSurface.faces(0,0,2));
        mirrors.add(new MirrorSurface(3,0,-3,0,0,1));
        mirrors.add(new MirrorSurface(0,0,4,0,0,1));
        assertEquals(2,plan(mirrors,3,12).size());
        assertTrue(plan(Arrays.asList(new MirrorSurface(3,0,2,0,0,-1)),2,4).isEmpty());
    }
    @Test public void depthWorkAndMemoryAreBoundedIndependently() {
        assertEquals(2,plan(hall,0,12).size());
        assertEquals(2,plan(hall,4,0).size());
        assertEquals(4,plan(hall,4,1).size());
        assertEquals(10,plan(hall,99,99).size());
        assertEquals(2,planner.build(hall,s->true,I,P,.5,.5,0,0,0,7680,4320,6,4,12).size());
        assertTrue(planner.build(hall,s->true,I,P,.5,.5,0,0,0,1280,720,0,2,4).isEmpty());
    }
    @Test public void cameraMotionAndChangedExposureInvalidateStaticPlans() {
        List<ReflectionPlan.Step> a=plan(hall,2,4);
        assertSame(a,plan(hall,2,4));
        assertEquals(1,planner.cacheHits);
        assertEquals(2,planner.build(hall,s->s!=B,I,P,.5,.5,0,0,0,1280,720,6,2,4).size());
        assertEquals(6,plan(hall,2,4).size());
        assertNotSame(a,planner.build(hall,s->true,I,P,.5,.5,.2,0,0,1280,720,6,2,4));
        planner.reset();
        assertNotSame(a,plan(hall,2,4));
    }
    @Test public void coplanarTilesUseOnePass() {
        List<ReflectionPlan.Step> steps=plan(Arrays.asList(A,new MirrorSurface(1,0,2,0,0,-1)),4,12);
        assertEquals(2,steps.size());
        assertEquals(2,steps.get(0).camera.faces.size());
    }
    @Test public void customFinishesAndDisabledTiles() {
        Properties p=new Properties();
        p.setProperty("finish","arch .08 cc8844");
        p.setProperty("tile.0.0.2","off");
        MirrorOptions options=new MirrorOptions(p);
        assertTrue(options.finish(A).disabled());
        assertEquals(2,options.finish(B).shape);
        assertEquals(0xcc8844,options.finish(B).color);
        p.setProperty("depth","-1");
        assertThrows(IllegalArgumentException.class,()->new MirrorOptions(p));
        p.setProperty("depth","2");
        p.setProperty("finish","oval NaN");
        assertThrows(IllegalArgumentException.class,()->new MirrorOptions(p));
    }
}
