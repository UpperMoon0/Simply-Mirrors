package com.nstut.simplymirrors.math;

/**
 * Previous-frame camera pose and the preceding positions of moving mirrors. No shader temporal state is advanced here.
 * Each Minecraft render adapter owns one instance and resets it on world exit.
 */
public final class MirrorTemporalHistory {
    private Frame last;

    public Frame advance(float[] view, float[] projection, double eyeX, double eyeY, double eyeZ) {
        Frame previous=last==null?new Frame(view,projection,eyeX,eyeY,eyeZ,false):last;
        last=new Frame(view,projection,eyeX,eyeY,eyeZ,true);
        return previous;
    }

    /** Keep just one face per moving plane for the next frame, never a chain of poses. */
    public void remember(MirrorSurface face) {
        if(last==null || !face.moving())return;
        if(last.moving==null)last.moving=new java.util.HashMap<>();
        last.moving.putIfAbsent(face.planeKey(),face);
    }

    public void reset() { last=null; }

    public static final class Frame {
        private final float[] view, projection;
        private final double x,y,z;
        private final boolean valid;
        private Frame(float[] view,float[] projection,double x,double y,double z,boolean valid) {
            this.valid=valid;
            this.view=view.clone();this.projection=projection.clone();
            this.x=x;this.y=y;this.z=z;
        }
        private java.util.Map<String,MirrorSurface> moving;
        private MirrorSurface previous(MirrorSurface face) {
            return !face.moving()?face:moving==null?null:moving.get(face.planeKey());
        }
        Pose reflect(Pose parent,MirrorSurface current) {
            MirrorSurface prior=previous(current);
            MirrorSurface surface=prior==null?current:prior;
            return parent==null?first(surface,prior!=null):parent.reflect(surface,prior!=null);
        }
        public Pose reflect(MirrorSurface surface) {
            return reflect(null,surface);
        }
        private Pose first(MirrorSurface surface,boolean known) {
            float[] reflectedView=MirrorMatrices.multiply(view,
                    ReflectionTransform.matrix(surface.worldNx,surface.worldNy,surface.worldNz));
            double[] eye=surface.plane().reflectPoint(x,y,z);
            return new Pose(reflectedView,projection.clone(),new double[]{x,y,z},eye,valid && known);
        }
    }

    public static final class Pose {
        public final float[] view,projection;
        public final double[] mainEye,eye;
        public final boolean valid;
        /** Reflect the previous virtual camera through the complete current path. */
        private Pose reflect(MirrorSurface s,boolean known) {
            return new Pose(MirrorMatrices.multiply(view,ReflectionTransform.matrix(s.worldNx,s.worldNy,s.worldNz)),
                    projection,mainEye,s.plane().reflectPoint(eye[0],eye[1],eye[2]),valid && known);
        }
        private Pose(float[] view,float[] projection,double[] mainEye,double[] eye,boolean valid) {
            this.view=view;this.projection=projection;
            this.mainEye=mainEye;this.eye=eye;this.valid=valid;
        }
    }
}
