package com.nstut.simplymirrors.math;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;

/** Client-local settings. Invalid edits leave the last usable configuration active. */
public final class MirrorOptions {
    public static final class Finish {
        public final int shape;
        public final float rim;
        public final int color;
        Finish(String spec) {
            String[] args=spec.trim().toLowerCase(Locale.ROOT).split("\\s+");
            shape=Arrays.asList("plain","oval","arch","diamond","octagon","off").indexOf(args[0]);
            if(shape<0 || args.length>3)throw new IllegalArgumentException(spec);
            rim=args.length>1?Float.parseFloat(args[1]):0;
            if(!(rim>=0 && rim<=.45f))throw new IllegalArgumentException(spec);
            String rgb=args.length>2?args[2]:"c0a472";
            if(!rgb.matches("[0-9a-f]{6}"))throw new IllegalArgumentException(spec);
            color=Integer.parseInt(rgb,16);
        }
        public boolean disabled() { return shape==5; }
    }
    public final int planes,depth,budget;
    public final boolean occlusion,cache,reproject,lod,hybrid;
    public final Finish finish;
    private final Map<String,Finish> overrides=new HashMap<>();
    private static final File FILE=new File("config/simplymirrors.properties");
    private static long checked,stamp=-1;
    private static MirrorOptions current=new MirrorOptions(new Properties());
    public MirrorOptions(Properties p) {
        cache=flag(p,"cache",true);
        reproject=flag(p,"reproject",false);
        lod=flag(p,"lod",true);
        hybrid=flag(p,"hybrid",false);
        occlusion=flag(p,"occlusion",false);
        planes=number(p,"planes",6,12);
        depth=number(p,"depth",2,ReflectionPlan.MAX_DEPTH);
        budget=number(p,"extraPasses",4,12);
        finish=new Finish(p.getProperty("finish","plain"));
        for(String key:p.stringPropertyNames())if(key.startsWith("tile.")) {
            String[] parts=key.split("\\.",-1);
            if(parts.length!=4)throw new IllegalArgumentException(key);
            for(int i=1;i<=3;i++)
                if(!Integer.toString(Integer.parseInt(parts[i])).equals(parts[i]))
                    throw new IllegalArgumentException(key);
            overrides.put(key,new Finish(p.getProperty(key)));
        }
    }
    private static boolean flag(Properties p,String key,boolean fallback) {
        String value=p.getProperty(key,Boolean.toString(fallback)).trim();
        if("true".equalsIgnoreCase(value))return true;
        if("false".equalsIgnoreCase(value))return false;
        throw new IllegalArgumentException(key);
    }
    public boolean isPlain() { return finish.shape==0 && finish.rim==0 && overrides.isEmpty(); }
    public boolean plainView(List<MirrorSurface> faces) {
        if(isPlain())return true;
        for(MirrorSurface face:faces) {
            Finish f=finish(face);
            if(f.shape!=0 || f.rim!=0)return false;
        }
        return true;
    }
    public Finish finish(MirrorSurface s) {
        if(overrides.isEmpty())return finish;
        return overrides.getOrDefault("tile."+s.x+"."+s.y+"."+s.z,finish);
    }
    private static int number(Properties p,String key,int fallback,int max) {
        int n=Integer.parseInt(p.getProperty(key,Integer.toString(fallback)).trim());
        if(n<0 || n>max)throw new IllegalArgumentException(key);
        return n;
    }
    public static MirrorOptions read() {
        long now=System.nanoTime();
        if(checked!=0 && now-checked<1000000000L)return current;
        checked=now;
        long time=FILE.lastModified();
        if(time==stamp)return current;
        stamp=time;
        Properties p=new Properties();
        try {
            if(time!=0)try(InputStream in=Files.newInputStream(FILE.toPath())) { p.load(in); }
            current=new MirrorOptions(p);
        } catch(IOException | IllegalArgumentException e) {
            Logger.getLogger("simply_mirrors").warning("Check "+FILE+": "+e.getMessage());
        }
        return current;
    }
}
