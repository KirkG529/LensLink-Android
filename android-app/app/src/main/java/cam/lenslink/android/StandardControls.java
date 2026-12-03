package cam.lenslink.android;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** Standard camera controls, following StreamingView's lensRow and adjustTray. */
final class StandardControls {
    static final int SCRIM=0x99000000, BUTTON=0x38ffffff;
    final CameraUi ui;
    final CameraActivity a;
    final LinearLayout lenses, chips, tools;
    final FrameLayout lights;
    final ZoomRuler ruler;
    final TextView tool, lock, flash;
    final Map<String,TextView> labels=new LinkedHashMap<>(), badges=new LinkedHashMap<>();
    final Map<Double,TextView> zoomChips=new LinkedHashMap<>();
    final Map<Double,String> nativeLenses=new TreeMap<>();
    String builtLens="";
    boolean rulerOpen;
    private final Runnable hideRuler=()->{rulerOpen=false;syncLens();};

    StandardControls(CameraUi ui,LinearLayout lenses,TextView stop){
        this.ui=ui;a=ui.a;this.lenses=lenses;
        icon(ui.pause,R.drawable.ic_live_pause,44,22,BUTTON);
        icon(stop,R.drawable.ic_live_stop,44,23,0xffef4037);
        ui.liveStatus.setTextSize(13);ui.liveStatus.setSingleLine();ui.liveStatus.setEllipsize(TextUtils.TruncateAt.END);
        ui.liveStatus.setMinHeight(0);ui.liveStatus.setMinWidth(0);
        ui.liveStatus.setPadding(d(12),0,d(12),0);ui.liveStatus.setBackground(ui.shape(SCRIM,20));
        LinearLayout.LayoutParams pill=new LinearLayout.LayoutParams(-2,d(32));ui.liveStatus.setLayoutParams(pill);
        ((LinearLayout)ui.liveStatus.getParent()).setGravity(Gravity.CENTER_VERTICAL);
        ruler=new ZoomRuler(ui);ui.controls.addView(ruler,1,new LinearLayout.LayoutParams(-1,d(54)));
        drag(ruler);
        icon(ui.opener,R.drawable.ic_live_up,30,19,BUTTON);
        LinearLayout.LayoutParams open=new LinearLayout.LayoutParams(d(56),d(30));open.topMargin=d(12);ui.opener.setLayoutParams(open);
        ui.action(ui.opener,()->{rulerOpen=false;ui.trayOpen=true;ensureTab();ui.refresh();});
        chips=new LinearLayout(a);chips.setGravity(Gravity.CENTER);chips.setClipChildren(false);chips.setClipToPadding(false);
        chips.setPadding(0,d(6),0,0);ui.tray.addView(chips,0,new LinearLayout.LayoutParams(-1,d(38)));
        for(String key:new String[]{"Focus","WB","EV","ISO","Shutter"}){
            FrameLayout box=new FrameLayout(a);box.setClipChildren(false);
            LinearLayout.LayoutParams cell=new LinearLayout.LayoutParams(0,d(30),1);cell.setMargins(d(2),0,d(2),0);chips.addView(box,cell);
            TextView text=ui.text(ui.t(key),12,Color.WHITE,true);text.setGravity(Gravity.CENTER);text.setSingleLine();
            text.setAutoSizeTextTypeUniformWithConfiguration(9,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            labels.put(key,text);box.addView(text,new FrameLayout.LayoutParams(-1,-1));
            TextView badge=ui.text("A",8,Color.BLACK,true);badge.setGravity(Gravity.CENTER);badge.setIncludeFontPadding(false);
            badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams badgeSize=new FrameLayout.LayoutParams(d(13),d(13),Gravity.TOP|Gravity.RIGHT);
            badge.setTranslationY(-d(5));box.addView(badge,badgeSize);badges.put(key,badge);
            ui.action(text,()->{if(key.equals(ui.selected) && !isAuto(key))ui.autoDial.performClick();
                else {ui.selected=key;ui.pickingWhite=false;ui.syncDial();}});
        }
        labels.get("WB").setOnLongClickListener(v->{if(a.feed.dialRange("Tint")==null)return false;ui.selected="Tint";ui.syncDial();return true;});
        ui.value.setTextSize(17);ui.value.setMinHeight(d(32));
        ui.dial.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        GradientDrawable thumb=ui.shape(Color.WHITE,14);thumb.setSize(d(36),d(24));
        ui.dial.setThumb(thumb);ui.dial.setThumbOffset(d(18));ui.dial.setPadding(d(18),0,d(18),0);
        ui.dial.setProgressBackgroundTintList(ColorStateList.valueOf(0x45ffffff));
        lights=new FrameLayout(a);ui.tray.addView(lights,ui.tray.indexOfChild(ui.dial)+1,new LinearLayout.LayoutParams(-1,d(19)));
        int[] degrees={2800,4000,5500,6500,7500},icons={R.drawable.ic_live_bulb,R.drawable.ic_live_panel,R.drawable.ic_live_sun,R.drawable.ic_live_cloud,R.drawable.ic_live_building};
        for(int i=0;i<degrees.length;i++){
            int kelvin=degrees[i];ImageView mark=new ImageView(a);mark.setImageResource(icons[i]);mark.setColorFilter(0x99ffffff);
            mark.setPadding(d(4),d(3),d(4),d(3));mark.setContentDescription(kelvin+" K");
            lights.addView(mark,new FrameLayout.LayoutParams(d(30),-1));
            ui.action(mark,()->a.command(Json.object("cmd","white_balance","mode","locked","temperature",kelvin,"tint",0)));
            lights.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->mark.setTranslationX(d(14)+(r-l-d(28))*(kelvin-2500)/5500f-d(15)));
        }
        tools=new LinearLayout(a);tools.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);
        ui.tray.addView(tools,new LinearLayout.LayoutParams(-1,d(50)));
        tool=button("Calibrate",R.drawable.ic_live_pipette,()->{
            if(ui.selected.equals("WB") || ui.selected.equals("Tint")){
                ui.pickingWhite=!ui.pickingWhite;if(ui.pickingWhite)Toast.makeText(a,R.string.sample_neutral,Toast.LENGTH_SHORT).show();
            }else if(ui.selected.equals("Shutter"))a.command(Json.object("cmd","natural_motion","on",!a.feed.naturalMotion));
            else if(ui.selected.equals("Focus"))a.command(Json.object("cmd","focus","faces",!a.feed.faceFocus));
            ui.syncDial();
        });
        lock=button("Lock",R.drawable.ic_live_lock,()->ui.lockDial.performClick());
        flash=button("Torch",R.drawable.ic_live_flash_off,ui::toggleTorch);
        flash.setOnLongClickListener(v->{ui.openTorchDial();return true;});
        button("Flip camera",R.drawable.ic_live_flip,()->a.command(Json.object("cmd","flip")));
        button("Close",R.drawable.ic_live_down,()->{ui.trayOpen=false;ui.refresh();});
    }

    int d(int n){return ui.dp(n);}
    private TextView button(String name,int image,Runnable action){
        TextView button=ui.chip(tools,"",BUTTON,Color.WHITE,action);button.setContentDescription(ui.t(name));
        icon(button,image,44,21,BUTTON);return button;
    }
    void icon(TextView v,int image,int size,int glyph,int tint){
        v.setMinHeight(0);v.setMinWidth(0);v.setPadding(0,0,0,0);v.setText("");v.setBackground(ui.shape(tint,40));
        Drawable drawable=a.getDrawable(image).mutate();
        android.graphics.drawable.LayerDrawable centered=new android.graphics.drawable.LayerDrawable(new Drawable[]{drawable});
        centered.setLayerSize(0,d(glyph),d(glyph));centered.setLayerGravity(0,Gravity.CENTER);
        v.setForeground(centered);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(d(size),d(size));lp.leftMargin=d(6);v.setLayoutParams(lp);
    }
    void ensureTab(){
        if(!labels.containsKey(ui.selected))ui.selected="EV";
    }
    void openRuler(){
        if(a.feed==null || a.feed.maxZoom()<=1)return;
        if(rulerOpen)a.command(Json.object("cmd","zoom","value",1));
        rulerOpen=true;ui.trayOpen=false;ui.refresh();delayHide();
    }
    private void delayHide(){ruler.removeCallbacks(hideRuler);ruler.postDelayed(hideRuler,2000);}
    private void drag(View view){
        view.setOnTouchListener(new View.OnTouchListener(){
            float start;double zoom;boolean moving;
            public boolean onTouch(View v,MotionEvent e){
                CameraFeed f=a.feed;if(f==null || f.maxZoom()<=1)return false;
                switch(e.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:
                        start=e.getRawX();zoom=f.zoom;moving=false;ruler.removeCallbacks(hideRuler);return v==ruler;
                    case MotionEvent.ACTION_MOVE:
                        float dx=e.getRawX()-start;
                        if(!moving && Math.abs(dx)<ViewConfiguration.get(a).getScaledTouchSlop())return v==ruler;
                        moving=true;v.cancelLongPress();rulerOpen=true;ui.trayOpen=false;
                        try{f.setGestureZoom(zoom*Math.exp(-dx/d(120)));ui.refresh();}
                        catch(android.hardware.camera2.CameraAccessException ex){a.failure(ex.toString());}
                        return true;
                    case MotionEvent.ACTION_UP:case MotionEvent.ACTION_CANCEL:
                        if(rulerOpen)delayHide();
                        if(moving){f.rememberLens();a.state();return true;}
                }
                return v==ruler;
            }
        });
    }
    void syncLens(){
        CameraFeed f=a.feed;if(f==null)return;
        if(!a.live || a.proInterface){rulerOpen=false;ruler.removeCallbacks(hideRuler);}
        double factor=f.lensFactor(f.lens);
        if(!builtLens.equals(f.lens)){
            builtLens=f.lens;lenses.removeAllViews();zoomChips.clear();nativeLenses.clear();
            for(String name:f.lenses.keySet())if(name.startsWith(f.isFront()?"Front ":"Rear ")){
                double optical=f.lensFactor(name);nativeLenses.putIfAbsent(optical,name);
            }
            nativeLenses.put(factor,f.lens);
            TreeMap<Double,String> stops=new TreeMap<>(nativeLenses);
            for(double digital:new double[]{2,4})if(digital<=f.maxZoom() &&
                    nativeLenses.keySet().stream().noneMatch(n->Math.abs(n-factor*digital)<.1))
                stops.put(factor*digital,null);
            for(Map.Entry<Double,String> entry:stops.entrySet()){
                double stop=entry.getKey();String name=entry.getValue();
                TextView item=f.lens.equals(name)?ui.lens:ui.text("",12,Color.WHITE,true);
                item.setGravity(Gravity.CENTER);lenses.addView(item);zoomChips.put(stop,item);
                ui.action(item,()->{
                    if(name==null){a.command(Json.object("cmd","zoom","value",stop/factor));rulerOpen=true;ui.trayOpen=false;ui.refresh();delayHide();}
                    else if(f.lens.equals(name))openRuler();
                    else {rulerOpen=false;a.command(Json.object("cmd","selectLens","label",name));}
                });
                item.setOnLongClickListener(v->{ui.pickLens();return true;});drag(item);
            }
        }
        double activeStop=factor;
        for(double stop:zoomChips.keySet())if(!nativeLenses.containsKey(stop) && Math.abs(stop-factor*f.zoom)<.005)activeStop=stop;
        for(Map.Entry<Double,TextView> entry:zoomChips.entrySet()){
            double stop=entry.getKey();TextView item=entry.getValue();
            boolean active=stop==activeStop;
            String label=CameraUi.zoomLabel(active?factor*f.zoom:stop);
            String compact=label.replace("×","");if(compact.startsWith("0."))compact=compact.substring(1);
            item.setText(active?label:compact);item.setTextColor(active?CameraUi.YELLOW:0xddffffff);
            item.setTextSize(active?13:11);item.setMinWidth(0);item.setMinHeight(0);item.setPadding(0,0,0,0);
            item.setContentDescription(ui.t("Zoom")+" "+label+(active?" ("+ui.t("Lens")+")":""));
            int size=d(active?38:32);LinearLayout.LayoutParams lp=(LinearLayout.LayoutParams)item.getLayoutParams();
            if(lp.width!=size){lp.width=lp.height=size;lp.leftMargin=lp.rightMargin=d(3);item.setLayoutParams(lp);}
            item.setBackground(ui.shape(active?SCRIM:0x73000000,24));
        }
        ruler.setVisibility(rulerOpen && !ui.trayOpen?View.VISIBLE:View.GONE);ruler.invalidate();
        ui.opener.setVisibility(ui.trayOpen?View.GONE:View.VISIBLE);
    }
    boolean isAuto(String key){
        CameraFeed f=a.feed;if(f==null)return false;
        switch(key){case "Focus":return f.focus<0;case "WB":return !f.whiteLocked;
            case "ISO":return !f.isoFixed;case "Shutter":return !f.shutterFixed;default:return false;}
    }
    void stylePanel(){
        boolean standard=!a.proInterface;
        chips.setVisibility(standard?View.VISIBLE:View.GONE);tools.setVisibility(standard?View.VISIBLE:View.GONE);
        lights.setVisibility(standard && ui.selected.equals("WB")?View.VISIBLE:View.GONE);
        ((View)ui.autoDial.getParent()).setVisibility(standard?View.GONE:View.VISIBLE);
        ui.tabStrip.setVisibility(View.GONE);
        if(!standard)return;
        ui.extraStrip.setVisibility(View.GONE);
        CameraFeed f=a.feed;if(f==null)return;
        for(String key:labels.keySet()){
            TextView label=labels.get(key),badge=badges.get(key);boolean on=key.equals(ui.selected) || key.equals("WB") && ui.selected.equals("Tint");
            ((View)label.getParent()).setVisibility(f.dialRange(key)!=null?View.VISIBLE:View.GONE);
            label.setSelected(on);label.setTextColor(on?Color.BLACK:0xdfffffff);label.setBackground(ui.shape(on?Color.WHITE:BUTTON,20));
            badge.setTextColor(on?CameraUi.YELLOW:Color.BLACK);badge.setBackground(ui.shape(on?Color.BLACK:CameraUi.YELLOW,8));
            badge.setVisibility(isAuto(key)?View.VISIBLE:View.INVISIBLE);
        }
        boolean wb=ui.selected.equals("WB") || ui.selected.equals("Tint");
        boolean focus=ui.selected.equals("Focus") && f.supportsFaceFocus();
        boolean shutter=ui.selected.equals("Shutter") && f.color.equals("sdr");
        tool.setVisibility(wb && f.color.equals("sdr") || focus || shutter?View.VISIBLE:View.INVISIBLE);
        tool.setContentDescription(ui.t(wb?"Calibrate":focus?"Face-priority focus":"Natural motion blur"));
        icon(tool,wb?R.drawable.ic_live_pipette:focus?R.drawable.ic_live_face:R.drawable.ic_live_aperture,44,21,
                (wb?ui.pickingWhite:focus?f.faceFocus:f.naturalMotion)?CameraUi.BLUE:BUTTON);
        boolean locked=ui.dialLocked(f);
        icon(lock,locked?R.drawable.ic_live_lock:R.drawable.ic_live_unlock,44,21,locked?CameraUi.BLUE:BUTTON);
        lock.setContentDescription(ui.t(locked?"Unlock":"Lock"));lock.setEnabled(ui.lockDial.getVisibility()==View.VISIBLE);
        lock.setAlpha(lock.isEnabled()?1f:.4f);
        icon(flash,f.torch?R.drawable.ic_live_flash:R.drawable.ic_live_flash_off,44,21,f.torch?CameraUi.BLUE:BUTTON);
        flash.setEnabled(f.hasTorch());flash.setAlpha(f.hasTorch()?1f:.4f);
    }
}
