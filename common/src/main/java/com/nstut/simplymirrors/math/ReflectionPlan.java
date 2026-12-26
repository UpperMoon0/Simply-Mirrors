package com.nstut.simplymirrors.math;

import java.util.*;
import java.util.function.Predicate;

/**
 * A depth-first stream of world draws and composites. A child's pixels live
 * in the same screen coordinates as its parent. Never render a world inside
 * another renderer's active shader/history transaction.
 */
public final class ReflectionPlan {
    public static final int MAX_DEPTH=4;
    public static final class Step {
        public final View camera;
        public final boolean composite;
        Step(View camera, boolean composite) { this.camera=camera;this.composite=composite; }
    }

    public static final class View {
        private boolean children;
        public boolean hasChildren() { return children; }
        public final View parent;
        public final int depth;
        public final List<MirrorSurface> faces;
        public final double[] eye;
        public final float[] view, vp;
        public final float yaw,pitch;
        private final double[] aperture;
        public double screenFraction() {
            return (aperture[2]-aperture[0])*(aperture[3]-aperture[1])*.25;
        }

        View(double[] eye,float[] view,float[] projection,float yaw,float pitch) {
            this.eye=eye;this.view=view;this.yaw=yaw;this.pitch=pitch;
            parent=null;depth=-1;faces=Collections.emptyList();
            vp=MirrorMatrices.multiply(projection,view);
            aperture=new double[]{-1,-1,1,1};
        }
        View(View parent,Group group,float[] projection) {
            this.parent=parent;depth=parent.depth+1;faces=group.faces;
            MirrorSurface s=faces.get(0);
            eye=s.plane().reflectPoint(parent.eye[0],parent.eye[1],parent.eye[2]);
            view=MirrorMatrices.multiply(parent.view,ReflectionTransform.matrix(s.worldNx,s.worldNy,s.worldNz));
            vp=MirrorMatrices.multiply(projection,view);
            if(s.moving()) {
                double y=Math.toRadians(parent.yaw),p=Math.toRadians(parent.pitch);
                double[] look=ReflectionTransform.reflectVector(-Math.sin(y)*Math.cos(p),-Math.sin(p),
                        Math.cos(y)*Math.cos(p),s.worldNx,s.worldNy,s.worldNz);
                yaw=(float)Math.toDegrees(Math.atan2(-look[0],look[2]));
                pitch=(float)Math.toDegrees(Math.atan2(-look[1],Math.hypot(look[0],look[2])));
            } else {
                yaw=s.ny!=0?parent.yaw:s.nz!=0?180-parent.yaw:-parent.yaw;
                pitch=s.ny!=0?-parent.pitch:parent.pitch;
            }
            aperture=group.bounds;
        }
        public MirrorTemporalHistory.Pose history(MirrorTemporalHistory.Frame prior) {
            return prior.reflect(depth==0?null:parent.history(prior),faces.get(0));
        }
    }

    private static final class Group {
        final List<MirrorSurface> faces=new ArrayList<>();
        final double[] bounds={1,1,-1,-1};
        double distance=Double.POSITIVE_INFINITY;
        double area() { return (bounds[2]-bounds[0])*(bounds[3]-bounds[1]); }
        void add(MirrorSurface s,double[] rect,double d) {
            faces.add(s);distance=Math.min(distance,d);
            for(int i=0;i<2;i++) {
                bounds[i]=Math.min(bounds[i],rect[i]);
                bounds[i+2]=Math.max(bounds[i+2],rect[i+2]);
            }
        }
    }

    // CPU visibility caching is independent of GPU image reuse.
    private List<MirrorSurface> source;
    private View root;
    private float[] projection;
    private List<Step> steps;
    private int depth,budget,planes,width,height,remaining;
    public long cacheHits, rebuilds;
    public void reset() { source=null;root=null;steps=null;projection=null; }

    public List<Step> build(List<MirrorSurface> candidates,Predicate<MirrorSurface> exposed,
            float[] view,float[] proj,double x,double y,double z,float yaw,float pitch,
            int width,int height,int planes,int depth,int budget) {
        // Depth attachments and RGBA color cost at least eight bytes per pixel.
        // Reserve up to 128 MiB for extra full-resolution targets.
        int maxDepth=(int)Math.min(MAX_DEPTH,(128L<<20)/Math.max(1L,8L*width*height));
        depth=Math.max(0,Math.min(depth,maxDepth));
        budget=Math.max(0,Math.min(12,budget));
        planes=Math.max(0,Math.min(12,planes));
        if(source==candidates && this.depth==depth && this.budget==budget && this.planes==planes &&
                this.width==width && this.height==height && root.eye[0]==x && root.eye[1]==y && root.eye[2]==z &&
                root.yaw==yaw && root.pitch==pitch && Arrays.equals(view,root.view) &&
                Arrays.equals(proj,projection) && valid(exposed)) {
            cacheHits++;
            return steps;
        }
        rebuilds++;
        this.width=width;this.height=height;this.planes=planes;this.depth=depth;this.budget=budget;
        remaining=budget;projection=proj.clone();
        root=new View(new double[]{x,y,z},view.clone(),projection,yaw,pitch);
        steps=new ArrayList<>();
        source=null;
        if(planes==0) return steps;
        // Re-test once per face across all paths, never once per bounce.
        Map<MirrorSurface,Boolean> live=new IdentityHashMap<>();
        expand(root,candidates,s->live.computeIfAbsent(s,exposed::test));
        if(!live.containsValue(Boolean.FALSE))source=candidates;
        return steps;
    }
    private boolean valid(Predicate<MirrorSurface> exposed) {
        for(Step step:steps) if(!step.composite)
            for(MirrorSurface s:step.camera.faces) if(!exposed.test(s))return false;
        return true;
    }
    private void expand(View from,List<MirrorSurface> candidates,Predicate<MirrorSurface> exposed) {
        Map<String,Group> groups=new LinkedHashMap<>();
        double[] corners=new double[12],rect=new double[4];
        MirrorSurface portal=from.depth<0?null:from.faces.get(0);
        int count=0;
        for(MirrorSurface s:candidates) {
            if(!s.frontFacing(from.eye[0],from.eye[1],from.eye[2],.025))continue;
            // Everything on or behind the previous glass is clipped. In
            // particular, never schedule the reverse side of the same cube.
            if(portal!=null && !inFrontOfPortal(portal,s,corners))continue;
            double dx=s.cx-from.eye[0],dy=s.cy-from.eye[1],dz=s.cz-from.eye[2];
            double distance=dx*dx+dy*dy+dz*dz;
            if(distance>32*32 || !bounds(from,s,corners,rect) || !exposed.test(s))continue;
            groups.computeIfAbsent(s.planeKey(),k->new Group()).add(s,rect,distance);
            if(++count>=MirrorFaceSelector.MAX_VISIBLE_FACES)break;
        }
        List<Group> visible=new ArrayList<>(groups.values());
        if(portal==null)visible.sort(Comparator.comparingDouble(g->g.distance));
        else visible.sort(Comparator.comparingDouble(g->-g.area()));
        int roots=0;
        for(Group group:visible) {
            if(portal==null) {
                if(roots++>=planes)break;
            } else {
                if(remaining==0)break;
                // A nested image smaller than four pixels is below the recursion budget.
                if(group.area()*width*height<16)continue;
                remaining--;
            }
            from.children=true;
            View next=new View(from,group,projection);
            steps.add(new Step(next,false));
            if(next.depth<depth && remaining>0)expand(next,candidates,exposed);
            steps.add(new Step(next,true));
        }
    }

    private static boolean inFrontOfPortal(MirrorSurface portal,MirrorSurface face,double[] corners) {
        if(portal.frontFacing(face.cx,face.cy,face.cz,.001))return true;
        if(!portal.moving() && !face.moving())return false;
        // A tilted tile can cross the parent plane even when its center is behind it.
        face.writeCorners(corners);
        for(int i=0;i<12;i+=3)
            if(portal.frontFacing(corners[i],corners[i+1],corners[i+2],.002))return true;
        return false;
    }

    // Project the actual four corners, including their outward offset.
    // Any eye-plane crossing falls back to the whole parent aperture.
    private static boolean bounds(View from,MirrorSurface s,double[] corners,double[] rect) {
        float[] m=from.vp;
        s.writeCorners(corners);
        double x0=Double.POSITIVE_INFINITY,y0=x0,x1=-x0,y1=-x0;
        int inside=0;
        for(int i=0;i<12;i+=3) {
            double x=corners[i]-from.eye[0],y=corners[i+1]-from.eye[1],z=corners[i+2]-from.eye[2];
            double w=m[3]*x+m[7]*y+m[11]*z+m[15];
            if(w<=0)continue;
            inside++;
            double u=(m[0]*x+m[4]*y+m[8]*z+m[12])/w;
            double v=(m[1]*x+m[5]*y+m[9]*z+m[13])/w;
            x0=Math.min(x0,u);x1=Math.max(x1,u);y0=Math.min(y0,v);y1=Math.max(y1,v);
        }
        if(inside==0)return false;
        if(inside!=4) { System.arraycopy(from.aperture,0,rect,0,4);return true; }
        rect[0]=Math.max(from.aperture[0],x0);rect[1]=Math.max(from.aperture[1],y0);
        rect[2]=Math.min(from.aperture[2],x1);rect[3]=Math.min(from.aperture[3],y1);
        return rect[0]<rect[2] && rect[1]<rect[3];
    }
}
