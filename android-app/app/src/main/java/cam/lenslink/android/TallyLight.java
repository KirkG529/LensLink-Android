package cam.lenslink.android;

import android.animation.ValueAnimator;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import java.util.*;

/** A local monitor overlay. The camera encoder never receives this surface. */
final class TallyLight extends View {
    enum Status {
        AIR("On air","Red"), PREVIEW("In preview","Amber"), LOST("Connection lost","Off"),
        CALIBRATING("Calibrating lip-sync","Off"), LOCKED("Lip-sync locked","Off"), BATTERY("Low battery","Off");
        final String label,initial;
        Status(String label,String initial){this.label=label;this.initial=initial;}
    }
    static final String[] colors={"Off","Red","Amber","Green","Blue","Purple","White"};
    static final int[] palette={0,0xffff3b30,0xffff9f0a,0xff30d158,0xff3d7bff,0xffbf5af2,0xffffffff};
    final CameraActivity activity;
    final CameraUi ui;
    final SharedPreferences prefs;
    final List<Status> order=new ArrayList<>();
    final EnumSet<Status> active=EnumSet.noneOf(Status.class);
    final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    final BatteryManager battery;
    final PowerManager power;
    final AccessibilityManager accessibility;
    Status light;
    int color;
    boolean pulse,watching,low,lost,showName;
    long since;
    final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent event){readBattery();refresh();}
    };

    TallyLight(CameraUi ui){
        super(ui.a);
        this.ui=ui;activity=ui.a;
        prefs=activity.getSharedPreferences("tally",Context.MODE_PRIVATE);
        for(String saved:prefs.getString("order","").split(",")){
            try{Status status=Status.valueOf(saved);if(!order.contains(status))order.add(status);}
            catch(IllegalArgumentException unknown){}
        }
        for(Status status:Status.values())if(!order.contains(status))order.add(status);
        battery=activity.getSystemService(BatteryManager.class);
        power=activity.getSystemService(PowerManager.class);
        accessibility=activity.getSystemService(AccessibilityManager.class);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void readBattery(){
        int percent=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        low=!battery.isCharging() && (power.isPowerSaveMode() || (percent>=0 && percent<=20));
    }
    String chosen(Status s){
        String color=prefs.getString(s.name(),s.initial);
        return Arrays.asList(colors).contains(color)?color:s.initial;
    }
    void refresh(){
        boolean stream=activity.visible && activity.live;
        boolean named=stream && (accessibility.isTouchExplorationEnabled() ||
                android.provider.Settings.Secure.getInt(activity.getContentResolver(),"high_text_contrast_enabled",0)!=0);
        if(watching!=stream){
            watching=stream;
            if(stream){
                IntentFilter filter=new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
                filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
                activity.registerReceiver(receiver,filter);
                readBattery();
            }else{activity.unregisterReceiver(receiver);lost=false;}
        }
        active.clear();
        if(stream){
            if(activity.tally.equals("On air"))active.add(Status.AIR);
            else if(activity.tally.equals("Preview"))active.add(Status.PREVIEW);
            if(lost && activity.peer==null)active.add(Status.LOST);
            if(activity.syncState.equals("locked"))active.add(Status.LOCKED);
            if(activity.syncState.equals("measuring") || activity.syncState.equals("relocking"))active.add(Status.CALIBRATING);
            if(low)active.add(Status.BATTERY);
        }
        Status next=null;int tint=0;
        for(Status s:order)if(active.contains(s)){
            tint=palette[Arrays.asList(colors).indexOf(chosen(s))];
            if(tint!=0){next=s;break;}
        }
        boolean breathing=next!=null && prefs.getBoolean(next.name()+".pulse",false);
        if(next!=light || tint!=color || breathing!=pulse || named!=showName){
            showName=named;
            light=next;color=tint;pulse=breathing;since=SystemClock.uptimeMillis();
            String name=next==null?null:ui.t(next.label);
            setContentDescription(name);
            setImportantForAccessibility(next==null?IMPORTANT_FOR_ACCESSIBILITY_NO:IMPORTANT_FOR_ACCESSIBILITY_YES);
            if((next==Status.AIR || next==Status.LOST) && accessibility.isTouchExplorationEnabled())announceForAccessibility(name);
            invalidate();
        }
    }

    @Override protected void onDraw(Canvas c){
        if(light==null)return;
        float thick=ui.dp(light==Status.AIR?6:4);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(thick);paint.setColor(color);
        if(pulse && ValueAnimator.areAnimatorsEnabled()){
            double phase=(SystemClock.uptimeMillis()-since)*Math.PI/900;
            paint.setAlpha((int)(255*(.675+.325*Math.cos(phase))));
            postInvalidateDelayed(40);
        }
        float edge=thick/2;
        c.drawRect(edge,edge,getWidth()-edge,getHeight()-edge,paint);
        if(showName){
            String name=ui.t(light.label);
            paint.setStyle(Paint.Style.FILL);paint.setTextSize(ui.dp(13));paint.setTypeface(Typeface.DEFAULT_BOLD);
            float right=getWidth()-ui.dp(10),top=ui.dp(getWidth()>getHeight()?47:98),width=paint.measureText(name)+ui.dp(16);
            paint.setColor(0xe6000000);c.drawRoundRect(right-width,top,right,top+ui.dp(24),ui.dp(12),ui.dp(12),paint);
            paint.setColor(Color.WHITE);c.drawText(name,right-width+ui.dp(8),top+ui.dp(17),paint);
        }
    }

    void settings(){ChoiceSheet sheet=new ChoiceSheet(ui);overview(sheet);sheet.show();}
    private void overview(ChoiceSheet sheet){
        sheet.page("Tally light",null);
        for(Status entry:order)sheet.row(entry.label,ui.t(chosen(entry)),false,()->detail(sheet,entry));
        sheet.row("Reset to defaults","",false,()->{
            prefs.edit().clear().apply();order.clear();Collections.addAll(order,Status.values());refresh();overview(sheet);
        });
    }
    private void detail(ChoiceSheet sheet,Status entry){
        sheet.page(entry.label,()->overview(sheet));
        sheet.row("Color",ui.t(chosen(entry)),false,()->sheet.options("Color",colors,chosen(entry),()->detail(sheet,entry),
                value->{prefs.edit().putString(entry.name(),value).apply();refresh();}));
        if(!chosen(entry).equals("Off")){
            String key=entry.name()+".pulse";boolean enabled=prefs.getBoolean(key,false);
            sheet.row("Pulse",ui.t(enabled?"On":"Off"),false,()->{
                prefs.edit().putBoolean(key,!enabled).apply();refresh();detail(sheet,entry);
            });
        }
        int index=order.indexOf(entry);
        if(index>0)sheet.row("Move up","",false,()->move(sheet,index,-1));
        if(index+1<order.size())sheet.row("Move down","",false,()->move(sheet,index,1));
    }
    private void move(ChoiceSheet sheet,int index,int offset){
        Collections.swap(order,index,index+offset);
        StringJoiner saved=new StringJoiner(",");for(Status s:order)saved.add(s.name());
        prefs.edit().putString("order",saved.toString()).apply();refresh();overview(sheet);
    }
}
