package com.nstut.simplymirrors.math;

/** Bounded camera-cube fitting for the copied vanilla reflection frustum. */
public final class MirrorCameraCube {
    public static final int MAX_STEPS = 64;
    private MirrorCameraCube() { }

    @FunctionalInterface
    public interface ContainsBox {
        boolean contains(float minX, float minY, float minZ, float maxX, float maxY, float maxZ);
    }

    /** Returns the fitted position, or null without moving the original camera. */
    public static double[] fit(int size, double x, double y, double z,
                               float dx, float dy, float dz, ContainsBox contains) {
        if(size<=0 || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(dx) || !Float.isFinite(dy) || !Float.isFinite(dz))return null;
        double x0=Math.floor(x/size)*size,y0=Math.floor(y/size)*size,z0=Math.floor(z/size)*size;
        double x1=Math.ceil(x/size)*size,y1=Math.ceil(y/size)*size,z1=Math.ceil(z/size)*size;
        for(int step=0;step<=MAX_STEPS;step++) {
            if(contains.contains((float)(x0-x),(float)(y0-y),(float)(z0-z),
                    (float)(x1-x),(float)(y1-y),(float)(z1-z)))return new double[]{x,y,z};
            if(step==MAX_STEPS)break;
            double nextX=x-dx*4.0f,nextY=y-dy*4.0f,nextZ=z-dz*4.0f;
            if(!Double.isFinite(nextX)||!Double.isFinite(nextY)||!Double.isFinite(nextZ)
                    || (nextX==x && nextY==y && nextZ==z))break;
            x=nextX;y=nextY;z=nextZ;
        }
        return null;
    }
}
