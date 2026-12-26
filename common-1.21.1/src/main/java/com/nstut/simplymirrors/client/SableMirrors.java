package com.nstut.simplymirrors.client;

import com.nstut.simplymirrors.block.MirrorBlockEntity;
import com.nstut.simplymirrors.math.MirrorSurface;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

import java.lang.reflect.Method;
import java.util.*;
import java.util.logging.Logger;

/** Optional Sable 2.x API. All Minecraft calls remain in mapped code. */
final class SableMirrors {
    private static final String ROOT="dev.ryanhcode.sable.";
    private static final Map<Object,List<BlockPos>> mirrors=new IdentityHashMap<>();
    private static Api api;
    private static boolean checked;
    private static boolean present;

    // Camera hooks can be active even when no mirror belongs to a structure.
    static boolean present() { return present; }
    private static long lastScan=Long.MIN_VALUE;
    private static long retryAfter;

    private static final class Api {
        final Method container,all,plot,chunks,chunk,pose,transform,removed,id;
        Api() throws ReflectiveOperationException {
            Class<?> containers=Class.forName(ROOT+"api.sublevel.SubLevelContainer");
            Class<?> sub=Class.forName(ROOT+"sublevel.SubLevel");
            container=containers.getMethod("getContainer",Level.class);
            all=containers.getMethod("getAllSubLevels");
            plot=sub.getMethod("getPlot");
            removed=sub.getMethod("isRemoved");
            id=sub.getMethod("getUniqueId");
            chunks=plot.getReturnType().getMethod("getLoadedChunks");
            chunk=Class.forName(ROOT+"sublevel.plot.PlotChunkHolder").getMethod("getChunk");
            pose=Class.forName(ROOT+"sublevel.ClientSubLevel").getMethod("renderPose");
            transform=pose.getReturnType().getMethod("transformPosition",Vector3d.class);
        }

        void scan(Object levels) throws ReflectiveOperationException {
            mirrors.clear();
            for(Object sub:(Iterable<?>)all.invoke(levels)) {
                if((boolean)removed.invoke(sub))continue;
                for(Object holder:(Iterable<?>)chunks.invoke(plot.invoke(sub))) {
                    LevelChunk loaded=(LevelChunk)chunk.invoke(holder);
                    if(loaded==null)continue;
                    for(BlockEntity entity:loaded.getBlockEntities().values())
                        if(entity instanceof MirrorBlockEntity && !entity.isRemoved())
                            mirrors.computeIfAbsent(sub,k->new ArrayList<>()).add(entity.getBlockPos());
                }
            }
        }

        Vector3d point(Object pose,double x,double y,double z) throws ReflectiveOperationException {
            return (Vector3d)transform.invoke(pose,new Vector3d(x,y,z));
        }
    }

    static void reset() {
        mirrors.clear();
        lastScan=Long.MIN_VALUE;
        retryAfter=0;
    }

    static List<MirrorSurface> collect(Level level,Vec3 eye,List<MirrorSurface> fixed) {
        try {
            if(!checked) {
                checked=true;
                try {
                    Class.forName(ROOT+"Sable",false,SableMirrors.class.getClassLoader());
                } catch(ClassNotFoundException absent) {
                    return fixed;
                }
                present=true;
                api=new Api();
            }
            if(api==null)return fixed;
            if(retryAfter!=0 && System.nanoTime()-retryAfter<0)return fixed;
            Object levels=api.container.invoke(null,level);
            if(levels==null) { reset();return fixed; }
            long tick=level.getGameTime();
            if(tick!=lastScan) { api.scan(levels);lastScan=tick; }
            if(mirrors.isEmpty())return fixed;
            List<MirrorSurface> result=null;
            for(Map.Entry<Object,List<BlockPos>> entry:mirrors.entrySet()) {
                Object sub=entry.getKey();
                if((boolean)api.removed.invoke(sub))continue;
                Object pose=api.pose.invoke(sub);
                String id=api.id.invoke(sub).toString();
                for(BlockPos pos:entry.getValue()) {
                    // Transform a local basis near the block to retain precision at distant plot coordinates.
                    double x=pos.getX()+.5,y=pos.getY()+.5,z=pos.getZ()+.5;
                    Vector3d center=api.point(pose,x,y,z);
                    if(center.distanceSquared(eye.x,eye.y,eye.z)>34*34)continue;
                    if(result==null)result=new ArrayList<>(fixed);
                    Vector3d i=api.point(pose,x+1,y,z).sub(center);
                    Vector3d j=api.point(pose,x,y+1,z).sub(center);
                    Vector3d k=api.point(pose,x,y,z+1).sub(center);
                    for(MirrorSurface face:MirrorSurface.faces(pos.getX(),pos.getY(),pos.getZ())) {
                        Vector3d axis=new Vector3d().fma(face.nx,i).fma(face.ny,j).fma(face.nz,k);
                        if(!axis.isFinite() || axis.lengthSquared()<1e-16)continue;
                        double[] corners=new double[12];
                        face.writeCorners(corners);
                        for(int n=0;n<12;n+=3) {
                            Vector3d world=new Vector3d(center).fma(corners[n]-x,i)
                                    .fma(corners[n+1]-y,j).fma(corners[n+2]-z,k);
                            corners[n]=world.x;corners[n+1]=world.y;corners[n+2]=world.z;
                        }
                        Vector3d faceCenter=new Vector3d(center).fma(.5,axis);
                        result.add(new MirrorSurface(face,id,new double[]{faceCenter.x,faceCenter.y,faceCenter.z},
                                new double[]{axis.x,axis.y,axis.z},corners));
                    }
                }
            }
            if(result==null)return fixed;
            result.sort(Comparator.comparingDouble(s->MirrorRenderer.distance(s,eye)));
            return result;
        } catch(ReflectiveOperationException | LinkageError | RuntimeException failure) {
            Logger.getLogger("simply_mirrors").warning("Sable mirror integration unavailable: "+failure);
            // An unavailable API stays disabled. A transient world or plot failure can recover.
            reset();
            if(api!=null)retryAfter=System.nanoTime()+5_000_000_000L;
            return fixed;
        }
    }
}
