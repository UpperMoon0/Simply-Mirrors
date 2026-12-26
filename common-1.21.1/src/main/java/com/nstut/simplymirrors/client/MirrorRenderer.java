package com.nstut.simplymirrors.client;

import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.nstut.simplymirrors.block.*;
import com.nstut.simplymirrors.math.*;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import java.nio.FloatBuffer;
import java.util.*;
import static org.lwjgl.opengl.GL33.*;

/** Bounded, same-dimension planar reflection renderer. */
public final class MirrorRenderer {
    public static RenderTarget redirect;
    static int redirectColorTextureId() { return redirect.getColorTextureId(); }
    public static long completedPasses;
    private static final TextureTarget[] targets=new TextureTarget[ReflectionPlan.MAX_DEPTH+1];
    private static final ReflectionPlan PLAN=new ReflectionPlan();
    private static MirrorOptions options;
    public static long nestedPasses;
    public static final ReflectionReuse REUSE=new ReflectionReuse();
    private static void releaseTargets() {
        REUSE.reset();
        COMPOSITE.releaseScene();
        for(int i=0;i<targets.length;i++) {
            if(targets[i]!=null)targets[i].destroyBuffers();
            targets[i]=null;
        }
    }
    private static final GlMirrorComposite COMPOSITE=new GlMirrorComposite();
    private static Level lastLevel;
    private static List<MirrorSurface> cached=new ArrayList<>();
    private static int frame;
    private static boolean failed;
    private static final MirrorTemporalHistory TEMPORAL=new MirrorTemporalHistory();
    private MirrorRenderer() { }

    public static void render(DeltaTracker delta,Camera camera,GameRenderer game,LightTexture light,Matrix4f mainViewMatrix,Matrix4f mainProjectionMatrix) {
        if(redirect!=null)return;
        Minecraft mc=Minecraft.getInstance();
        if(mc.level==null||mc.player==null)return;
        float partial=delta.getGameTimeDeltaPartialTick(false);
        Vec3 eye=camera.getPosition();
        if(mc.level!=lastLevel) { release();lastLevel=mc.level; }
        if(frame++%20==0)cached=find(mc.level,eye);
        float[] view=array(mainViewMatrix),proj=array(mainProjectionMatrix);
        MirrorTemporalHistory.Frame priorFrame=TEMPORAL.advance(view,proj,eye.x,eye.y,eye.z);
        if(failed)return;
        List<MirrorSurface> candidates=SableMirrors.collect(mc.level,eye,cached);
        if(candidates.isEmpty())return;
        RenderTarget main=mc.getMainRenderTarget();
        BlockPos.MutableBlockPos queryPos=new BlockPos.MutableBlockPos();
        MirrorOptions settings=MirrorOptions.read();
        if(settings!=options) { PLAN.reset();releaseTargets();options=settings; }
        List<ReflectionPlan.Step> steps=PLAN.build(candidates,s -> {
                    if(settings.finish(s).disabled())return false;
                    BlockState state=mc.level.getBlockState(queryPos.set(s.x,s.y,s.z));
                    return state.getBlock() instanceof MirrorBlock
                        && !(mc.level.getBlockState(queryPos.set(s.x+s.nx,s.y+s.ny,s.z+s.nz)).getBlock() instanceof MirrorBlock);
                },view,proj,eye.x,eye.y,eye.z,camera.getYRot(),camera.getXRot(),
                main.width,main.height,settings.planes,settings.depth,settings.budget);
        if(steps.isEmpty())return;
        float[][] depthVP=new float[ReflectionPlan.MAX_DEPTH+1][];
        try {
            boolean experiment=settings.cache||settings.reproject||settings.lod||settings.hybrid;
            boolean shaderMode=ShaderReflection.enabled();
            // Keep native dimensions. Vanilla entity passes can restore the window viewport.
            if(targets[0]!=null && (targets[0].width!=main.width || targets[0].height!=main.height))releaseTargets();
            boolean reuse=false;
            if(settings.occlusion) {
                main.bindWrite(true);
                COMPOSITE.probe(steps,main.width,main.height);
            }
            int rootIndex=0;
            boolean hidden=false;
            for(ReflectionPlan.Step step:steps) {
                ReflectionPlan.View pass=step.camera;
                int depth=pass.depth;
                if(depth==0 && !step.composite)hidden=settings.occlusion && COMPOSITE.hidden(rootIndex++);
                if(hidden) { REUSE.reset();continue; } // Skip the complete subtree, including its composites.
                List<MirrorSurface> surfaces=pass.faces;
                double[] viewer=pass.parent.eye;
                float[] vp=pass.parent.vp;
                if(targets[depth]==null)targets[depth]=new TextureTarget(main.width,main.height,true,Minecraft.ON_OSX);
                TextureTarget target=targets[depth];
                if(!step.composite && depth==0 && experiment) {
                    reuse=REUSE.begin(steps,settings,frame,mc.level.getGameTime(),shaderMode,proj);
                    if(frame%120==0 && Boolean.getBoolean("simplymirrors.logReuse"))
                        System.out.println("MIRROR_REUSE frame="+frame+" draws="+REUSE.draws+" hits="+REUSE.hits+
                                " turns="+REUSE.turns+" hybrid="+COMPOSITE.hybridFrames);
                    if(reuse)continue;
                }
                if(step.composite) {
                    RenderTarget destination=depth==0?main:targets[depth-1];
                    float[] parentVP=depth==0?vp:depthVP[depth-1];
                    if(depth!=0 || reuse)destination.bindWrite(true);
                    if(depth>0 && shaderMode && (surfaces.get(0).moving() || pass.parent.faces.get(0).moving()))
                        COMPOSITE.drawClipped(target.getColorTextureId(),main.width,main.height,
                                parentVP,viewer[0],viewer[1],viewer[2],surfaces,settings,pass.parent.faces.get(0));
                    else COMPOSITE.drawView(target.getColorTextureId(),main.width,main.height,
                            parentVP,viewer[0],viewer[1],viewer[2],surfaces,settings,REUSE.warp,
                            steps.size()==2 && settings.hybrid && settings.plainView(surfaces));
                    if(depth!=0)main.bindWrite(true);
                    if(depth==0)completedPasses++;else nestedPasses++;
                    continue;
                }
                // Iris reuses this target's depth in its gbuffer FBOs. Match the
                // real camera's depth storage format before any reflected shader draw.
                // Shader-OFF keeps the original vanilla allocation unmodified.
                if(shaderMode && DepthTextureParity.match(
                        main.getDepthTextureId(), target.getDepthTextureId(),
                        target.width, target.height)) {
                    java.util.logging.Logger.getLogger("simply_mirrors").info(
                        "Matched mirror depth internal format to Iris main target");
                }
                MirrorSurface surface=surfaces.get(0);
                TEMPORAL.remember(surface);
                double[] reflected=pass.eye;
                Vec3 reflectedEye=new Vec3(reflected[0],reflected[1],reflected[2]);
                Matrix4f reflectedView=matrix(pass.view);
                boolean shaders=shaderMode;
                Matrix4f projection=shaders?matrix(proj):matrix(MirrorMatrices.oblique(proj,array(reflectedView),surface.worldNx,surface.worldNy,surface.worldNz,
                    surface.cx-reflected[0],surface.cy-reflected[1],surface.cz-reflected[2],false));
                if(pass.hasChildren())depthVP[depth]=MirrorMatrices.multiply(array(projection),pass.view);
                MirrorCamera virtual=new MirrorCamera();
                virtual.setup(mc.level,mc.getCameraEntity(),true,false,partial);
                virtual.reflect(camera,pass,reflectedEye);
                PoseStack pose=new PoseStack();pose.last().pose().set(reflectedView);pose.last().normal().set(new org.joml.Matrix3f(reflectedView));
                int oldFront=glGetInteger(GL_FRONT_FACE);
                boolean oldSmartCull=mc.smartCull;
                boolean oldDepthMask=glGetBoolean(GL_DEPTH_WRITEMASK);
                // The virtual camera is behind the wall; portal clipping replaces ordinary wall occlusion.
                mc.smartCull=false;
                redirect=target;
                ReflectionScissor clipped=null;
                try {
                    // Iris final compositing leaves depth writes disabled; clears obey that mask.
                    RenderSystem.depthMask(true);
                    target.setClearColor(0.615f,0.718f,0.792f,1);target.clear(Minecraft.ON_OSX);target.bindWrite(true);
                    clipped=ReflectionScissor.begin(vp,viewer[0],viewer[1],viewer[2],main.width,main.height,surfaces);
                    if(shaders)ShaderReflection.begin(proj,array(reflectedView),surface.worldNx,surface.worldNy,surface.worldNz,surface.cx-reflected[0],surface.cy-reflected[1],surface.cz-reflected[2],virtual,view,new double[]{eye.x,eye.y,eye.z},reflected,pass.history(priorFrame));
                    RenderSystem.setProjectionMatrix(projection,com.mojang.blaze3d.vertex.VertexSorting.DISTANCE_TO_ORIGIN);glFrontFace((depth&1)==0?GL_CW:GL_CCW);
                    // Vanilla camera-cube fitting can loop forever with an oblique near plane.
                    // Cull conservatively with perspective; retain oblique projection for drawing.
                    // Sable also reads GameRenderer.getMainCamera() for water masks without Iris.
                    Object previousCamera=ShaderReflection.camera;
                    try {
                        if(!shaders && SableMirrors.present())ShaderReflection.camera=virtual;
                        mc.levelRenderer.prepareCullFrustum(reflectedEye,reflectedView,mainProjectionMatrix);
                        mc.levelRenderer.renderLevel(delta,false,virtual,game,light,reflectedView,projection);
                    } finally {
                        ShaderReflection.camera=previousCamera;
                    }
                } finally {
                    // Even if restoring shader history or closing the scissor fails,
                    // the main camera must regain its render state.
                    try {
                        try { if(shaders)ShaderReflection.end(); }
                        finally { if(clipped!=null)clipped.close(); }
                    } finally {
                        RenderSystem.depthMask(oldDepthMask);
                        mc.smartCull=oldSmartCull;glFrontFace(oldFront);redirect=null;main.bindWrite(true);RenderSystem.setProjectionMatrix(mainProjectionMatrix,com.mojang.blaze3d.vertex.VertexSorting.DISTANCE_TO_ORIGIN);
                        mc.levelRenderer.prepareCullFrustum(eye,mainViewMatrix,mainProjectionMatrix);
                        mc.getEntityRenderDispatcher().prepare(mc.level,camera,mc.crosshairPickEntity);
                    }
                }
            }
        } catch(RuntimeException exception) {
            failed=true;java.util.logging.Logger.getLogger("simply_mirrors").log(java.util.logging.Level.SEVERE,"Mirror reflection disabled for this world after a rendering error",exception);
        } finally { redirect=null;main.bindWrite(true);RenderSystem.setProjectionMatrix(mainProjectionMatrix,com.mojang.blaze3d.vertex.VertexSorting.DISTANCE_TO_ORIGIN); }
    }
    private static boolean visible(MirrorSurface s,float[] vp,Vec3 eye) {
        double[] clip=MirrorMatrices.transform(vp,s.cx-eye.x,s.cy-eye.y,s.cz-eye.z,1);
        return clip[3]>.01&&Math.abs(clip[0])<clip[3]+1.5&&Math.abs(clip[1])<clip[3]+1.5;
    }
    static double distance(MirrorSurface s,Vec3 eye) { double x=s.cx-eye.x,y=s.cy-eye.y,z=s.cz-eye.z;return x*x+y*y+z*z; }
    private static List<MirrorSurface> find(Level level,Vec3 eye) {
        List<MirrorSurface> surfaces=new ArrayList<>();int cx=(int)Math.floor(eye.x/16),cz=(int)Math.floor(eye.z/16);
        for(int x=cx-2;x<=cx+2;x++)for(int z=cz-2;z<=cz+2;z++) {
            if(!level.hasChunk(x,z))continue;
            for(BlockEntity be:level.getChunk(x,z).getBlockEntities().values()) {
                if(!(be instanceof MirrorBlockEntity))continue;BlockPos pos=be.getBlockPos();BlockState state=level.getBlockState(pos);
                if(!(state.getBlock() instanceof MirrorBlock))continue;
                for(MirrorSurface face:MirrorSurface.faces(pos.getX(),pos.getY(),pos.getZ()))
                    if(!(level.getBlockState(new BlockPos(face.x+face.nx,face.y+face.ny,face.z+face.nz)).getBlock() instanceof MirrorBlock))surfaces.add(face);
            }
        }
        surfaces.sort(Comparator.comparingDouble(s->distance(s,eye)));
        return surfaces;
    }
    public static void release() {
        releaseTargets();PLAN.reset();SableMirrors.reset();redirect=null;cached.clear();lastLevel=null;frame=0;failed=false;TEMPORAL.reset();COMPOSITE.close();GlTextureSnapshot.releaseScratch();
    }
    private static float[] array(Matrix4f matrix) { return matrix.get(new float[16]); }
    private static Matrix4f matrix(float[] values) { return new Matrix4f().set(values); }
}
