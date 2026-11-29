package io.unifiedtv.preview;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Original ambient mesh and cached, low-resolution frosted material for API 28+. */
final class MaterialScene {
    // One small blurred frame per scene, kept (57,600 bytes each; 12, or 10 on a 2 GB TV: MemoryBudget.frostKept), so moving
    // along the dock never re-blurs on the UI thread. Home warms the dock's frames off the UI thread (Warm). The UI thread
    // only: frames made elsewhere are put in here on it.
    private static final java.util.LinkedHashMap<String,Bitmap> frost=new java.util.LinkedHashMap<String,Bitmap>(16,.75f,true){
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String,Bitmap> e){return size()>MemoryBudget.current().frostKept();}
    };
    /** onTrimMemory: Home hidden forgets every frosted frame; memory short keeps only the most recent one. */
    static void trim(boolean hidden){
        if(hidden){frost.clear();return;}
        java.util.Map.Entry<String,Bitmap> last=null;for(java.util.Map.Entry<String,Bitmap> e:frost.entrySet())last=e;
        frost.clear();if(last!=null)frost.put(last.getKey(),last.getValue());
    }
    /** Whether the frosted frame for this scene is kept (does not count as a use). */
    static boolean kept(String key){return frost.containsKey(key);}
    static int frostSize(){return frost.size();}

    // --- A4: the scene every glass screen is lit by
    /**
     * Home's scene (a light id, or "neutral"), kept here as focus moves instead of being written to the preferences on
     * every move. Home writes it to the "scene" preference when it pauses, with its focus, which is before any other
     * screen of Unified TV opens and reads it; a dialog over a Home that is not paused (VpnGate) reads it from here.
     */
    private static volatile String scene; private static Object sceneOwner;
    static void scene(Object owner,String key){sceneOwner=owner;scene=key;}
    /** The scene as Home last set it, or null with no Home. */
    static String scene(){return scene;}
    /** Home closed: the preference it wrote when it paused is the scene again. */
    static void release(Object owner){if(sceneOwner==owner){sceneOwner=null;scene=null;}}
    private static String currentScene(Context context){
        String s=scene;return s!=null?s:context.getSharedPreferences("unified-tv-preview",0).getString("scene","neutral");
    }

    // Reused by glass(), which runs on the main thread while Home draws: nothing is allocated once a place has been drawn.
    private static final Paint glassPaint=new Paint(3);private static final Path glassClip=new Path();private static final RectF screen=new RectF(0,0,1920,1080);
    /** Glass gradients by place: the body (top, bottom, opaque) and the top edge's highlight (left, top, right). */
    static final HomePaint.ShaderCache glassShaders=new HomePaint.ShaderCache(48);
    private static volatile Bitmap wallpaper;
    /** Changes with each new wallpaper, so a neutral frame warmed from the one before is never kept. */
    private static int wallpaperGen;
    static void wallpaper(Bitmap image){wallpaperSmall(small(image));}
    /** Pure, any thread: the neutral scene's picture at the frosted frame's size (Home makes it off the UI thread). */
    static Bitmap small(Bitmap image){return Bitmap.createScaledBitmap(image,160,90,true);}
    /**
     * UI thread: the neutral scene's picture, already {@link #small}. The wallpaper version moves on, so the neutral frame
     * is made again from it and a warm-up started before it arrived is not kept (Warm.keep).
     */
    static void wallpaperSmall(Bitmap small){wallpaper=small;wallpaperGen++;frost.remove("neutral");}
    /** Whether the neutral scene's picture is known (it stays known when Home is hidden; only the frames are dropped). */
    static boolean hasWallpaper(){return wallpaper!=null;}
    /** The wallpaper's version (tests: the neutral frame follows the coast picture once it has arrived). */
    static int wallpaperVersion(){return wallpaperGen;}
    /** A still frame of the app's own ambient mesh (spec 32), so glass and Settings carry the same light as Home. */
    static void mesh(Canvas c,float w,float h,String key){AmbientMesh.still(c,w,h,key);}
    private static Bitmap frosted(String key){
        Bitmap kept=frost.get(key);if(kept!=null)return kept;
        Bitmap next=render(key,wallpaper);frost.put(key,next);return next;
    }
    /** Pure: one scene's small frosted frame ({@code wall}: the neutral scene's picture, or null). Any thread. */
    static Bitmap render(String key,Bitmap wall){
        Bitmap next=Bitmap.createBitmap(160,90,Bitmap.Config.ARGB_8888);
        if("neutral".equals(key)&&wall!=null)new Canvas(next).drawBitmap(wall,null,new RectF(0,0,160,90),new Paint(3));
        else mesh(new Canvas(next),160,90,key);
        // A small separable box blur is cached per scene, never recomputed per animation frame.
        int w=160,h=90;int[] a=new int[w*h],b=new int[a.length];next.getPixels(a,0,w,0,0,w,h);
        for(int pass=0;pass<3;pass++){
            for(int y=0;y<h;y++)for(int x=0;x<w;x++){int rr=0,gg=0,bb=0,n=0;for(int dx=-4;dx<=4;dx++){int v=a[y*w+Math.max(0,Math.min(w-1,x+dx))];rr+=(v>>16)&255;gg+=(v>>8)&255;bb+=v&255;n++;}b[y*w+x]=Color.rgb(rr/n,gg/n,bb/n);}
            for(int y=0;y<h;y++)for(int x=0;x<w;x++){int rr=0,gg=0,bb=0,n=0;for(int dy=-4;dy<=4;dy++){int v=b[Math.max(0,Math.min(h-1,y+dy))*w+x];rr+=(v>>16)&255;gg+=(v>>8)&255;bb+=v&255;n++;}a[y*w+x]=Color.rgb(rr/n,gg/n,bb/n);}
        }
        next.setPixels(a,0,w,0,0,w,h);return next;
    }
    /**
     * A2 (rule 5, the TCL): the frosted frames a dock will need, made off the UI thread before focus reaches them, so a
     * focus move never renders a mesh and a three-pass blur on the UI thread. {@link #warm} (UI thread) lists what is
     * missing; {@link #render()} runs on a worker; {@link #keep()} (UI thread again) puts them in the cache.
     */
    static final class Warm {
        final String[] keys; private final Bitmap wall; private final int gen; private final Bitmap[] made;
        private Warm(String[] keys){this.keys=keys;wall=wallpaper;gen=wallpaperGen;made=new Bitmap[keys.length];}
        /** Any thread. */
        void render(){for(int i=0;i<keys.length;i++)made[i]=MaterialScene.render(keys[i],wall);}
        /** UI thread: keeps what was made unless the same frame was made meanwhile, or the wallpaper it used has changed. */
        void keep(){
            for(int i=0;i<keys.length;i++){
                if(made[i]==null||frost.containsKey(keys[i]))continue;
                if("neutral".equals(keys[i])&&gen!=wallpaperGen)continue;
                frost.put(keys[i],made[i]);
            }
        }
    }
    /** UI thread: the frames still to make for these scenes (light ids or "neutral"), or null when every one is kept. */
    static Warm warm(Iterable<String> keys){
        java.util.LinkedHashSet<String> missing=new java.util.LinkedHashSet<>();
        for(String k:keys)if(k!=null&&!frost.containsKey(k))missing.add(k);
        return missing.isEmpty()?null:new Warm(missing.toArray(new String[0]));
    }
    static void glass(Canvas c,RectF bounds,float radius,String key,boolean opaque){
        Paint p=glassPaint;p.reset();p.setFlags(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);Path clip=glassClip;clip.reset();clip.addRoundRect(bounds,radius,radius,Path.Direction.CW);
        c.save();c.clipPath(clip);
        p.setAlpha(opaque?0:215);c.drawBitmap(frosted(key),null,screen,p);p.setAlpha(255);
        int top=opaque?0xff192334:0x664e6477,bottom=opaque?0xff192334:0x8a14202f;
        Shader body=glassShaders.find(0,bounds.top,bounds.bottom,0,0,top,bottom,0);
        if(body==null)body=glassShaders.keep(0,bounds.top,bounds.bottom,0,0,top,bottom,0,new LinearGradient(0,bounds.top,0,bounds.bottom,new int[]{top,bottom},null,Shader.TileMode.CLAMP));
        p.setShader(body);c.drawRect(bounds,p);
        Shader edge=glassShaders.find(1,bounds.left,bounds.top,bounds.right,0,0,0,0);
        if(edge==null)edge=glassShaders.keep(1,bounds.left,bounds.top,bounds.right,0,0,0,0,new LinearGradient(bounds.left,bounds.top,bounds.right,bounds.top,new int[]{0x05ffffff,0x66ffffff,0x12ffffff},null,Shader.TileMode.CLAMP));
        p.setShader(edge);
        c.drawRect(bounds.left,bounds.top,bounds.right,bounds.top+1.4f,p);c.restore();
        p.setShader(null);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setColor(0x30dce8f3);c.drawRoundRect(bounds,radius,radius,p);
    }
    static Drawable backdrop(Context context){
        String key=currentScene(context);
        return new Drawable(){
            private final Paint p=new Paint(3);private final RectF whole=new RectF(0,0,1920,1080);
            @Override public void draw(Canvas canvas){Rect b=getBounds();canvas.save();canvas.translate(b.left,b.top);canvas.scale(b.width()/1920f,b.height()/1080f);p.setColor(Color.BLACK);p.setAlpha(255);canvas.drawBitmap(frosted(key),null,whole,p);p.setColor(0xa909111d);canvas.drawRect(0,0,1920,1080,p);canvas.restore();}
            @Override public void setAlpha(int alpha){}
            @Override public void setColorFilter(ColorFilter filter){}
            @Override public int getOpacity(){return PixelFormat.OPAQUE;}
        };
    }
    static Drawable panel(Context context){
        Drawable scene=backdrop(context);
        return new Drawable(){
            private final RectF box=new RectF();private final Path path=new Path();private final Paint p=new Paint(3);
            { p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.5f);p.setColor(0x65cfdfef); }
            @Override public void draw(Canvas c){box.set(getBounds());path.reset();path.addRoundRect(box,28,28,Path.Direction.CW);c.save();c.clipPath(path);scene.setBounds(getBounds());scene.draw(c);c.restore();c.drawRoundRect(box,28,28,p);}
            @Override public void setAlpha(int alpha){}
            @Override public void setColorFilter(ColorFilter filter){}
            @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        };
    }
}
