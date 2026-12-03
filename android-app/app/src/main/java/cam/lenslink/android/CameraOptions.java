package cam.lenslink.android;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.util.function.Consumer;

/** Phone-width grouped options sheet, with controls bound to the active camera. */
final class CameraOptions {
    private final CameraActivity a;
    private final CameraUi ui;
    private final ChoiceSheet sheet;
    private LinearLayout card;
    private static final int GOLD=0xffedbf26, ORANGE=0xfff29632, INDIGO=0xff5958dc,
            GRAY=0xff8e8e93, GREEN=0xff60c65c, BLUE=0xff5078fa;

    CameraOptions(CameraActivity a){this.a=a;ui=a.ui;sheet=new ChoiceSheet(ui,true);}
    void show(){overview();sheet.show();}
    private int d(int n){return ui.dp(n);}
    private void section(int title){
        TextView name=ui.text(a.getString(title),15,ui.secondary,true);
        name.setPadding(d(18),d(18),0,d(8));name.setAccessibilityHeading(true);sheet.rows.addView(name);
        card=ui.column();card.setBackground(ui.shape(ui.card,22));sheet.rows.addView(card);
    }
    private LinearLayout row(int label,int symbol,int color){
        if(card.getChildCount()>0){
            View line=new View(a);line.setBackgroundColor(0x338e8e93);
            LinearLayout.LayoutParams divider=new LinearLayout.LayoutParams(-1,1);divider.leftMargin=d(60);divider.rightMargin=d(16);card.addView(line,divider);
        }
        LinearLayout row=new LinearLayout(a);row.setGravity(Gravity.CENTER_VERTICAL);row.setMinimumHeight(d(52));
        row.setPadding(d(16),d(6),d(16),d(6));card.addView(row);
        ImageView icon=new ImageView(a);icon.setImageResource(symbol);icon.setColorFilter(Color.WHITE);
        icon.setBackground(ui.shape(color,7));icon.setPadding(d(5),d(5),d(5),d(5));row.addView(icon,new LinearLayout.LayoutParams(d(29),d(29)));
        TextView title=ui.text(a.getString(label),16,ui.ink,false);title.setPadding(d(12),0,d(6),0);
        row.addView(title,new LinearLayout.LayoutParams(0,-2,1));return row;
    }
    private final class OptionSwitch extends Switch {
        private final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        OptionSwitch(){super(CameraOptions.this.a);}
        @Override public void onMeasure(int w,int h){setMeasuredDimension(d(62),d(40));}
        @Override protected void onDraw(android.graphics.Canvas canvas){
            float top=(getHeight()-d(28))/2f,width=getWidth();
            paint.setColor(isChecked()?BLUE:0xffc5c5c8);
            canvas.drawRoundRect(0,top,width,top+d(28),d(14),d(14),paint);
            float left=isChecked()?width-d(39):d(2);
            paint.setColor(Color.WHITE);
            canvas.drawRoundRect(left,top+d(2),left+d(37),top+d(26),d(12),d(12),paint);
        }
    }
    private void toggle(int label,int icon,int color,boolean on,boolean enabled,Consumer<Boolean> change){
        LinearLayout row=row(label,icon,color);
        Switch toggle=new OptionSwitch();toggle.setChecked(on);toggle.setContentDescription(a.getString(label));
        toggle.setTrackTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},new int[]{BLUE,0xffbdbdc3}));
        toggle.setThumbTintList(ColorStateList.valueOf(Color.WHITE));toggle.setSwitchMinWidth(d(49));row.addView(toggle);
        toggle.setEnabled(enabled);row.setAlpha(enabled?1f:.5f);
        if(enabled){toggle.setOnCheckedChangeListener((v,checked)->change.accept(checked));ui.action(row,toggle::toggle);}
    }
    private void link(int label,int icon,int color,String detail,Runnable open){
        LinearLayout row=row(label,icon,color);TextView value=ui.text(detail,16,detail.equals("›")?ui.secondary:BLUE,false);
        row.addView(value);ui.action(row,open);
    }
    void overview(){
        sheet.page(a.getString(R.string.options_title),null);
        CameraFeed f=a.feed;
        if(f!=null){
            section(R.string.opt_camera);
            toggle(R.string.opt_face,R.drawable.ic_live_face,GOLD,f.faceFocus,f.supportsFaceFocus(),v->a.command(Json.object("cmd","focus","faces",v)));
            toggle(R.string.opt_motion,R.drawable.ic_live_aperture,GOLD,f.naturalMotion,f.manualExposure() && f.color.equals("sdr"),
                    v->a.command(Json.object("cmd","natural_motion","on",v)));
            link(R.string.opt_stab,R.drawable.ic_live_stabilize,GOLD,ui.t(f.stabilization?"On":"Off")+"  ⌃",
                    ()->sheet.options(a.getString(R.string.opt_stab),f.hasStabilization()?new String[]{"Off","On"}:new String[]{"Off"},
                            f.stabilization?"On":"Off",this::overview,v->a.command(Json.object("cmd","stabilization","mode",v.equals("On")?"standard":"off"))));
            toggle(R.string.opt_remember,R.drawable.ic_live_clock,ORANGE,f.rememberSettings(),true,v->{
                f.preferences.edit().putBoolean("rememberSettings",v).apply();if(v){f.rememberLens();f.rememberFormat();}
            });
        }
        section(R.string.opt_live);
        String[] modes={"standard","clean","dim"};
        String[] names={a.getString(R.string.opt_standard),a.getString(R.string.opt_clean),a.getString(R.string.opt_dim)};
        int index=Math.max(0,java.util.Arrays.asList(modes).indexOf(a.idleMode()));
        link(R.string.opt_idle,R.drawable.ic_live_moon,INDIGO,names[index]+"  ⌃",
                ()->sheet.options(a.getString(R.string.opt_idle),names,names[index],this::overview,value->{
                    a.getPreferences(0).edit().putString("idleView",modes[java.util.Arrays.asList(names).indexOf(value)]).apply();a.wakeControls();
                }));
        link(R.string.opt_tally,R.drawable.ic_live_bulb,CameraUi.RED,"›",ui.tallyLight::settings);
        section(R.string.opt_remote);
        toggle(R.string.opt_arm,R.drawable.ic_live_play,GREEN,a.getPreferences(0).getBoolean("armOnOpen",false),true,
                v->a.getPreferences(0).edit().putBoolean("armOnOpen",v).apply());
        section(R.string.opt_advanced);
        if(f!=null){
            link(R.string.opt_fps,R.drawable.ic_live_gauge,GRAY,f.fps+" fps  ›",()->a.frameRates(sheet,this::overview));
            link(R.string.opt_diag,R.drawable.ic_monitor,GRAY,"›",()->{
                sheet.page(a.getString(R.string.opt_diag),this::overview);
                sheet.row(android.os.Build.MANUFACTURER+" "+android.os.Build.MODEL,"",false,()->{});
                sheet.row(ui.t("Lens"),f.lens,false,()->{});
                sheet.row(ui.t("Resolution"),f.resolution()+" · "+f.codec,false,()->{});
                sheet.row(ui.t("Frame rate"),java.util.Arrays.toString(a.formatValues(f.state(),"frameRates"))+" fps",false,()->{});
            });
        }
        toggle(R.string.opt_pro,R.drawable.ic_camera,BLUE,a.proInterface,true,a::setProInterface);
        if(f!=null)link(R.string.opt_more,R.drawable.ic_live_panel,GRAY,"›",a::moreCameraSettings);
    }
}
