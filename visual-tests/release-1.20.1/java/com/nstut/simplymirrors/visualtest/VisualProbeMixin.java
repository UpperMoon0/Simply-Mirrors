package com.nstut.simplymirrors.visualtest;
import com.nstut.simplymirrors.client.MirrorRenderer;
import com.nstut.simplymirrors.visualsupport.FpsBenchmarkProbe;
import com.nstut.simplymirrors.visualsupport.VisualCapture;
import com.nstut.simplymirrors.visualsupport.VisualScene;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.core.registries.BuiltInRegistries;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.nio.file.*;
import static org.lwjgl.opengl.GL33.*;
@Mixin(Minecraft.class)
public abstract class VisualProbeMixin {
    @Unique private int simplymirrors$frames;
    @Unique private int simplymirrors$mirrorFrames;
    @Unique private int simplymirrors$scene=-1,simplymirrors$sceneFrames;
    @Unique private long simplymirrors$startPasses;
    @Unique private boolean simplymirrors$captured;
    @Unique private boolean simplymirrors$done;
    @Unique private boolean simplymirrors$joining;
    @Unique private String simplymirrors$startupState;

    @Unique private void simplymirrors$recordStartup(Minecraft mc, String phase) throws java.io.IOException {
        if (!Boolean.getBoolean("simplymirrors.fpsBenchmark")) return;
        String state = phase + " screen=" + (mc.screen == null ? "none" : mc.screen.getClass().getName())
                + " overlay=" + (mc.getOverlay() == null ? "none" : mc.getOverlay().getClass().getName());
        if (state.equals(simplymirrors$startupState)) return;
        Path evidence = mc.gameDirectory.toPath().resolve("visual-evidence");
        Files.createDirectories(evidence);
        Files.writeString(evidence.resolve("startup-states.log"), state + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        simplymirrors$startupState = state;
    }

    @Inject(method="runTick",at=@At("TAIL"))
    private void simplymirrors$probe(CallbackInfo ci) throws Exception {
        if(simplymirrors$done)return;Minecraft mc=Minecraft.getInstance();
        if(simplymirrors$frames++==0) {mc.options.onboardAccessibility=false;mc.options.pauseOnLostFocus=false;mc.options.renderDistance().set(java.nio.file.Files.exists(mc.gameDirectory.toPath().resolve("paired-yaw.flag"))?12:4);mc.options.bobView().set(false);mc.options.framerateLimit().set(Boolean.getBoolean("simplymirrors.fpsBenchmark")?260:30);mc.options.hideGui=true;if(Boolean.getBoolean("simplymirrors.fpsBenchmark"))FpsBenchmarkProbe.prepareWindow(mc);else if(Boolean.getBoolean("simplymirrors.visualOffscreen"))GLFW.glfwSetWindowPos(mc.getWindow().getWindow(),-15000,-15000);}
        if(mc.player==null||mc.level==null) {
            boolean quickPlay = Boolean.getBoolean("simplymirrors.fpsBenchmark")
                    && Boolean.getBoolean("simplymirrors.benchmarkQuickPlay");
            simplymirrors$recordStartup(mc, quickPlay ? "quick-play" : simplymirrors$joining ? "connecting" : "startup");
            if (quickPlay) return; // Native Quick Play owns the exact loopback join; never race it.
            if(simplymirrors$frames%300==0)System.out.println("SIMPLY_MIRRORS_VISUAL_STAGE "+(mc.screen==null?"none":mc.screen.getClass().getName()));
            if(mc.getOverlay()==null&&mc.screen instanceof net.minecraft.client.gui.screens.AccessibilityOnboardingScreen)mc.setScreen(new TitleScreen());
            if(!simplymirrors$joining&&mc.getOverlay()==null&&mc.screen instanceof TitleScreen) {
                simplymirrors$joining=true;String port=System.getProperty("simplymirrors.visualPort");String address="127.0.0.1:"+port;
                System.out.println("SIMPLY_MIRRORS_VISUAL_CONNECT "+address);ConnectScreen.startConnecting(new TitleScreen(),mc,ServerAddress.parseString(address),new ServerData("Mirror test",address,false),false);
            }
            return;
        }
        if(Boolean.getBoolean("simplymirrors.fpsBenchmark")) {
            simplymirrors$recordStartup(mc, "joined");
            FpsBenchmarkProbe.tick(mc);return;
        }
        mc.player.getAbilities().flying=true;
        int requested=VisualScene.index(mc.gameDirectory.toPath());
        if(requested<0)return;
        if(requested==6){simplymirrors$done=true;mc.stop();return;}
        if(requested!=simplymirrors$scene){simplymirrors$scene=requested;simplymirrors$mirrorFrames=0;simplymirrors$sceneFrames=0;simplymirrors$startPasses=MirrorRenderer.completedPasses;simplymirrors$captured=false;}
        simplymirrors$sceneFrames++;
        // CI framebuffer captures are slow under llvmpipe. A real heartbeat
        // distinguishes slow frames from a Minecraft render-thread deadlock.
        if(simplymirrors$sceneFrames==1 || simplymirrors$sceneFrames%30==0)
            System.out.println("SIMPLY_MIRRORS_VISUAL_HEARTBEAT scene="+requested+
                    " ticks="+simplymirrors$sceneFrames+
                    " reflectionPasses="+(MirrorRenderer.completedPasses-simplymirrors$startPasses));
        if(MirrorRenderer.completedPasses>simplymirrors$startPasses)simplymirrors$mirrorFrames++;
        int phase=simplymirrors$mirrorFrames/20;
        float yaw=VisualScene.yaw(requested)+(phase==1?20:phase==2?-20:0);
        float base=VisualScene.pitch(requested);
        float pitch=base+(phase==3?(base>0?-20:20):phase==4?(base<0?20:-20):0);
        double[] eye=VisualScene.eye(requested);double px=eye[0],py=eye[1]-1.62,pz=eye[2];
        mc.player.setPos(px,py,pz);mc.player.xo=px;mc.player.yo=py;mc.player.zo=pz;
        mc.player.setYRot(yaw);mc.player.setXRot(pitch);mc.player.yRotO=yaw;mc.player.xRotO=pitch;mc.player.yBodyRot=yaw;mc.player.yHeadRot=yaw;
        if(simplymirrors$captured)return;
        if((MirrorRenderer.completedPasses-simplymirrors$startPasses<120||simplymirrors$mirrorFrames<120)&&simplymirrors$sceneFrames<1800)return;
        boolean tab=false;for(CreativeModeTab t:BuiltInRegistries.CREATIVE_MODE_TAB)if(t!=null&&t.getDisplayName().getString().equals("Simply Mirrors"))tab=true;
        int error=glGetError();Path dir=mc.gameDirectory.toPath().resolve("visual-evidence");Files.createDirectories(dir);
        VisualCapture.save(mc.getMainRenderTarget().getColorTextureId(),mc.getMainRenderTarget().width,mc.getMainRenderTarget().height,dir.resolve("mirror-"+requested+".png"));
        String json="{\"passes\":"+(MirrorRenderer.completedPasses-simplymirrors$startPasses)+",\"angleFrames\":"+simplymirrors$mirrorFrames+",\"glError\":"+error+",\"creativeTab\":"+tab+",\"shaderPackActive\":"+com.nstut.simplymirrors.visualsupport.ShaderProbe.active()+",\"fovDegrees\":" + mc.options.fov().get()+"}";
        Files.write(dir.resolve("result-"+requested+".json"),json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        System.out.println("SIMPLY_MIRRORS_VISUAL_RESULT "+requested+" "+json);simplymirrors$captured=true;
    }
}
