package com.nstut.simplymirrors.client;

import com.nstut.simplymirrors.math.MirrorMatrices;
import com.nstut.simplymirrors.math.MirrorSurface;
import com.nstut.simplymirrors.math.MirrorOptions;
import com.nstut.simplymirrors.math.ReflectionPlan;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import com.nstut.simplymirrors.math.MirrorGeometry;
import com.nstut.simplymirrors.math.MirrorPatch;
import com.nstut.simplymirrors.math.MirrorFaceSet;
import org.lwjgl.BufferUtils;
import java.nio.FloatBuffer;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import static org.lwjgl.opengl.GL33.*;

/** Projectively samples the reflection at its screen-space location, retaining the world's depth test. */
public final class GlMirrorComposite implements AutoCloseable {
    private int program, styled, vao, vbo;
    private final int[] queries=new int[12];
    private final ByteBuffer colorMask=BufferUtils.createByteBuffer(4);
    private int issued;
    public long hiddenViews, pendingViews;

    /** Probe only the current frame's main depth. Never wait for a result or
     * use old visibility after a camera move, block update or shader change.
     * The caller binds the same single-color destination used for compositing.
     */
    public void probe(List<ReflectionPlan.Step> steps,int width,int height) {
        issued=0;
        if(!org.lwjgl.opengl.GL.getCapabilities().OpenGL33 ||
                glGetQueryi(GL_SAMPLES_PASSED,GL_CURRENT_QUERY)!=0 ||
                glGetQueryi(GL_ANY_SAMPLES_PASSED,GL_CURRENT_QUERY)!=0 ||
                glIsEnabled(GL_SCISSOR_TEST) || glIsEnabled(GL_STENCIL_TEST))return;
        glGetBooleani_v(GL_COLOR_WRITEMASK,0,colorMask);
        try {
            glColorMaski(0,false,false,false,false);
            for(ReflectionPlan.Step step:steps) {
                ReflectionPlan.View pass=step.camera;
                if(step.composite || pass.depth!=0 || issued==queries.length)continue;
                if(queries[issued]==0)queries[issued]=glGenQueries();
                double[] eye=pass.parent.eye;
                glBeginQuery(GL_ANY_SAMPLES_PASSED,queries[issued]);
                try {
                    drawMergedBatch(0,width,height,pass.parent.vp,eye[0],eye[1],eye[2],pass.faces);
                } finally { glEndQuery(GL_ANY_SAMPLES_PASSED); }
                issued++;
            }
        } finally {
            glColorMaski(0,colorMask.get(0)!=0,colorMask.get(1)!=0,colorMask.get(2)!=0,colorMask.get(3)!=0);
        }
    }
    public boolean hidden(int index) {
        if(index<0 || index>=issued)return false;
        if(glGetQueryObjecti(queries[index],GL_QUERY_RESULT_AVAILABLE)==0) {
            pendingViews++;
            return false;
        }
        if(glGetQueryObjecti(queries[index],GL_QUERY_RESULT)!=0)return false;
        hiddenViews++;
        return true;
    }

    /** Persistent direct staging allocation: grow only when an unusually fragmented scene needs it. */
    private FloatBuffer staging;
    private final double[] corners=new double[12];
    private long nativeAllocationBytes;
    /** Per-plane LRU: compare exact face coordinates, independent of camera order. */
    private final Map<String,CachedMesh> meshes=new LinkedHashMap<String,CachedMesh>(16,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,CachedMesh> eldest) {
            return size()>12;
        }
    };
    private static final class CachedMesh {
        final MirrorFaceSet faces;
        final List<MirrorPatch> patches;
        CachedMesh(List<MirrorSurface> surfaces,List<MirrorPatch> patches) {
            this.faces=new MirrorFaceSet(surfaces);
            this.patches=patches;
        }
        boolean matches(List<MirrorSurface> surfaces) { return faces.matches(surfaces); }
    }
    private long meshCacheHits,meshCacheBuilds;
    public long meshCacheHits() { return meshCacheHits; }
    public long meshCacheBuilds() { return meshCacheBuilds; }
    public long nativeVertexAllocationBytes() { return nativeAllocationBytes; }
    private FloatBuffer vertices(int floats,boolean persistent) {
        if(!persistent) {
            nativeAllocationBytes+=(long)floats*Float.BYTES;
            return BufferUtils.createFloatBuffer(floats);
        }
        if(staging==null||staging.capacity()<floats) {
            int capacity=staging==null?128:staging.capacity();
            while(capacity<floats)capacity=Math.max(floats,capacity*2);
            staging=BufferUtils.createFloatBuffer(capacity);
            nativeAllocationBytes+=(long)capacity*Float.BYTES;
        }
        staging.clear();
        return staging;
    }
    private static final int[] TRIANGLE_INDICES = {0,1,2,0,2,3};
    /** Compatibility path retained for the baseline benchmark. */
    public void draw(int texture,int width,int height,float[] viewProjection,double eyeX,double eyeY,double eyeZ,MirrorSurface surface) {
        drawBatch(texture,width,height,viewProjection,eyeX,eyeY,eyeZ,Collections.singletonList(surface));
    }
    /** Compatibility path: one draw per plane, with an individual quad per face. */
    public void drawBatch(int texture,int width,int height,float[] viewProjection,double eyeX,double eyeY,double eyeZ,List<MirrorSurface> surfaces) {
        drawGeometry(texture,width,height,viewProjection,eyeX,eyeY,eyeZ,surfaces,false,null);
    }
    private int warped,hybridProgram,sceneColor,sceneDepth,sceneW,sceneH;
    private float[] warp,screen;
    private MirrorSurface normal;
    public long hybridFrames;

    public void releaseScene() {
        if(sceneColor!=0)glDeleteTextures(sceneColor);
        if(sceneDepth!=0)glDeleteTextures(sceneDepth);
        sceneColor=sceneDepth=sceneW=sceneH=0;
    }

    private static int attachment(int w,int h,boolean depth) {
        int id=glGenTextures();
        glBindTexture(GL_TEXTURE_2D,id);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glTexImage2D(GL_TEXTURE_2D,0,depth?GL_DEPTH_COMPONENT24:GL_RGBA8,w,h,0,
                depth?GL_DEPTH_COMPONENT:GL_RGBA,depth?GL_UNSIGNED_INT:GL_UNSIGNED_BYTE,0L);
        return id;
    }

    /** Snapshot before compositing. Never sample a live draw attachment. */
    private static final double DEPTH_BIAS=.00001;
    private float[] parentClip;

    // Iris preserves the original projection. Clip the nested tile without changing its depth.
    void drawClipped(int texture,int w,int h,float[] vp,double x,double y,double z,
                     List<MirrorSurface> faces,MirrorOptions options,MirrorSurface parent) {
        parentClip=MirrorMatrices.clipPlane(vp,parent.worldNx,parent.worldNy,parent.worldNz,
                parent.cx-x,parent.cy-y,parent.cz-z);
        // The vertex buffer subtracts w * DEPTH_BIAS from z. Undo that shift for clipping only.
        parentClip[3]+=(float)(parentClip[2]*DEPTH_BIAS);
        try {
            drawMergedBatch(texture,w,h,vp,x,y,z,faces,options);
        } finally {
            parentClip=null;
        }
    }

    public void drawView(int texture,int w,int h,float[] vp,double x,double y,double z,
                         List<MirrorSurface> faces,MirrorOptions options,float[] map,boolean hybrid) {
        if(!hybrid && map==null) {
            drawMergedBatch(texture,w,h,vp,x,y,z,faces,options);
            return;
        }
        int active=glGetInteger(GL_ACTIVE_TEXTURE),read=glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int[] tex=new int[2],sampler=new int[2];
        int bound=0;
        boolean samplers=org.lwjgl.opengl.GL.getCapabilities().OpenGL33||org.lwjgl.opengl.GL.getCapabilities().GL_ARB_sampler_objects;
        try {
            warp=map;
            if(hybrid && (long)w*h*8<=(64L<<20) && glGetInteger(GL_SAMPLES)==0 &&
                    glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING)==0) {
                glBindFramebuffer(GL_READ_FRAMEBUFFER,glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
                if(glGetInteger(GL_READ_BUFFER)!=GL_NONE && glGetFramebufferAttachmentParameteri(GL_READ_FRAMEBUFFER,
                        glGetInteger(GL_READ_FRAMEBUFFER_BINDING)==0?GL_DEPTH:GL_DEPTH_ATTACHMENT,
                        GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE)>0) {
                    if(w!=sceneW||h!=sceneH)releaseScene();
                    for(int i=0;i<2;i++) {
                        glActiveTexture(GL_TEXTURE1+i);
                        tex[i]=glGetInteger(GL_TEXTURE_BINDING_2D);
                        if(samplers) {
                            sampler[i]=glGetInteger(GL_SAMPLER_BINDING);
                            glBindSampler(i+1,0);
                        }
                        bound++;
                        if(i==0 && sceneColor==0)sceneColor=attachment(w,h,false);
                        if(i==1 && sceneDepth==0)sceneDepth=attachment(w,h,true);
                        glBindTexture(GL_TEXTURE_2D,i==0?sceneColor:sceneDepth);
                        glCopyTexSubImage2D(GL_TEXTURE_2D,0,0,0,0,0,w,h);
                    }
                    sceneW=w;sceneH=h;screen=vp;normal=faces.get(0);hybridFrames++;
                }
            }
            drawMergedBatch(texture,w,h,vp,x,y,z,faces,options);
        } finally {
            warp=screen=null;normal=null;
            for(int i=0;i<bound;i++) {
                glActiveTexture(GL_TEXTURE1+i);
                glBindTexture(GL_TEXTURE_2D,tex[i]);
                if(samplers)glBindSampler(i+1,sampler[i]);
            }
            glActiveTexture(active);
            glBindFramebuffer(GL_READ_FRAMEBUFFER,read);
        }
    }

    private static int reconstruction(boolean hybrid) {
        String vs="#version 150\nin vec4 Position;uniform mat4 Warp;out vec4 prior;"+
                "void main(){gl_Position=Position;prior=Warp*Position;}";
        String march="uniform sampler2D Scene,Depth;uniform mat4 VP,Inv;uniform vec3 N;"+
                "vec3 pointAt(vec2 uv,float z){vec4 p=Inv*vec4(uv*2.-1.,z*2.-1.,1.);return p.xyz/p.w;}"+
                "vec4 resolve(vec4 planar){vec3 start=pointAt(gl_FragCoord.xy/Size,gl_FragCoord.z);"+
                "vec3 dir=reflect(normalize(start),N);"+
                "for(int i=1;i<=24;i++){float t=.03*float(i*i);vec3 q=start+dir*t;vec4 c=VP*vec4(q,1.);"+
                "if(c.w<=0.)break;vec2 uv=c.xy/c.w*.5+.5;"+
                "if(any(lessThan(uv,vec2(.005)))||any(greaterThan(uv,vec2(.995))))break;"+
                "float d=textureLod(Depth,uv,0.).r;if(d>=.999999)continue;vec3 hit=pointAt(uv,d);"+
                "if(dot(hit-start,N)<.04)continue;float gap=length(q)-length(hit);"+
                "if(gap>=0.&&gap<.05+.025*t)return textureLod(Scene,uv,0.);"+
                "if(gap>.05+.025*t)break;}return planar;}";
        return link(vs,"#version 150\nuniform sampler2D Reflection;uniform vec2 Size;in vec4 prior;out vec4 FragColor;"+
                (hybrid?march:"vec4 resolve(vec4 p){return p;}")+
                "void main(){FragColor=resolve(texture(Reflection,prior.xy/prior.w*.5+.5));}");
    }

    private static final float[] IDENTITY={1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1};
    /** Different finishes share the same world render. Only the final glass mask differs. */
    public void drawMergedBatch(int texture,int width,int height,float[] vp,double x,double y,double z,
                                List<MirrorSurface> faces,MirrorOptions settings) {
        if(settings.isPlain()) {
            drawMergedBatch(texture,width,height,vp,x,y,z,faces);
            return;
        }
        Map<MirrorOptions.Finish,List<MirrorSurface>> batches=new LinkedHashMap<>();
        for(MirrorSurface face:faces)
            batches.computeIfAbsent(settings.finish(face),f->new ArrayList<>()).add(face);
        for(Map.Entry<MirrorOptions.Finish,List<MirrorSurface>> batch:batches.entrySet()) {
            MirrorOptions.Finish finish=batch.getKey();
            if(finish.disabled())continue;
            if(finish.shape==0 && finish.rim==0)
                drawMergedBatch(texture,width,height,vp,x,y,z,batch.getValue());
            else drawGeometry(texture,width,height,vp,x,y,z,batch.getValue(),true,finish);
        }
    }
    /** Merge adjacent unit faces into exact rectangle coverage; retain the full-resolution texture. */
    public void drawMergedBatch(int texture,int width,int height,float[] viewProjection,double eyeX,double eyeY,double eyeZ,List<MirrorSurface> surfaces) {
        if(surfaces.size()<16 || surfaces.get(0).moving()) {
            drawGeometry(texture,width,height,viewProjection,eyeX,eyeY,eyeZ,surfaces,true,null);
        } else {
            String key=surfaces.get(0).planeKey();
            CachedMesh cached=meshes.get(key);
            if(cached==null||!cached.matches(surfaces)) {
                cached=new CachedMesh(surfaces,MirrorPatch.merge(surfaces));
                meshes.put(key,cached);
                meshCacheBuilds++;
            } else {
                meshCacheHits++;
            }
            drawGeometry(texture,width,height,viewProjection,eyeX,eyeY,eyeZ,cached.patches,true,null);
        }
    }
    private void drawGeometry(int texture,int width,int height,float[] viewProjection,double eyeX,double eyeY,double eyeZ,List<? extends MirrorGeometry> surfaces,boolean persistent,MirrorOptions.Finish finish) {
        if(surfaces.isEmpty())return;
        if(program==0) initialize();
        int oldProgram=glGetInteger(GL_CURRENT_PROGRAM),oldVao=glGetInteger(GL_VERTEX_ARRAY_BINDING),oldBuffer=glGetInteger(GL_ARRAY_BUFFER_BINDING);
        int oldActive=glGetInteger(GL_ACTIVE_TEXTURE);glActiveTexture(GL_TEXTURE0);int oldTexture=glGetInteger(GL_TEXTURE_BINDING_2D);
        boolean samplers=org.lwjgl.opengl.GL.getCapabilities().OpenGL33||org.lwjgl.opengl.GL.getCapabilities().GL_ARB_sampler_objects;
        int oldSampler=samplers?glGetInteger(GL_SAMPLER_BINDING):0;
        if(samplers)glBindSampler(0,0);
        boolean depth=glIsEnabled(GL_DEPTH_TEST),cull=glIsEnabled(GL_CULL_FACE),blend=glIsEnabled(GL_BLEND);
        boolean depthMask=glGetBoolean(GL_DEPTH_WRITEMASK);int depthFunc=glGetInteger(GL_DEPTH_FUNC);
        boolean clipEnabled=glIsEnabled(GL_CLIP_DISTANCE0);
        boolean needsClip=parentClip!=null;
        try {
            // A caller may already use clip distance 0. Only nested tiles have a valid parent plane.
            if(clipEnabled!=needsClip)set(GL_CLIP_DISTANCE0,needsClip);
            FloatBuffer vertices=vertices(Math.multiplyExact(surfaces.size(),24),persistent);
            for(MirrorGeometry surface:surfaces) {
                surface.writeCorners(corners);
                for(int index:TRIANGLE_INDICES) {
                    int at=index*3;
                    double x=corners[at]-eyeX,y=corners[at+1]-eyeY,z=corners[at+2]-eyeZ;
                    double cx=viewProjection[0]*x+viewProjection[4]*y+viewProjection[8]*z+viewProjection[12];
                    double cy=viewProjection[1]*x+viewProjection[5]*y+viewProjection[9]*z+viewProjection[13];
                    double cz=viewProjection[2]*x+viewProjection[6]*y+viewProjection[10]*z+viewProjection[14];
                    double cw=viewProjection[3]*x+viewProjection[7]*y+viewProjection[11]*z+viewProjection[15];
                    vertices.put((float)cx).put((float)cy).put((float)(cz-cw*DEPTH_BIAS)).put((float)cw);
                }
            }
            vertices.flip();glEnable(GL_DEPTH_TEST);glDepthFunc(GL_LEQUAL);glDepthMask(false);glDisable(GL_CULL_FACE);glDisable(GL_BLEND);
            if(finish!=null && styled==0)styled=shapedProgram();
            int active=finish==null?program:styled;
            if(screen!=null) {
                if(hybridProgram==0)hybridProgram=reconstruction(true);
                active=hybridProgram;
            } else if(warp!=null) {
                if(warped==0)warped=reconstruction(false);
                active=warped;
            }
            glUseProgram(active);
            if(parentClip!=null)
                glUniform4f(glGetUniformLocation(active,"ParentPlane"),parentClip[0],parentClip[1],
                        parentClip[2],parentClip[3]);
            if(screen!=null || warp!=null)
                glUniformMatrix4fv(glGetUniformLocation(active,"Warp"),false,warp==null?IDENTITY:warp);
            if(screen!=null) {
                glUniformMatrix4fv(glGetUniformLocation(active,"VP"),false,screen);
                glUniformMatrix4fv(glGetUniformLocation(active,"Inv"),false,MirrorMatrices.inverse(screen));
                glUniform3f(glGetUniformLocation(active,"N"),(float)normal.worldNx,(float)normal.worldNy,(float)normal.worldNz);
                glUniform1i(glGetUniformLocation(active,"Scene"),1);
                glUniform1i(glGetUniformLocation(active,"Depth"),2);
            }
            glUniform1i(glGetUniformLocation(active,"Reflection"),0);glUniform2f(glGetUniformLocation(active,"Size"),width,height);
            if(finish!=null) {
                glUniform1i(glGetUniformLocation(active,"Shape"),finish.shape);
                glUniform1f(glGetUniformLocation(active,"Rim"),finish.rim);
                int rgb=finish.color;
                glUniform3f(glGetUniformLocation(active,"Metal"),(rgb>>16)/255f,((rgb>>8)&255)/255f,(rgb&255)/255f);
            }
            glBindTexture(GL_TEXTURE_2D,texture);glBindVertexArray(vao);glBindBuffer(GL_ARRAY_BUFFER,vbo);glBufferData(GL_ARRAY_BUFFER,vertices,GL_STREAM_DRAW);
            glDrawArrays(GL_TRIANGLES,0,Math.multiplyExact(surfaces.size(),6));
        } finally {
            if(clipEnabled!=needsClip)set(GL_CLIP_DISTANCE0,clipEnabled);
            glBindBuffer(GL_ARRAY_BUFFER,oldBuffer);glBindVertexArray(oldVao);glUseProgram(oldProgram);
            glBindTexture(GL_TEXTURE_2D,oldTexture);if(samplers)glBindSampler(0,oldSampler);glActiveTexture(oldActive);glDepthMask(depthMask);glDepthFunc(depthFunc);
            set(GL_DEPTH_TEST,depth);set(GL_CULL_FACE,cull);set(GL_BLEND,blend);
        }
    }
    private static void set(int state,boolean enabled) { if(enabled)glEnable(state);else glDisable(state); }
    private void initialize() {
        program=plainProgram();
        int oldVao=glGetInteger(GL_VERTEX_ARRAY_BINDING),oldBuffer=glGetInteger(GL_ARRAY_BUFFER_BINDING);
        try {
            vao=glGenVertexArrays();vbo=glGenBuffers();glBindVertexArray(vao);glBindBuffer(GL_ARRAY_BUFFER,vbo);
            glVertexAttribPointer(0,4,GL_FLOAT,false,16,0L);glEnableVertexAttribArray(0);
        } finally { glBindBuffer(GL_ARRAY_BUFFER,oldBuffer);glBindVertexArray(oldVao); }
    }
    private static final String TILE_VERTEX="#version 150\nin vec4 Position;uniform vec4 ParentPlane;";
    private static final String TILE_POSITION="gl_Position=Position;gl_ClipDistance[0]=dot(Position,ParentPlane);}";
    private static int plainProgram() {
        return link(TILE_VERTEX+"void main(){"+TILE_POSITION,
                "#version 150\nuniform sampler2D Reflection;uniform vec2 Size;out vec4 FragColor;void main(){FragColor=texture(Reflection,gl_FragCoord.xy/Size);}");
    }
    private static int shapedProgram() {
        // The two triangles always use corner order 012,023. Derive tile UV
        // in the shader without widening the persistent screen-space buffer.
        return link(TILE_VERTEX+"out vec2 uv;"+
                "void main(){int i=gl_VertexID%6;uv=vec2(i==1||i==2||i==4,i==2||i>=4);"+TILE_POSITION,
                "#version 150\n"+
                "uniform sampler2D Reflection;uniform vec2 Size;uniform int Shape;uniform float Rim;"+
                "uniform vec3 Metal;in vec2 uv;out vec4 FragColor;"+
                "void main(){vec2 p=uv*2.-1.;vec2 a=abs(p);float d=max(a.x,a.y);"+
                "if(Shape==1)d=length(p);"+
                "if(Shape==2&&p.y>0.)d=length(p);"+
                "if(Shape==3)d=a.x+a.y;"+
                "if(Shape==4)d=max(d,.70710678*(a.x+a.y));"+
                "if(d>1.)discard;"+
                "if(Rim>0.&&d>1.-2.*Rim){float bevel=(1.-d)/Rim;"+
                "FragColor=vec4(Metal*(.68+.38*(1.-abs(bevel-1.))+.13*p.y),1.);return;}"+
                "FragColor=texture(Reflection,gl_FragCoord.xy/Size);}");
    }
    private static int link(String vs,String fs) {
        int vertex=shader(GL_VERTEX_SHADER,vs),fragment=0;
        try {
            fragment=shader(GL_FRAGMENT_SHADER,fs);
            int id=glCreateProgram();
            glAttachShader(id,vertex);glAttachShader(id,fragment);
            glBindAttribLocation(id,0,"Position");glLinkProgram(id);
            if(glGetProgrami(id,GL_LINK_STATUS)==GL_FALSE) {
                String log=glGetProgramInfoLog(id);
                glDeleteProgram(id);
                throw new IllegalStateException(log);
            }
            return id;
        } finally {
            glDeleteShader(vertex);
            if(fragment!=0)glDeleteShader(fragment);
        }
    }
    private static int shader(int type,String source) {
        int shader=glCreateShader(type);glShaderSource(shader,source);glCompileShader(shader);
        if(glGetShaderi(shader,GL_COMPILE_STATUS)==GL_FALSE) {String log=glGetShaderInfoLog(shader);glDeleteShader(shader);throw new IllegalStateException(log);}return shader;
    }
    @Override public void close() {
        for(int i=0;i<queries.length;i++) {
            if(queries[i]!=0)glDeleteQueries(queries[i]);
            queries[i]=0;
        }
        issued=0;
        releaseScene();
        if(warped!=0)glDeleteProgram(warped);
        if(hybridProgram!=0)glDeleteProgram(hybridProgram);
        warped=hybridProgram=0;
        if(vbo!=0)glDeleteBuffers(vbo);if(vao!=0)glDeleteVertexArrays(vao);if(program!=0)glDeleteProgram(program);if(styled!=0)glDeleteProgram(styled);vbo=vao=program=styled=0;staging=null;meshes.clear(); }
}
