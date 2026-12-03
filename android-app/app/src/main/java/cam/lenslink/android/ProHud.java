package cam.lenslink.android;

import android.content.Context;
import android.graphics.*;
import android.hardware.camera2.CameraCharacteristics;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Phone operator view. Measurements describe the video written to this peer. */
final class ProHud extends FrameLayout {
    private static final int GLASS=0x99000000, DIM=0xffb9bac0, WHITE=Color.WHITE;
    private final CameraUi ui;
    private final CameraActivity a;
    private final LinearLayout header, first, second, footer, meterRow, toolRow;
    final LinearLayout panel;
    private final Map<String,Cell> cells=new LinkedHashMap<>();
    private final Cell status,link,frames,format,more,battery;
    private final LevelMeter mic;
    private final Tool pause,torch;
    private final java.util.List<Tool> tools=new ArrayList<>();
    private final BatteryManager batteries;
    private boolean wide,arranged;
    private String lensId;
    private Wire.Peer sampled;
    private long sampledAt,prevFrames,prevBytes,prevDrops,batteryAt;
    private String mbps="–",fps="–",drops="–";

    ProHud(CameraUi ui){
        super(ui.a);
        this.ui=ui;a=ui.a;batteries=a.getSystemService(BatteryManager.class);
        header=ui.column();header.setGravity(Gravity.CENTER_HORIZONTAL);first=row();second=row();panel=ui.column();
        header.addView(first);header.addView(second);header.addView(panel);
        addView(header,ui.frame(-1,-2,Gravity.TOP));
        footer=ui.column();meterRow=row();toolRow=row();
        addView(footer,ui.frame(-1,-2,Gravity.BOTTOM));
        status=new Cell("",null);link=new Cell("TCP",null);frames=new Cell("fps",null);
        format=new Cell(ui.t("Format"),a::cameraFormat);
        more=new Cell("",a::cameraSettings);more.set("•••");more.setContentDescription(ui.t("Settings"));
        for(String key:new String[]{"Lens","Shutter","ISO","WB","Tint","EV","Focus"}){
            Cell cell=new Cell(ui.t(key),()->open(key));
            cells.put(key,cell);
        }
        battery=new Cell(ui.t("Battery"),null);
        mic=new LevelMeter(a);
        tool(ui.t("Flip camera"),"↻",()->a.command(Json.object("cmd","flip")));
        pause=tool(ui.t("Pause"),"Ⅱ",()->a.command(Json.object("cmd",a.paused?"resume_stream":"pause_stream")));
        View stop=new View(a){
            final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas){
                float cx=getWidth()/2f,cy=getHeight()/2f,r=ui.dp(wide?19:24);
                pen.setStyle(Paint.Style.STROKE);pen.setStrokeWidth(ui.dp(2));pen.setColor(WHITE);
                canvas.drawCircle(cx,cy,r,pen);
                pen.setStyle(Paint.Style.FILL);pen.setColor(CameraUi.RED);float side=r*.5f;
                canvas.drawRoundRect(cx-side,cy-side,cx+side,cy+side,ui.dp(3),ui.dp(3),pen);
            }
        };
        stop.setContentDescription(ui.t("Stop camera"));
        ui.action(stop,()->{a.armed=false;a.stopCapture();});
        toolRow.addView(stop,new LinearLayout.LayoutParams(0,-1,1));
        torch=tool(ui.t("Torch"),"ϟ",()->{if(a.feed!=null)a.command(Json.object("cmd","flashlight","on",!a.feed.torch));});
        torch.setOnLongClickListener(v->{ui.openTorchDial();return true;});
        // Keep Stop centered when this lens has no background-blur control.
        toolRow.addView(new Space(a),new LinearLayout.LayoutParams(0,1,1));
        arrange(false);
    }

    private LinearLayout row(){
        LinearLayout layout=new LinearLayout(a);layout.setGravity(Gravity.CENTER_VERTICAL);return layout;
    }
    private Tool tool(String title,String glyph,Runnable action){
        Tool tool=new Tool(title,glyph,action);tools.add(tool);
        toolRow.addView(tool,new LinearLayout.LayoutParams(0,-1,1));return tool;
    }
    private final class Tool extends LinearLayout{
        final TextView icon,title;
        Tool(String label,String glyph,Runnable action){
            super(a);setOrientation(VERTICAL);setGravity(Gravity.CENTER);
            icon=ui.text(glyph,22,WHITE,true);title=ui.text(label,10,DIM,false);
            icon.setGravity(Gravity.CENTER);title.setGravity(Gravity.CENTER);
            addView(icon);addView(title);setContentDescription(label);ui.action(this,action);
        }
    }
    private final class Cell extends View {
        final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        String label,reading="";
        int color=WHITE;
        Cell(String title,Runnable action){
            super(a);label=title;setBackground(ui.shape(GLASS,6));
            if(action!=null)ui.action(this,action);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }
        void caption(String value){if(!value.equals(label)){label=value;changed();}}
        void set(String value){if(!value.equals(reading)){reading=value;changed();}}
        void changed(){invalidate();}
        @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo node){
            super.onInitializeAccessibilityNodeInfo(node);
            if(getContentDescription()==null)node.setContentDescription((label+" "+reading).trim());
        }
        void tint(int newColor){if(color!=newColor){color=newColor;invalidate();}}
        void active(boolean selected){tint(selected?CameraUi.YELLOW:WHITE);setSelected(selected);}
        private void line(Canvas canvas,String text,float mid,int sp,int tint,Typeface font){
            ink.setTypeface(font);ink.setColor(tint);ink.setTextAlign(Paint.Align.CENTER);
            float size=sp*getResources().getDisplayMetrics().scaledDensity;
            ink.setTextSize(size);
            float width=ink.measureText(text),available=Math.max(1,getWidth()-ui.dp(4));
            if(width>available)ink.setTextSize(size*available/width);
            canvas.drawText(text,getWidth()/2f,mid-(ink.ascent()+ink.descent())/2,ink);
        }
        @Override protected void onDraw(Canvas canvas){
            if(!label.isEmpty())line(canvas,label,getHeight()*.30f,10,DIM,Typeface.DEFAULT_BOLD);
            line(canvas,reading,getHeight()*(label.isEmpty()?.5f:.68f),14,color,Typeface.MONOSPACE);
        }
    }

    private static void detach(View child){
        if(child.getParent() instanceof ViewGroup)((ViewGroup)child.getParent()).removeView(child);
    }
    private void weighted(LinearLayout parent,View child,float weight,int height){
        detach(child);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,ui.dp(height),weight);
        p.setMargins(ui.dp(1.5f),ui.dp(2),ui.dp(1.5f),ui.dp(2));parent.addView(child,p);
    }
    private boolean supported(String key){
        CameraFeed f=a.feed;
        return f!=null && (key.equals("Lens") || f.dialRange(key)!=null);
    }
    private void arrange(boolean landscape){
        arranged=true;wide=landscape;lensId=a.feed==null?null:a.feed.lens;
        first.removeAllViews();second.removeAllViews();
        weighted(first,status,1.3f,40);weighted(first,link,1.5f,40);
        weighted(first,frames,1.1f,40);weighted(first,format,1.3f,40);
        for(Map.Entry<String,Cell> entry:cells.entrySet())if(supported(entry.getKey()))
            weighted(wide?first:second,entry.getValue(),1,wide?40:44);
        detach(more);first.addView(more,new LinearLayout.LayoutParams(ui.dp(36),ui.dp(40)));
        second.setVisibility(wide?GONE:VISIBLE);
        for(Tool tool:tools)tool.title.setVisibility(wide?GONE:VISIBLE);
        footer.removeAllViews();meterRow.removeAllViews();detach(toolRow);
        if(wide){
            footer.addView(meterRow);weighted(meterRow,battery,1,38);
            weighted(meterRow,toolRow,2.5f,48);weighted(meterRow,mic,1,38);
        }else{
            footer.addView(meterRow);weighted(meterRow,battery,1,36);weighted(meterRow,mic,2,36);
            footer.addView(toolRow,new LinearLayout.LayoutParams(-1,ui.dp(60)));
        }
    }
    @Override protected void onMeasure(int w,int h){
        boolean landscape=MeasureSpec.getSize(w)>MeasureSpec.getSize(h);
        if(!arranged || landscape!=wide || !Objects.equals(lensId,a.feed==null?null:a.feed.lens))arrange(landscape);
        int panelWidth=Math.min(MeasureSpec.getSize(w),ui.dp(440));
        if(panel.getLayoutParams().width!=panelWidth)panel.getLayoutParams().width=panelWidth;
        super.onMeasure(w,h);
    }
    private void open(String key){
        if(a.feed==null)return;
        if(key.equals("Lens") && a.feed.dialRange("Zoom")==null){
            a.choose(ui.t("Lens"),a.feed.lenses.keySet().toArray(new String[0]),v->a.command(Json.object("cmd","selectLens","label",v)));
            return;
        }
        boolean same=ui.trayOpen && ui.selected.equals(key.equals("Lens")?"Zoom":key);
        ui.selected=key.equals("Lens")?"Zoom":key;
        ui.trayOpen=!same;
        ui.refresh();
    }

    View parameter(String key){return cells.get(key);}
    void showing(boolean visible){
        int state=visible?VISIBLE:GONE;
        if(getVisibility()!=state)setVisibility(state);
        if(a.audio!=null)a.audio.metering=visible;
        if(!visible){
            a.main.removeCallbacks(tick);sampled=null;sampledAt=0;batteryAt=0;fps="–";mbps="–";drops="–";return;
        }
        if(!a.main.hasCallbacks(tick)){
            readings();
            a.main.postDelayed(tick,250);
        }
    }
    private final Runnable tick=new Runnable(){
        @Override public void run(){
            if(!a.visible || !a.live || !a.proInterface)return;
            readings();a.main.postDelayed(this,250);
        }
    };

    private void readings(){
        CameraFeed f=a.feed;if(f==null)return;
        long now=SystemClock.elapsedRealtime();
        Wire.Peer peer=a.peer;
        if(peer!=sampled || sampledAt==0 || now-sampledAt>=1000){
            long[] totals=peer==null?new long[3]:peer.totals();
            if(peer!=null && sampled==peer && sampledAt>0){
                double seconds=Math.max(.001,(now-sampledAt)/1000.);
                mbps=String.format(Locale.ROOT,"%.1f Mb/s",(totals[1]-prevBytes)*8/seconds/1e6);
                fps=Long.toString(Math.round((totals[0]-prevFrames)/seconds));
                drops=Long.toString(totals[2]-prevDrops);
            }else{mbps="–";fps="–";drops="–";}
            prevFrames=totals[0];prevBytes=totals[1];prevDrops=totals[2];sampledAt=now;sampled=peer;
        }
        if(now-batteryAt>=5000 || batteryAt==0){
            batteryAt=now;int pct=batteries.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            battery.set(pct<0 || pct>100?"–":(batteries.isCharging()?"ϟ ":"")+pct+"%");
        }
        boolean interrupted=a.paused && a.hold.reason().equals("camera");
        String state=interrupted?"Waiting for camera":a.paused?"Paused":peer==null?"Waiting":"Live";
        status.set("● "+ui.t(state));status.tint(peer!=null && !a.paused?CameraUi.GREEN:CameraUi.AMBER);
        link.caption("usb".equalsIgnoreCase(a.hostTransport)?"USB":("lan".equalsIgnoreCase(a.hostTransport) || "wifi".equalsIgnoreCase(a.hostTransport))?"Wi-Fi":"TCP");
        link.set(mbps);frames.caption(fps+" fps");frames.set(drops+" "+ui.t("drop"));
        format.caption(f.resolution()+" · "+f.fps);format.set(f.codec.equals("hevc")?"HEVC":"H.264");
        cells.get("Lens").set(CameraUi.zoomLabel(f.zoom*f.lensFactor(f.lens)));
        cells.get("Shutter").set("1/"+Math.round(1e9/Math.max(1,f.shutter>0?f.shutter:f.measuredShutter)));
        cells.get("ISO").set(Integer.toString(f.iso>0?f.iso:f.measuredIso));
        cells.get("WB").set(f.sampledGains!=null?ui.t("Lock"):f.temperature>0?Math.round(f.temperature)+" K":ui.t("Auto"));
        cells.get("Tint").set(f.temperature>0?String.format(Locale.ROOT,"%+.0f",f.tint):ui.t("Auto"));
        cells.get("EV").set(String.format(Locale.ROOT,"%+.1f",f.ev));
        cells.get("Focus").set(String.format(Locale.ROOT,"%.2f",f.focus>=0?f.focus:f.measuredFocus));
        for(Map.Entry<String,Cell> entry:cells.entrySet())
            entry.getValue().active(ui.trayOpen && (entry.getKey().equals(ui.selected)
                    || entry.getKey().equals("Lens") && ui.selected.equals("Zoom")));
        String action=ui.t(a.paused?"Resume":"Pause");
        if(!action.contentEquals(pause.title.getText())){
            pause.icon.setText(a.paused?"▶":"Ⅱ");pause.title.setText(action);pause.setContentDescription(action);
        }
        pause.setEnabled(!interrupted);
        boolean flash=Boolean.TRUE.equals(f.info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
        torch.setEnabled(flash);torch.setAlpha(flash?1f:.35f);torch.icon.setTextColor(f.torch?CameraUi.YELLOW:WHITE);
        mic.level=a.audio==null?Float.NaN:a.audio.peakDb;
        mic.invalidate();
    }

    private final class LevelMeter extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        float level=Float.NaN;
        LevelMeter(Context c){super(c);setBackground(ui.shape(GLASS,6));setContentDescription(ui.t("Microphone"));}
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);
            float inset=ui.dp(8),w=getWidth()-2*inset;
            String db=Float.isNaN(level)?"–":String.format(Locale.ROOT,"%.0f dBFS",level);
            paint.setTypeface(Typeface.MONOSPACE);paint.setTextSize(ui.dp(10));paint.setColor(DIM);
            canvas.drawText(ui.t("Microphone"),inset,getHeight()*.42f,paint);
            canvas.drawText(db,getWidth()-inset-paint.measureText(db),getHeight()*.42f,paint);
            float t=getHeight()*.58f,b=t+ui.dp(5);
            for(int i=0;i<20;i++){
                boolean lit=!Float.isNaN(level) && level>-60+3*i;
                paint.setColor(!lit?0xff414146:i<15?CameraUi.GREEN:i<18?CameraUi.YELLOW:CameraUi.RED);
                float left=inset+i*w/20;
                canvas.drawRect(left,t,left+w/20-ui.dp(1),b,paint);
            }
        }
    }
}
