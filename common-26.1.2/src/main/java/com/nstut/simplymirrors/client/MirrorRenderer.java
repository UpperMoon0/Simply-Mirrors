package com.nstut.simplymirrors.client;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.*;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.nstut.simplymirrors.block.*;
import com.nstut.simplymirrors.math.*;
import com.nstut.simplymirrors.client.mixin.*;
import net.minecraft.client.*;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.state.level.*;
import net.minecraft.core.*;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import java.util.*;
import static org.lwjgl.opengl.GL33.*;

/** Planar reflections on the 26.1.2 extracted-state renderer. OpenGL compositor, no portal runtime. */
public final class MirrorRenderer {
    public static RenderTarget redirect;
    static int redirectColorTextureId() { return ((GlTexture)redirect.getColorTexture()).glId(); }
    public static long completedPasses;
    public static Matrix4fc reflectionProjection;
    public static final Matrix4f mainProjection=new Matrix4f();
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
    private static ProjectionMatrixBuffer projectionBuffer;
    private static final GlMirrorComposite COMPOSITE=new GlMirrorComposite();
    private static Level lastLevel;
    private static List<MirrorSurface> cached=new ArrayList<>();
    private static int frame,compositeFbo;
    private static boolean failed;
    private static final MirrorTemporalHistory TEMPORAL=new MirrorTemporalHistory();
    private MirrorRenderer() { }

    public static void render(GraphicsResourceAllocator allocator,DeltaTracker delta,CameraRenderState camera,
            Matrix4fc mainViewMatrix,GpuBufferSlice fog,Vector4f color,boolean sky) {
        if(redirect!=null)return;
        Minecraft mc=Minecraft.getInstance();
        if(mc.level==null||mc.player==null)return;
        RenderTarget main=mc.getMainRenderTarget();
        if(!(main.getColorTexture() instanceof GlTexture))return;
        if(mc.level!=lastLevel) { release();lastLevel=mc.level; }
        Vec3 eye=camera.pos;
        if(frame++%20==0)cached=find(mc.level,eye);
        float partial=delta.getGameTimeDeltaPartialTick(false);
        Matrix4f savedView=new Matrix4f(mainViewMatrix);
        // Use the exact world projection captured before the GPU upload.
        Matrix4f savedProjection=new Matrix4f(camera.projectionMatrix);
        Matrix4f renderedProjection=new Matrix4f(mainProjection);
        float[] view=savedView.get(new float[16]),proj=renderedProjection.get(new float[16]);
        MirrorTemporalHistory.Frame priorFrame=TEMPORAL.advance(view,proj,eye.x,eye.y,eye.z);
        if(cached.isEmpty()||failed)return;
        BlockPos.MutableBlockPos queryPos=new BlockPos.MutableBlockPos();
        MirrorOptions settings=MirrorOptions.read();
        if(settings!=options) { PLAN.reset();releaseTargets();options=settings; }
        List<ReflectionPlan.Step> steps=PLAN.build(cached,s -> {
                    if(settings.finish(s).disabled())return false;
                    BlockState state=mc.level.getBlockState(queryPos.set(s.x,s.y,s.z));
                    return state.getBlock() instanceof MirrorBlock
                        && !(mc.level.getBlockState(queryPos.set(s.x+s.nx,s.y+s.ny,s.z+s.nz)).getBlock() instanceof MirrorBlock);
                },view,proj,eye.x,eye.y,eye.z,mc.gameRenderer.getMainCamera().yRot(),mc.gameRenderer.getMainCamera().xRot(),
                main.width,main.height,settings.planes,settings.depth,settings.budget);
        if(steps.isEmpty())return;
        float[][] depthVP=new float[ReflectionPlan.MAX_DEPTH+1][];
        LevelRendererAccessor access=(LevelRendererAccessor)mc.levelRenderer;
        LevelRenderState state=access.simplymirrors$state();
        GpuBufferSlice savedProj=RenderSystem.getProjectionMatrixBuffer(),savedFog=RenderSystem.getShaderFog();
        ProjectionType savedType=RenderSystem.getProjectionType();
        GpuBuffer savedGlobals=RenderSystem.getGlobalSettingsUniform();
        boolean oldSmartCull=mc.smartCull;
        boolean sodium=ShaderReflection.terrainRendererPresent();
        var visible=mc.levelRenderer.getVisibleSections();
        var savedVisible=new ArrayList<>(visible);
        try {
            boolean experiment=settings.cache||settings.reproject||settings.lod||settings.hybrid;
            boolean shaderMode=experiment && ShaderReflection.enabled();
            // Keep native dimensions. Vanilla entity passes can restore the window viewport.
            if(targets[0]!=null && (targets[0].width!=main.width || targets[0].height!=main.height))releaseTargets();
            boolean reuse=false;
            if(projectionBuffer==null)projectionBuffer=new ProjectionMatrixBuffer("Simply Mirrors projection");
            if(settings.occlusion) {
                int oldDraw=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
                if(compositeFbo==0)compositeFbo=glGenFramebuffers();
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER,compositeFbo);
                try {
                    glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,((GlTexture)main.getColorTexture()).glId(),0);
                    glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,GL_TEXTURE_2D,((GlTexture)main.getDepthTexture()).glId(),0);
                    if(glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new IllegalStateException("Mirror composite framebuffer incomplete");
                    glViewport(0,0,main.width,main.height);
                    COMPOSITE.probe(steps,main.width,main.height);
                } finally { glBindFramebuffer(GL_DRAW_FRAMEBUFFER,oldDraw); }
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
                if(targets[depth]==null)targets[depth]=new TextureTarget("Simply Mirrors reflection",main.width,main.height,true);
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
                    int oldDraw=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
                    if(compositeFbo==0)compositeFbo=glGenFramebuffers();
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER,compositeFbo);
                    try {
                        glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,((GlTexture)destination.getColorTexture()).glId(),0);
                        glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,GL_TEXTURE_2D,((GlTexture)destination.getDepthTexture()).glId(),0);
                        if(glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new IllegalStateException("Mirror composite framebuffer incomplete");
                        glViewport(0,0,main.width,main.height);
                        COMPOSITE.drawView(((GlTexture)target.getColorTexture()).glId(),main.width,main.height,parentVP,viewer[0],viewer[1],viewer[2],surfaces,settings,REUSE.warp,
                                steps.size()==2 && settings.hybrid && settings.plainView(surfaces) && !RenderSystem.getDevice().isZZeroToOne());
                    } finally { glBindFramebuffer(GL_DRAW_FRAMEBUFFER,oldDraw); }
                    if(depth==0)completedPasses++;else nestedPasses++;
                    continue;
                }
                MirrorSurface s=surfaces.get(0);
                double[] reflected=pass.eye;
                Vec3 reflectedEye=new Vec3(reflected[0],reflected[1],reflected[2]);
                Matrix4f reflectedView=new Matrix4f().set(pass.view);
                boolean shaders=ShaderReflection.enabled();
                Matrix4f projection=shaders?new Matrix4f(renderedProjection):new Matrix4f().set(MirrorMatrices.oblique(proj,reflectedView.get(new float[16]),s.nx,s.ny,s.nz,
                        s.cx-reflected[0],s.cy-reflected[1],s.cz-reflected[2],RenderSystem.getDevice().isZZeroToOne()));
                if(pass.hasChildren())depthVP[depth]=MirrorMatrices.multiply(projection.get(new float[16]),pass.view);
                Camera virtual=new ReflectionCamera(reflectedView);virtual.setLevel(mc.level);virtual.setEntity(mc.getCameraEntity());virtual.update(delta);
                CameraAccessor ca=(CameraAccessor)(Object)virtual;ca.simplymirrors$position(reflectedEye);
                ca.simplymirrors$rotation(pass.yaw,pass.pitch);
                ca.simplymirrors$detached(true);virtual.tick();ca.simplymirrors$frustum(reflectedView,renderedProjection,reflectedEye);
                if(sodium){
                    // Sodium owns its section lists; updating vanilla visibleSections alone has no effect.
                    redirect=target;reflectionProjection=projection;mc.smartCull=false;
                    if(!shaders)mc.levelRenderer.update(virtual);
                }
                // Use loaded section geometry directly: the main camera's occlusion graph may
                // omit a sealed room on the opposite side of the mirror wall.
                visible.clear();
                var area=access.simplymirrors$viewArea();
                if(area!=null)for(var section:area.sections)
                    if(virtual.getCullFrustum().isVisible(section.getBoundingBox()))visible.add(section);
                state.reset();mc.levelRenderer.extractLevel(delta,virtual,partial);virtual.extractRenderState(state.cameraRenderState,partial);
                state.cameraRenderState.viewRotationMatrix.set(reflectedView);state.cameraRenderState.projectionMatrix.set(projection);
                state.weatherRenderState.reset();state.particlesRenderState.reset();
                RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(target.getColorTexture(),0xff9db7ca,target.getDepthTexture(),1.0);
                int oldFront=glGetInteger(GL_FRONT_FACE);
                var mv=RenderSystem.getModelViewStack();mv.pushMatrix();mv.identity();
                ReflectionScissor clipped=null;
                try(GpuBuffer globals=globals(reflectedEye,main.width,main.height,mc,partial)) {
                    redirect=target;
                    clipped=ReflectionScissor.begin(vp,viewer[0],viewer[1],viewer[2],main.width,main.height,surfaces);
                    if(shaders)ShaderReflection.begin(proj,reflectedView.get(new float[16]),s.nx,s.ny,s.nz,s.cx-reflected[0],s.cy-reflected[1],s.cz-reflected[2],virtual,view,new double[]{eye.x,eye.y,eye.z},reflected,pass.history(priorFrame));
                    RenderSystem.setGlobalSettingsUniform(globals);
                    RenderSystem.setProjectionMatrix(projectionBuffer.getBuffer(projection),ProjectionType.PERSPECTIVE);glFrontFace((depth&1)==0?GL_CW:GL_CCW);
                    mc.levelRenderer.renderLevel(allocator,delta,false,state.cameraRenderState,reflectedView,fog,new Vector4f(color),sky,state.chunkSectionsToRender);
                } finally {
                    // Even if restoring shader history or closing the scissor fails,
                    // the main camera must regain its render state.
                    try {
                        try { if(shaders)ShaderReflection.end(); }
                        finally { if(clipped!=null)clipped.close(); }
                    } finally {
                        reflectionProjection=null;
                        glFrontFace(oldFront);redirect=null;mv.popMatrix();
                        RenderSystem.setGlobalSettingsUniform(savedGlobals);RenderSystem.setProjectionMatrix(savedProj,savedType);RenderSystem.setShaderFog(savedFog);
                    }
                }
            }
        } catch(RuntimeException exception) {
            failed=true;java.util.logging.Logger.getLogger("simply_mirrors").log(java.util.logging.Level.SEVERE,"Mirror reflection disabled for this world after a rendering error",exception);
        } finally {
            mc.smartCull=oldSmartCull;reflectionProjection=null;
            visible.clear();visible.addAll(savedVisible);
            redirect=null;RenderSystem.setGlobalSettingsUniform(savedGlobals);RenderSystem.setProjectionMatrix(savedProj,savedType);RenderSystem.setShaderFog(savedFog);
            if(sodium && !ShaderReflection.enabled())mc.levelRenderer.update(mc.gameRenderer.getMainCamera());
            state.reset();mc.levelRenderer.extractLevel(delta,mc.gameRenderer.getMainCamera(),partial);
            mc.gameRenderer.getMainCamera().extractRenderState(state.cameraRenderState,partial);
            state.cameraRenderState.viewRotationMatrix.set(savedView);state.cameraRenderState.projectionMatrix.set(savedProjection);
        }
    }
    /** Terrain draw extraction queries the Camera directly instead of the renderLevel matrix. */
    private static final class ReflectionCamera extends Camera {
        private final Matrix4f reflectedView;
        ReflectionCamera(Matrix4f reflectedView) { this.reflectedView=new Matrix4f(reflectedView); }
        @Override public Matrix4f getViewRotationMatrix(Matrix4f destination) { return destination.set(reflectedView); }
    }
    private static GpuBuffer globals(Vec3 eye,int width,int height,Minecraft mc,float partial) {
        int x=Mth.floor(eye.x),y=Mth.floor(eye.y),z=Mth.floor(eye.z);
        try(MemoryStack stack=MemoryStack.stackPush()) {
            var data=Std140Builder.onStack(stack,GlobalSettingsUniform.UBO_SIZE).putIVec3(x,y,z)
                .putVec3((float)(x-eye.x),(float)(y-eye.y),(float)(z-eye.z)).putVec2(width,height).putFloat(1)
                .putFloat(((mc.level.getGameTime()%24000)+partial)/24000f).putInt(0).putInt(1).get();
            return RenderSystem.getDevice().createBuffer(()->"Simply Mirrors camera",GpuBuffer.USAGE_UNIFORM,data);
        }
    }
    private static double distance(MirrorSurface s,Vec3 eye) {double x=s.cx-eye.x,y=s.cy-eye.y,z=s.cz-eye.z;return x*x+y*y+z*z;}
    private static List<MirrorSurface> find(Level level,Vec3 eye) {
        List<MirrorSurface> out=new ArrayList<>();int cx=(int)Math.floor(eye.x/16),cz=(int)Math.floor(eye.z/16);
        for(int x=cx-2;x<=cx+2;x++)for(int z=cz-2;z<=cz+2;z++) {
            if(!level.hasChunk(x,z))continue;
            for(BlockEntity be:level.getChunk(x,z).getBlockEntities().values()) {
                if(!(be instanceof MirrorBlockEntity))continue;BlockPos pos=be.getBlockPos();BlockState state=level.getBlockState(pos);
                if(!(state.getBlock() instanceof MirrorBlock))continue;
                for(MirrorSurface face:MirrorSurface.faces(pos.getX(),pos.getY(),pos.getZ()))
                    if(!(level.getBlockState(new BlockPos(face.x+face.nx,face.y+face.ny,face.z+face.nz)).getBlock() instanceof MirrorBlock))out.add(face);
            }
        }
        out.sort(Comparator.comparingDouble(s->distance(s,eye)));return out;
    }
    public static void release() {
        releaseTargets();PLAN.reset();if(projectionBuffer!=null)projectionBuffer.close();projectionBuffer=null;
        if(compositeFbo!=0)glDeleteFramebuffers(compositeFbo);compositeFbo=0;COMPOSITE.close();TEMPORAL.reset();GlTextureSnapshot.releaseScratch();redirect=null;cached.clear();lastLevel=null;failed=false;frame=0;
    }
}
