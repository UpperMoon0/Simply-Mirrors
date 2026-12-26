package com.nstut.simplymirrors.client;
import com.nstut.simplymirrors.math.MirrorMatrices;
import com.nstut.simplymirrors.math.MirrorTemporalHistory;
import com.nstut.simplymirrors.math.CameraUniformOverrides;
import com.nstut.simplymirrors.math.ShaderProgramLocations;
import java.lang.reflect.Method;
import static org.lwjgl.opengl.GL33.*;
/** Optional shader state is render-thread scoped; no loader or shader dependency is required. */
public final class ShaderReflection {
    public static Object camera;
    private static float[] plane,projection;
    private static int suspensions;
    private static CameraUniformOverrides cameraUniforms;
    private static IrisCameraState capturedCamera;
    private static ShaderRenderTargetSnapshot renderTargets;
    private static ReflectionFramebufferParity framebufferParity;
    private static Object updatingCamera;
    // Render-transaction cache; never trust a program ID after shader reload.
    private static final ShaderProgramLocations UNIFORM_LOCATIONS = new ShaderProgramLocations();
    private static final ShaderProgramLocations.Lookup LOCATION_LOOKUP =
            new ShaderProgramLocations.Lookup() {
                public int find(int program, String name) { return glGetUniformLocation(program, name); }
            };
    private static int location(int program, String name) {
        // Iris updates uniforms for the main camera too. Outside a mirror pass
        // program IDs can be recycled on reload before our next begin/end.
        if (cameraUniforms == null) return glGetUniformLocation(program, name);
        return UNIFORM_LOCATIONS.get(program, name, LOCATION_LOOKUP);
    }
    private static final CameraUniformOverrides.Uniforms UNIFORMS = new CameraUniformOverrides.Uniforms() {
        public int currentProgram() { return glGetInteger(GL_CURRENT_PROGRAM); }
        public void bind(int program) { glUseProgram(program); }
        public float[] readFloats(int program, String name, int size) {
            int location=location(program,name); if(location<0)return null;
            float[] value=new float[size]; glGetUniformfv(program,location,value); return value;
        }
        public int[] readInts(int program, String name, int size) {
            int location=location(program,name); if(location<0)return null;
            int[] value=new int[size]; glGetUniformiv(program,location,value); return value;
        }
        public void writeFloats(int program, String name, float[] value) {
            int location=location(program,name);
            if(value.length==16)glUniformMatrix4fv(location,false,value);
            else if(value.length==3)glUniform3f(location,value[0],value[1],value[2]);
            else glUniform1f(location,value[0]);
        }
        public void writeInts(int program, String name, int[] value) {
            glUniform3i(location(program,name),value[0],value[1],value[2]);
        }
    };
    private static Method active;
    private static boolean searched;
    public static boolean terrainRendererPresent() {
        try {Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer",false,ShaderReflection.class.getClassLoader());return true;}
        catch(ClassNotFoundException absent){return false;}
    }
    public static boolean enabled() {
        if (!searched) {
            searched=true;
            for(String name:new String[]{"net.irisshaders.iris.api.v0.IrisApi","net.coderbot.iris.api.v0.IrisApi"}) {
                try {active=Class.forName(name).getMethod("isShaderPackInUse");break;} catch(ReflectiveOperationException ignored) { }
            }
        }
        try {return active!=null && (Boolean)active.invoke(active.getDeclaringClass().getMethod("getInstance").invoke(null));}
        catch(ReflectiveOperationException e) {throw new IllegalStateException("Cannot query shader pipeline",e);}
    }
    public static void begin(float[] perspective,float[] view,double nx,double ny,double nz,double x,double y,double z,Object reflectedCamera,float[] mainView,double[] mainEye,double[] reflectedEye,MirrorTemporalHistory.Pose previous) {
        UNIFORM_LOCATIONS.clear();
        capturedCamera=IrisCameraState.capture();
        cameraUniforms=new CameraUniformOverrides(UNIFORMS,perspective,mainView,view,mainEye,reflectedEye,
                previous.view,previous.projection,previous.mainEye,previous.eye,previous.valid);
        renderTargets=ShaderRenderTargetSnapshot.capture();
        framebufferParity=new ReflectionFramebufferParity();
        if(GlHistoryTextureRedirect.active()) clearIrisSamplers();
        plane=MirrorMatrices.clipPlane(view,nx,ny,nz,x,y,z);
        projection=MirrorMatrices.inverse(perspective);camera=reflectedCamera;suspensions=0;glEnable(GL_CLIP_DISTANCE0);
    }
    public static void end() {
        try { if(cameraUniforms!=null)cameraUniforms.restore(); }
        finally {
            try { if(capturedCamera!=null)capturedCamera.restore(); }
            finally {
                try {
                    try {if(framebufferParity!=null)framebufferParity.close();}
                    finally {
                        boolean redirected = GlHistoryTextureRedirect.active();
                        try { if(renderTargets!=null)renderTargets.close(); }
                        finally { if(redirected)clearIrisSamplers(); }
                    }
                }
                finally {framebufferParity=null;renderTargets=null;cameraUniforms=null;capturedCamera=null;updatingCamera=null;camera=null;plane=null;projection=null;suspensions=0;UNIFORM_LOCATIONS.clear();glDisable(GL_CLIP_DISTANCE0);}
            }
        }
    }
    public static boolean reflecting() { return cameraUniforms!=null; }
    public static boolean discardFinalHistory() {
        return Boolean.getBoolean("simplymirrors.discardFinalHistory") && reflecting()
            && GlHistoryTextureRedirect.active();
    }
    public static void beforeUniforms() {
        if(capturedCamera==null)return;
        // A program first seen in a reflection must initialize previous-frame suppliers
        // from the real camera too. Do not advance Iris's frame counter or suppliers.
        capturedCamera.useMain(); updatingCamera=camera; camera=null;
    }
    public static void afterUniforms() {
        if(capturedCamera!=null){camera=updatingCamera;updatingCamera=null;capturedCamera.useReflected();cameraUniforms.shadows(capturedCamera.shadowView(),capturedCamera.shadowProjection());cameraUniforms.upload();}
        upload();
    }
    public static boolean suspend() {
        boolean enabled=glIsEnabled(GL_CLIP_DISTANCE0);
        suspensions++;glDisable(GL_CLIP_DISTANCE0);return enabled;
    }
    public static void resume(boolean enabled) {
        if(suspensions>0)suspensions--;
        if(enabled)glEnable(GL_CLIP_DISTANCE0);else glDisable(GL_CLIP_DISTANCE0);
    }
    /**
     * Iris can bind or rebuild a gbuffer FBO before its next shader-uniform
     * callback. Repair that FBO at the attachment/binding boundary so the
     * very first draw and readback never see an invalid split depth/stencil.
     * Only active during a scoped mirrored render; Iris remains optional.
     */
    public static int historyTexture(int texture){return GlHistoryTextureRedirect.map(texture);}
    public static int historyInitializedTexture(int texture){return GlHistoryTextureRedirect.content(texture);}
    public static void beginHistoryStorageSetup(){GlHistoryTextureRedirect.beginStorageSetup();}
    public static void endHistoryStorageSetup(){GlHistoryTextureRedirect.endStorageSetup();}
    public static int historyTextureBinding(int target,int unit,int texture){return GlHistoryTextureRedirect.bind(target,unit,texture);}
    public static int historyCurrentTextureBinding(int texture){
        return GlHistoryTextureRedirect.active()?GlHistoryTextureRedirect.bindCurrent(texture):texture;
    }
    public static int historyImageBinding(int unit,int texture){return GlHistoryTextureRedirect.bindImage(unit,texture);}
    private static void clearIrisSamplers() {
        try {Class.forName("net.irisshaders.iris.gl.program.ProgramSamplers").getMethod("clearActiveSamplers").invoke(null);}
        catch(ReflectiveOperationException failure){throw new IllegalStateException("Cannot reset Iris sampler bindings",failure);}
    }
    public static void historyFramebufferBound(int framebuffer){GlHistoryTextureRedirect.boundFramebuffer(framebuffer);}
    public static void onIrisFramebufferBound(int framebuffer) {
        if(framebufferParity==null || framebuffer<=0) return;
        int oldDraw=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        try {
            if(oldDraw!=framebuffer) glBindFramebuffer(GL_DRAW_FRAMEBUFFER,framebuffer);
            framebufferParity.repairBoundDrawFramebuffer();
        } finally {
            if(oldDraw!=framebuffer) glBindFramebuffer(GL_DRAW_FRAMEBUFFER,oldDraw);
        }
    }
    private static boolean cloudRayReported;
    private static boolean blurRejectionReported, centerReuseReported;
    public static int beginReflectionBlurPass() {
        boolean center=Boolean.getBoolean("simplymirrors.shaderReflectionCenterReuse");
        boolean rejection=Boolean.getBoolean("simplymirrors.shaderReflectionBlurRejection");
        if (MirrorRenderer.redirect==null || center==rejection) return -1;
        int program=glGetInteger(GL_CURRENT_PROGRAM);
        if(program==0)return -1;
        int uniform=location(program,center?"simplymirrors_ReflectionCenterReuse":"simplymirrors_ReflectionBlurRejection");
        if(uniform<0 || !baseLevelSampler(program,"colortex7")
                || (center && !baseLevelSampler(program,"colortex4"))) return -1;
        glUniform1i(uniform,1);
        if(center && !centerReuseReported) {
            System.out.println("SIMPLY_MIRRORS_REFLECTION_CENTER_REUSE_ACTIVE");
            centerReuseReported=true;
        } else if(!center && !blurRejectionReported) {
            System.out.println("SIMPLY_MIRRORS_REFLECTION_BLUR_REJECTION_ACTIVE");
            blurRejectionReported=true;
        }
        return uniform;
    }
    private static boolean baseLevelSampler(int program,String name) {
        int samplerLocation=location(program,name);
        if(samplerLocation<0)return false;
        int unit=glGetUniformi(program,samplerLocation);
        int sampler=glGetIntegeri(GL_SAMPLER_BINDING,unit);
        boolean anisotropic=org.lwjgl.opengl.GL.getCapabilities().GL_EXT_texture_filter_anisotropic;
        int activeTexture=glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0+unit);
        try {
            if(glGetInteger(GL_TEXTURE_BINDING_2D)==0)return false;
            int filter, magnification;
            if(sampler!=0) {
                filter=glGetSamplerParameteri(sampler,GL_TEXTURE_MIN_FILTER);
                magnification=glGetSamplerParameteri(sampler,GL_TEXTURE_MAG_FILTER);
                if(anisotropic && glGetSamplerParameterf(sampler,0x84FE)>1.0f)return false;
            } else {
                filter=glGetTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER);
                magnification=glGetTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER);
                if(anisotropic && glGetTexParameterf(GL_TEXTURE_2D,0x84FE)>1.0f)return false;
            }
            // Matching non-mip, non-anisotropic filters make LOD differences immaterial.
            return (filter==GL_LINEAR || filter==GL_NEAREST) && filter==magnification;
        } finally { glActiveTexture(activeTexture); }
    }
    public static int beginCloudPass() {
        if (MirrorRenderer.redirect==null || !Boolean.getBoolean("simplymirrors.shaderCloudOcclusion")) return -1;
        int program=glGetInteger(GL_CURRENT_PROGRAM);
        if(program==0)return -1;
        int uniform=location(program,"simplymirrors_CloudOcclusion");
        if(uniform>=0) {
            glUniform1i(uniform,1);
            if(!cloudRayReported) {
                System.out.println("SIMPLY_MIRRORS_CLOUD_RAY_EXIT_ACTIVE");
                cloudRayReported=true;
            }
        }
        return uniform;
    }
    /** Own injected uniform is false for the main camera and restored after each quad. */
    private static boolean zeroDensityActiveLogged;
    public static int beginVolumetricPass() {
        if (MirrorRenderer.redirect==null ||
                !(Boolean.getBoolean("simplymirrors.shaderVolumetricWeightReuse") ||
                  Boolean.getBoolean("simplymirrors.shaderVolumetricShadowRay") ||
                  Boolean.getBoolean("simplymirrors.shaderVolumetricZeroDensity"))) return -1;
        boolean zeroDensity=Boolean.getBoolean("simplymirrors.shaderVolumetricZeroDensity");
        if(zeroDensity && !PinnedShaderRegionProfile.eligible()) return -1;
        int program=glGetInteger(GL_CURRENT_PROGRAM);
        if(program==0)return -1;
        int location=location(program,"simplymirrors_VolumetricReflection");
        if(location>=0) {
            glUniform1i(location,1);
            if(zeroDensity && !zeroDensityActiveLogged && Boolean.getBoolean("simplymirrors.gpuProfile")) {
                zeroDensityActiveLogged=true;
                System.out.println("SIMPLY_MIRRORS_VOLUMETRIC_ZERO_DENSITY_ACTIVE program=composite1");
            }
        }
        return location;
    }
    public static void endVolumetricPass(int location) {
        if(location>=0)glUniform1i(location,0);
    }
    public static void upload() {
        // Iris reuses Minecraft depth but can retain a distinct packed stencil
        // attachment. Normalize unsupported reflection-only FBOs before drawing.
        if(framebufferParity!=null)framebufferParity.repairBoundDrawFramebuffer();
        int program=glGetInteger(GL_CURRENT_PROGRAM);
        if(program==0)return;
        int location=location(program,"simplymirrors_ClipPlane");
        // Unpatched sky/fallback programs do not define gl_ClipDistance.
        // Re-enable it when a transformed world program is bound again.
        boolean clip=plane!=null && suspensions==0 && location>=0;
        if(plane!=null){if(clip)glEnable(GL_CLIP_DISTANCE0);else glDisable(GL_CLIP_DISTANCE0);}
        if(location<0)return;
        if(projection!=null){int matrix=location(program,"simplymirrors_InverseProjection");if(matrix>=0)glUniformMatrix4fv(matrix,false,projection);}
        if(clip)glUniform4f(location,plane[0],plane[1],plane[2],plane[3]);
        else glUniform4f(location,0,0,0,1);
    }
}
