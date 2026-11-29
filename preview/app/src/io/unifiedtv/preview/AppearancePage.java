package io.unifiedtv.preview;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import java.util.*;

/**
 * Settings &gt; Appearance &amp; Home, inside the Settings sheet (module 13 §C 01: Wallpaper, Dock &amp; Icons, Ambient
 * background, Clock, Readability, Advanced), with its two tasks: Navigation &amp; Shortcuts (SET-090–093, a preview applied
 * only on confirmation) and Advanced appearance. Moved out of SettingsActivity unchanged; the sheet's rows, switches and
 * text still come from there.
 */
final class AppearancePage {
    private final SettingsActivity a;
    /** SET-093: a navigation change is previewed here and applied only on confirmation; null when there is none. */
    private List<String> draftUtilities;
    AppearancePage(SettingsActivity a){this.a=a;}
    private SharedPreferences prefs(){return a.prefs();}

    /** The category's detail. */
    void build(){
        SharedPreferences prefs=prefs();
        // Owner, 3 November 2026: one clear choice, at the top (launcher app only; the preview has no Home).
        if(TurnOnChoice.offered(a)){
            HomeTakeover.reconcile(a);   // OD-28: the TV's own Home turned back on outside Unified TV (TV settings, adb): tidy up
            Button wake=a.button(TurnOnChoice.TITLE,()->{a.turnOnOpening();TurnOnChoiceActivity.open(a);});
            String chip=TurnOnChoice.current(a).chip;
            wake.setCompoundDrawablesRelative(null,null,new SettingsGlass.Trailing(chip,true,false,a.textPx(19)),null);wake.setCompoundDrawablePadding(a.px(16));
            wake.setContentDescription(TurnOnChoice.TITLE+", "+chip);
            a.text(TurnOnChoice.ROW_LINE,15);
            // OD-31: the remote button that opens Unified TV lives on the same page; this row points to it.
            Button remote=a.button(RemoteButton.TITLE,()->{a.turnOnOpening();TurnOnChoiceActivity.openButton(a);});
            String state=RemoteButton.state(a).words;
            remote.setCompoundDrawablesRelative(null,null,new SettingsGlass.Trailing(state,true,false,a.textPx(19)),null);remote.setCompoundDrawablePadding(a.px(16));
            remote.setContentDescription(RemoteButton.TITLE+", "+state);}
        a.section("Wallpaper");
        a.button("Gallery & slideshow",()->a.startActivity(new Intent(a,GalleryActivity.class).putExtra("edit",true)));
        wallpaper();
        a.section("Dock & Icons");
        // Dock size (SET-027, 6 or 8 icons): shrinking asks which tiles leave; they stay installed and in All apps.
        a.button("Dock size: "+DockCapacity.label(DockCapacity.get(prefs,Profiles.current(prefs))),()->EditLock.ask(a,()->DockCapacity.choose(a,()->a.show(SettingsActivity.APPEARANCE))));
        String key=DockLabels.key(Profiles.current(prefs)),labels=DockLabels.value(prefs.getString(key,DockLabels.FOCUSED_ONLY));
        a.button("App label visibility: "+DockLabels.label(labels),()->{String[] names=new String[DockLabels.VALUES.length];int now=0;for(int i=0;i<names.length;i++){names[i]=DockLabels.label(DockLabels.VALUES[i]);if(DockLabels.VALUES[i].equals(labels))now=i;}
            new AlertDialog.Builder(a).setTitle("App label visibility").setSingleChoiceItems(names,now,(d,n)->{prefs.edit().putString(key,DockLabels.VALUES[n]).apply();d.dismiss();a.show(SettingsActivity.APPEARANCE);}).setNegativeButton("Cancel",null).show();});
        a.text(DockLabels.FOCUSED_ONLY.equals(labels)?"Only the app in focus is named, under its tile.":DockLabels.ALWAYS.equals(labels)?"Every app on Home is named under its tile.":"No names under the tiles; the app in focus is named above the dock.",15);
        a.text("For "+Profiles.label(Profiles.current(prefs))+" only: each profile keeps its own choice. Tiles always show simple symbols, never names.",15);
        a.section("Ambient background");
        // Why Home's light isn't moving, in plain words, whenever it is still (the household's switches or the TV's own setting).
        TextView[] still=new TextView[1];Runnable why=()->{String r=AmbientLayer.stillReason(prefs.getBoolean("stillBackground",false),prefs.getBoolean("reduceMotion",false),prefs.getBoolean("lightweight",false),AmbientLayer.tvAnimations());
            still[0].setText(r==null?"":r);still[0].setVisibility(r==null?View.GONE:View.VISIBLE);};
        a.toggle("Reduce motion","reduceMotion",on->{why.run();a.restyle();});a.toggle("Keep the Home background still","stillBackground",on->why.run());a.toggle("Lightweight rendering","lightweight",on->{why.run();a.restyle();});
        // SET-022: intensity (standard or subtle) and colour (the app in focus, or neutral); Home behind the sheet shows each at once (HomePreview).
        ambientChoice("Intensity",AmbientMesh.INTENSITY,AmbientMesh.STANDARD,AmbientMesh.INTENSITIES,AmbientMesh::intensityLabel);
        ambientChoice("Colour",AmbientMesh.COLOUR,AmbientMesh.FOLLOW,AmbientMesh.COLOURS,AmbientMesh::colourLabel);
        still[0]=a.text("",15);why.run();
        a.section("Clock");
        String zone=prefs.getString(HouseholdSettings.ZONE,"");
        a.button("Time zone: "+(zone.isEmpty()?"Follow this TV ("+java.time.ZoneId.systemDefault().getId()+")":zone),this::chooseZone);
        a.text("The clock is "+(HouseholdSettings.twentyFour(a)?"24-hour":"12-hour")+", following this TV's own setting; words and dates follow its language.",15);
        a.section("Readability");
        String size=Accessibility.size(prefs.getString(Accessibility.TEXT_SIZE,Accessibility.NORMAL));
        a.button("Text size: "+Accessibility.label(size),()->{String[] names=new String[Accessibility.SIZES.length];for(int i=0;i<names.length;i++)names[i]=Accessibility.label(Accessibility.SIZES[i]);
            new AlertDialog.Builder(a).setTitle("Text size").setSingleChoiceItems(names,Arrays.asList(Accessibility.SIZES).indexOf(size),(d,n)->{d.dismiss();String next=Accessibility.SIZES[n];
                prefs.edit().putString(Accessibility.TEXT_SIZE,next).apply();a.previewed(Accessibility.TEXT_SIZE,size,next);a.restyle();}).setNegativeButton("Cancel",null).show();});
        a.text("Settings, setup and the names under Home's tiles. A new size goes back by itself after "+PreviewRevert.SECONDS+" seconds unless you keep it.",15);
        a.toggle("High contrast","highContrast",on->{a.previewed("highContrast",!on,on);a.restyle();});a.toggle("Reduce transparency","opaque",on->{a.previewed("opaque",!on,on);a.restyle();});
        a.toggle("Longer on-screen times",Accessibility.LONGER,false,on->{});
        a.text("Doorbell, person and reminder messages, and the doorbell camera, stay twice as long.",15);
        a.section("Home navigation");
        a.taskRow("Navigation & Shortcuts",SettingsActivity.NAVIGATION,true,draftUtilities==null?null:"Preview");
        // The launcher app's Home button rows (Android's own choice, Take over, Return, OD-23) live only in When the TV turns on.
        if(!TurnOnChoice.offered(a)){a.section("Home button");a.text("This is the Unified TV preview. It never changes the Home button; the separate Unified TV app can.",15);}
        a.section("Advanced appearance");
        a.taskRow("Advanced appearance",SettingsActivity.APPEARANCE_ADVANCED,false,null);
    }
    void advanced(){
        a.restoreRow(SettingsActivity.APPEARANCE);
        a.text("Only Unified TV's own look changes. The TV's picture settings and its own screen protection are never touched.",15);
    }
    /** SET-090–093, a wider task: utilities shown, hidden or moved in a preview; nothing changes on Home until "Apply". */
    void navigation(){
        SharedPreferences prefs=prefs();
        a.text("Up: the utilities · Down: your films and TV · Left and Right: along a row · Back: the dock. These directions are fixed.",15);
        List<String> saved=HomeUtilities.order(prefs.getString(HomeUtilities.PREF,""));
        a.text("Utilities, left to right: "+names(saved),16);
        if(draftUtilities!=null&&!draftUtilities.equals(saved)){
            a.text("Preview (not applied yet): "+names(draftUtilities),16);
            a.button("Apply navigation changes",()->{prefs.edit().putString(HomeUtilities.PREF,HomeUtilities.write(draftUtilities)).apply();draftUtilities=null;a.note("Saved. Home uses the new order.");a.show(SettingsActivity.APPEARANCE);});
            a.button("Discard changes",()->{draftUtilities=null;a.show(SettingsActivity.APPEARANCE);});
        }
        a.button("Change utilities",this::utilities);
        String landing=prefs.getString(HomeUtilities.LANDING,"continue");
        a.button("Down lands on: "+("first".equals(landing)?"The first title":"Continue Watching, when there is one"),()->new AlertDialog.Builder(a).setTitle("Down from the dock lands on").setItems(new String[]{"Continue Watching, when there is one","The first title"},(d,n)->{prefs.edit().putString(HomeUtilities.LANDING,n==0?"continue":"first").apply();a.show(SettingsActivity.APPEARANCE);}).show());
        a.button("Reset navigation to default",()->new AlertDialog.Builder(a).setTitle("Reset navigation?").setMessage("The utilities go back to AirPlay, NordVPN, voice and Settings, and Down lands on Continue Watching again. Nothing else changes.")
            .setPositiveButton("Reset",(d,w)->{prefs.edit().remove(HomeUtilities.PREF).remove(HomeUtilities.LANDING).apply();draftUtilities=null;a.show(SettingsActivity.APPEARANCE);}).setNegativeButton("Cancel",null).show());
        a.text("Items this TV doesn't have (AirPin LITE, NordVPN) are left out of Home. Settings always stays, so there is always a way back here.",15);
    }
    private static String names(List<String> order){List<String> n=new ArrayList<>();for(String id:order)n.add(HomeUtilities.name(id));return String.join(" · ",n);}
    /** SET-090/093: show, hide or move one utility in a preview; nothing changes on Home until "Apply". */
    private void utilities(){
        List<String> base=draftUtilities!=null?draftUtilities:HomeUtilities.order(prefs().getString(HomeUtilities.PREF,""));
        String[] rows=new String[HomeUtilities.DEFAULT.size()];
        for(int i=0;i<rows.length;i++){String id=HomeUtilities.DEFAULT.get(i);rows[i]=HomeUtilities.name(id)+(base.contains(id)?"  ·  shown, place "+(base.indexOf(id)+1):"  ·  hidden")+(id.equals(HomeUtilities.SETTINGS)?" (always shown)":"");}
        new AlertDialog.Builder(a).setTitle("Change utilities").setItems(rows,(d,n)->{String id=HomeUtilities.DEFAULT.get(n);
            List<String> actions=new ArrayList<>();if(!id.equals(HomeUtilities.SETTINGS))actions.add(base.contains(id)?"Hide":"Show");if(base.contains(id)){actions.add("Move left");actions.add("Move right");}actions.add("Cancel");
            new AlertDialog.Builder(a).setTitle(HomeUtilities.name(id)).setItems(actions.toArray(new String[0]),(d2,m)->{String act=actions.get(m);
                if(act.equals("Hide")||act.equals("Show"))draftUtilities=HomeUtilities.toggle(base,id);else if(act.equals("Move left"))draftUtilities=HomeUtilities.move(base,id,-1);else if(act.equals("Move right"))draftUtilities=HomeUtilities.move(base,id,1);
                a.show(SettingsActivity.APPEARANCE);}).show();}).show();
    }
    private void chooseZone(){
        List<String> zones=HouseholdSettings.zones(java.time.ZoneId.getAvailableZoneIds());zones.add(0,"Follow this TV");
        new AlertDialog.Builder(a).setTitle("Time zone").setItems(zones.toArray(new String[0]),(d,n)->{if(n==0)prefs().edit().remove(HouseholdSettings.ZONE).apply();else prefs().edit().putString(HouseholdSettings.ZONE,zones.get(n)).apply();a.show(SettingsActivity.APPEARANCE);}).show();
    }
    /**
     * Spec 33: Settings → Appearance → Wallpaper. Artwork is bundled; the clock follows the picture (OD-03, OD-04). My Photos
     * (docs/design/MY_PHOTOS.md) is offered to the adult profile only, after a privacy confirmation; Child sees Artwork.
     */
    private void wallpaper(){
        SharedPreferences p=a.getSharedPreferences("unified-tv-preview",0);
        String profile=p.getString("profile",WallpaperPolicy.ADULT);boolean adult=WallpaperPolicy.photosAllowed(profile);
        String saved=WallpaperPolicy.source(p.getString("wallpaperSource",null)),source=WallpaperPolicy.sourceFor(saved,profile),clock=WallpaperPolicy.clock(p.getString("wallpaperClock",null));
        int idle=WallpaperPolicy.idle(p.getInt("wallpaperIdle",-1)),slide=WallpaperPolicy.slide(p.getInt("wallpaperSlide",0));
        a.text("Wallpaper: pictures and a clock when Home is left alone. Not Samsung Art Mode.",17);
        String[] sources=adult?new String[]{"Artwork","My Photos","Off"}:new String[]{"Artwork","Off"};
        a.button("Wallpaper: "+WallpaperPolicy.sourceLabel(source),()->choose("Wallpaper",sources,n->{String pick=sources[n];
            if(pick.equals("My Photos"))EditLock.ask(a,this::myPhotos);else p.edit().putString("wallpaperSource",pick.equals("Off")?WallpaperPolicy.OFF:WallpaperPolicy.ARTWORK).apply();}));
        if(WallpaperPolicy.PHOTOS.equals(saved)&&!adult)a.text("Kids shows Artwork, never personal photos.",16);
        if(WallpaperPolicy.PHOTOS.equals(source)){
            a.text(WallpaperPolicy.PHOTOS_LIMIT,16);
            // The remembered count (HubBuilder.PHOTOS): checked again off the main thread, and the row redrawn if it changed.
            int chosen=a.count(HubBuilder.PHOTOS);
            a.button(chosen==0?"Choose photo folders":"Photo folders: "+chosen+" chosen",()->EditLock.ask(a,()->a.startActivity(new Intent(a,PhotoFoldersActivity.class))));
            a.toggle("Keep a copy for when the NAS is off","wallpaperKeepPhotos",on->{if(!on)new Thread(()->new PhotoCache(new java.io.File(a.getNoBackupFilesDir(),"photos"),PhotoCache.LIMIT).clear(),"photo-cache").start();});
            a.text("Copies stay on this TV only, up to about 200 MB. Without them, Artwork shows while the NAS is off.",15);
        }
        a.button("Clock: "+WallpaperPolicy.clockLabel(clock),()->choose("Clock",new String[]{WallpaperPolicy.clockLabel(WallpaperPolicy.AUTO),WallpaperPolicy.clockLabel(WallpaperPolicy.SIMPLE),WallpaperPolicy.clockLabel(WallpaperPolicy.NONE)},n->p.edit().putString("wallpaperClock",new String[]{WallpaperPolicy.AUTO,WallpaperPolicy.SIMPLE,WallpaperPolicy.NONE}[n]).apply()));
        String[] idles=new String[WallpaperPolicy.IDLE_MINUTES.length];for(int i=0;i<idles.length;i++)idles[i]=WallpaperPolicy.idleLabel(WallpaperPolicy.IDLE_MINUTES[i]);
        a.button("Start: "+WallpaperPolicy.idleLabel(idle).toLowerCase(java.util.Locale.ROOT),()->choose("Start the Wallpaper",idles,n->p.edit().putInt("wallpaperIdle",WallpaperPolicy.IDLE_MINUTES[n]).apply()));
        String[] slides=new String[WallpaperPolicy.SLIDE_SECONDS.length];for(int i=0;i<slides.length;i++)slides[i]=WallpaperPolicy.slideLabel(WallpaperPolicy.SLIDE_SECONDS[i]);
        a.button("Change picture every "+WallpaperPolicy.slideLabel(slide),()->choose("Change picture every",slides,n->p.edit().putInt("wallpaperSlide",WallpaperPolicy.SLIDE_SECONDS[n]).apply()));
        if(!WallpaperPolicy.OFF.equals(source))a.button("Start Wallpaper now",()->a.startActivity(new Intent(a,WallpaperActivity.class)));
    }
    /** Spec 33.2.6: a clear local privacy confirmation before personal photos appear on a shared TV. */
    private void myPhotos(){
        new AlertDialog.Builder(a).setTitle("Show my photos on this TV?").setMessage("Only the folders you choose are shown, and only in Adults; Kids shows Artwork. Nothing is uploaded.\n\n"+WallpaperPolicy.PHOTOS_LIMIT)
            .setPositiveButton("Show my photos",(d,w)->{a.getSharedPreferences("unified-tv-preview",0).edit().putString("wallpaperSource",WallpaperPolicy.PHOTOS).apply();
                // The count off the main thread (HubBuilder.photoFolders); the folder picker opens when none is chosen yet.
                android.content.Context app=a.getApplicationContext();
                a.offMain(()->HubBuilder.photoFolders(app),chosen->{
                    if(a.isDestroyed())return;
                    if(chosen==0)a.startActivity(new Intent(a,PhotoFoldersActivity.class));if(a.overlay().category()==SettingsActivity.APPEARANCE)a.show(SettingsActivity.APPEARANCE);});})
            .setNegativeButton("Cancel",null).show();
    }
    private void choose(String title,String[] options,java.util.function.IntConsumer pick){
        new AlertDialog.Builder(a).setTitle(title).setItems(options,(d,n)->{pick.accept(n);a.show(a.overlay().category());}).show();
    }
    /** SET-022: one Ambient background choice as a row ("Intensity: Standard"); OK lists the values, the choice saves at once. */
    private void ambientChoice(String title,String key,String fallback,String[] values,java.util.function.Function<String,String> label){
        String now=prefs().getString(key,fallback);if(!Arrays.asList(values).contains(now))now=fallback;
        String[] names=new String[values.length];for(int i=0;i<values.length;i++)names[i]=label.apply(values[i]);int at=Arrays.asList(values).indexOf(now);
        a.button(title+": "+label.apply(now),()->new AlertDialog.Builder(a).setTitle(title).setSingleChoiceItems(names,at,(d,n)->{prefs().edit().putString(key,values[n]).apply();d.dismiss();a.show(SettingsActivity.APPEARANCE);}).setNegativeButton("Cancel",null).show());
    }
}
