package com.nstut.simplymirrors.math;

import java.util.Arrays;
import java.util.List;

/** Owns the validity of the one retained GPU target. No history copy or readback. */
public final class ReflectionReuse {
    private ReflectionPlan.View previous;
    private long tick;
    private int freshFrame,lastFrame;
    private boolean shader;
    private float[] projection;
    public float[] warp;
    public long draws,hits,turns;

    public void reset() { previous=null;warp=null; }

    public static boolean small(ReflectionPlan.View pass) {
        return pass.screenFraction()<.10;
    }

    public boolean begin(List<ReflectionPlan.Step> steps,MirrorOptions options,int frame,
                         long gameTick,boolean shaders,float[] proj) {
        warp=null;
        if(steps.size()!=2 || steps.get(0).camera.faces.get(0).moving() || !(options.cache||options.reproject||options.lod) ||
                !options.plainView(steps.get(0).camera.faces)) {
            reset();
            return false;
        }
        ReflectionPlan.View now=steps.get(0).camera;
        boolean adaptive=options.lod && small(now);
        int period=adaptive?(now.screenFraction()<.025?4:3):2;
        boolean continuous=frame-lastFrame==1;
        lastFrame=frame;
        if(previous!=null && continuous && frame-freshFrame<period && gameTick==tick &&
                shaders==shader && Arrays.equals(projection,proj) &&
                Arrays.equals(now.eye,previous.eye) && now.faces.equals(previous.faces)) {
            boolean still=Arrays.equals(now.view,previous.view);
            if(still && (options.cache||adaptive)) { hits++;return true; }
            if(!still && options.reproject && centered(previous.parent.view) &&
                    centered(now.parent.view) && covered(previous)) {
                // For a fixed optical center the map between rays is independent
                // of depth. Translation would expose holes, so redraw instead.
                warp=MirrorMatrices.multiply(previous.parent.vp,MirrorMatrices.inverse(now.parent.vp));
                turns++;return true;
            }
        }
        previous=now;shader=shaders;tick=gameTick;freshFrame=frame;
        projection=proj.clone();draws++;
        return false;
    }

    // View bobbing can translate the optical center even with an unchanged game eye.
    // A rotation of a view with a nonzero translation also changes that center.
    private static boolean centered(float[] view) {
        return view[12]==0 && view[13]==0 && view[14]==0;
    }

    private static boolean covered(ReflectionPlan.View old) {
        double[] c=new double[12];
        for(MirrorSurface s:old.faces) {
            s.writeCorners(c);
            for(int i=0;i<12;i+=3) {
                double[] eye=old.parent.eye;
                double[] p=MirrorMatrices.transform(old.parent.vp,c[i]-eye[0],c[i+1]-eye[1],c[i+2]-eye[2],1);
                if(!(p[3]>.01 && Math.abs(p[0])<.99*p[3] && Math.abs(p[1])<.99*p[3]))return false;
            }
        }
        return true;
    }
}
