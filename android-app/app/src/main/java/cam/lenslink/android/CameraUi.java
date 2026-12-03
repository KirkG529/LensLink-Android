package cam.lenslink.android;

import android.content.*;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.*;
import android.util.Range;
import android.widget.*;
import java.util.*;
import org.json.JSONObject;

final class CameraUi {
    static final int BLUE=0xff3d7bff, GREY=0xff8e8e93, AMBER=0xffff9f0a, GREEN=0xff30d158;
    static final int YELLOW=0xffffd60a, RED=0xffff453a, GLASS=0xbb202024;
    final CameraActivity a;
    final FrameLayout root, liveOverlay;
    final ScrollView setup;
    final LinearLayout form, controls, tray;
    final TextView notice, connection, connectionState, address, help, cameraTitle, cameraDetails, arm, liveStatus, pause, lens, opener;
    final View idleCover;
    final Switch microphone, reference;
    final ReleaseUpdates updates;
    final ProHud pro;
    final StandardControls standard;
    final TallyLight tallyLight;
    final LinearLayout topBar;
    HorizontalScrollView tabStrip;
    TextView autoDial,chooseLens,lockDial;
    LinearLayout extras;
    HorizontalScrollView extraStrip;
    String extraKey="";
    boolean pickingWhite;
    final TextView micSource,syncPill;
    final int background, card, ink, secondary, fill;
    boolean updating, trayOpen;

    CameraUi(CameraActivity activity) {
        a=activity;
        boolean dark=(a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        background=dark?0xff000000:0xfff2f2f7;
        fill=dark?0xff2c2c2e:0xffe3e3e8;
        card=dark?0xff1c1c1e:Color.WHITE;
        ink=dark?Color.WHITE:0xff151519;
        secondary=dark?0xffababaf:0xff626267;
        root=new FrameLayout(a);
        root.setBackgroundColor(Color.BLACK);
        a.setContentView(root);
        root.addView(a.image,frame(-1,-1,Gravity.CENTER));
        root.addView(a.guides,frame(-1,-1,Gravity.CENTER));
        setup=new ScrollView(a);
        setup.setFillViewport(true);
        setup.setBackgroundColor(background);
        root.addView(setup);
        FrameLayout widthLimit=new FrameLayout(a);
        setup.addView(widthLimit);
        form=column();
        form.setPadding(dp(20),dp(12),dp(20),dp(24));
        widthLimit.addView(form,frame(-1,-2,Gravity.TOP|Gravity.CENTER_HORIZONTAL));
        widthLimit.addOnLayoutChangeListener((v,l,top,r,b,ol,ot,or,ob)->{
            int width=Math.min(r-l,dp(600));
            if(width>0 && form.getLayoutParams().width!=width) form.post(()->form.setLayoutParams(frame(width,-2,Gravity.TOP|Gravity.CENTER_HORIZONTAL)));
        });
        TextView title=text("LensLink",34,ink,true);
        title.setAccessibilityHeading(true);
        form.addView(title);
        LinearLayout computer=group(12);
        LinearLayout summary=new LinearLayout(a);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        summary.setPadding(dp(16),dp(9),dp(14),dp(9));computer.addView(summary);
        ImageView monitor=new ImageView(a);monitor.setImageResource(R.drawable.ic_monitor);monitor.setColorFilter(GREY);
        summary.addView(monitor,new LinearLayout.LayoutParams(dp(32),dp(32)));
        LinearLayout labels=column();labels.setPadding(dp(12),0,dp(4),0);
        summary.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        connection=text("OBS Studio",17,ink,true);labels.addView(connection);
        connectionState=text("",14,secondary,false);labels.addView(connectionState);
        address=text("",13,BLUE,true);address.setPadding(dp(8),dp(8),dp(8),dp(8));
        address.setBackground(shape(fill,16));summary.addView(address);
        action(address,()->{
            android.content.ClipboardManager clipboard=a.getSystemService(android.content.ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("LensLink",a.address==null?"":a.address));
        });
        divider(computer);
        TextView how=row(computer,t("How to connect")+"  ›",BLUE);
        help=row(computer,t("Connection instructions"),secondary);
        help.setTextSize(14); help.setVisibility(View.GONE);
        action(how,()->help.setVisibility(help.getVisibility()==View.GONE?View.VISIBLE:View.GONE));
        TextView heading=text(t("Camera"),13,secondary,false); margin(form,heading,16);
        LinearLayout camera=group(4);
        cameraTitle=row(camera,t("Camera")+"  ›",ink); icon(cameraTitle,R.drawable.ic_camera,AMBER);
        cameraDetails=row(camera,"",secondary); cameraDetails.setTextSize(14);
        action(camera,()->a.cameraFormat());
        TextView start=actionRow(t("Start Camera"),BLUE,Color.WHITE,()->a.launch(),14); icon(start,R.drawable.ic_camera,Color.WHITE);
        arm=actionRow(t("Arm Remote Start"),fill,ink,()->{a.armed=!a.armed;a.announce(false);refresh();},6);
        icon(arm,R.drawable.ic_radio,ink);
        icon(actionRow(t("Mirror Screen"),fill,ink,a::shareScreen,6),R.drawable.ic_mirror,ink);
        LinearLayout sound=group(16);
        microphone=toggle(sound,"Send phone mic to OBS",0);
        micSource=row(sound,t("Microphone")+"  ›",secondary);
        action(micSource,()->{
            ArrayList<String> names=new ArrayList<>(),ids=new ArrayList<>();
            names.add(t("Auto"));ids.add("auto");
            for(android.media.AudioDeviceInfo dev:a.devices()){names.add(dev.getProductName().toString());ids.add("port:"+dev.getId());}
            ChoiceSheet sheet=new ChoiceSheet(this);
            sheet.page("Microphone",null);
            for(int i=0;i<ids.size();i++){
                String id=ids.get(i);
                sheet.row(names.get(i),"",id.equals(a.audioId),()->{
                    a.command(Json.object("cmd","mic","id",id));
                    sheet.dialog.dismiss();
                });
            }
            sheet.show();
        });
        divider(sound); reference=toggle(sound,"Auto lip-sync reference",1);
        LinearLayout settings=group(16); action(row(settings,a.getString(R.string.options_title)+"  ›",ink),()->new CameraOptions(a).show());
        divider(settings);
        LinearLayout updateRow=new LinearLayout(a);
        updateRow.setGravity(Gravity.CENTER_VERTICAL);
        updateRow.setPadding(dp(16),dp(7),dp(16),dp(7));updateRow.setMinimumHeight(dp(44));
        settings.addView(updateRow);
        TextView updateAction=text("",16,BLUE,false);
        updateRow.addView(updateAction,new LinearLayout.LayoutParams(0,-2,1));
        TextView installedVersion=text("",14,secondary,false);
        installedVersion.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        installedVersion.setPadding(dp(8),0,0,0);
        updateRow.addView(installedVersion,new LinearLayout.LayoutParams(-2,-2));
        updates=new ReleaseUpdates(a,updateRow,updateAction,installedVersion);
        notice=row(form,"",RED); notice.setMinHeight(0); notice.setPadding(0,0,0,0);
        liveOverlay=new FrameLayout(a); root.addView(liveOverlay);
        liveOverlay.setOnTouchListener(new PreviewGestures(a));
        LinearLayout bar=new LinearLayout(a);
        topBar=column();
        liveOverlay.addView(topBar,frame(-1,-2,Gravity.TOP));
        topBar.addView(bar);
        LinearLayout syncRow=new LinearLayout(a);topBar.addView(syncRow);
        syncPill=chip(syncRow,"",GLASS,Color.WHITE,()->{
            Wire.Peer peer=a.peer;
            if(peer!=null && a.syncState.equals("locked"))peer.json(12,Json.object("cmd","recalibrate"));
        });
        liveStatus=chip(bar,"",GLASS,Color.WHITE,()->a.cameraSettings());
        bar.addView(new View(a),new LinearLayout.LayoutParams(0,1,1));
        pause=chip(bar,"Ⅱ",GLASS,Color.WHITE,()->a.command(Json.object("cmd",a.paused?"resume_stream":"pause_stream")));
        TextView stop=chip(bar,"■",RED,Color.WHITE,()->{a.armed=false;a.stopCapture();});
        stop.setContentDescription(t("Stop camera"));
        controls=column(); controls.setGravity(Gravity.CENTER);
        liveOverlay.addView(controls,frame(-1,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL));
        LinearLayout lenses=new LinearLayout(a); lenses.setGravity(Gravity.CENTER); controls.addView(lenses);
        lens=text("1×",13,YELLOW,true);
        opener=chip(controls,"⌃",GLASS,Color.WHITE,()->{trayOpen=!trayOpen;refresh();});opener.setContentDescription(t("Camera controls"));
        liveOverlay.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            int target=Math.min(r-l-liveOverlay.getPaddingLeft()-liveOverlay.getPaddingRight(),dp(480));
            if(target>0 && controls.getLayoutParams().width!=target)
                controls.setLayoutParams(frame(target,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL));
        });
        tray=column();tray.setGravity(Gravity.CENTER);tray.setPadding(dp(14),dp(10),dp(14),dp(10));tray.setBackground(shape(0x99000000,16));controls.addView(tray);
        setupSlider();
        standard=new StandardControls(this,lenses,stop);
        LinearLayout.LayoutParams spacing=new LinearLayout.LayoutParams(-1,-2);spacing.topMargin=dp(12);
        tray.setLayoutParams(spacing);
        pro=new ProHud(this);liveOverlay.addView(pro,frame(-1,-1,Gravity.CENTER));
        tallyLight=new TallyLight(this);root.addView(tallyLight,frame(-1,-1,Gravity.CENTER));
        idleCover=new View(a);root.addView(idleCover,frame(-1,-1,Gravity.CENTER));idleCover.setVisibility(View.GONE);
        idleCover.setContentDescription(t("Camera controls"));action(idleCover,a::wakeControls);
        liveOverlay.setPadding(dp(16),dp(16),dp(16),dp(16));
        liveOverlay.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->positionLiveControls());
        root.setOnApplyWindowInsetsListener((v,i)->{
            setup.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            positionLiveControls();return i;
        });
        refresh();
    }

    void positionLiveControls(){
        int h=liveOverlay.getHeight(),w=liveOverlay.getWidth(),top=dp(16),bottom=dp(16),left=dp(16),right=dp(16);
        if(h>w && !a.proInterface && !a.guides.picture.isEmpty()){
            top=Math.max(top,Math.min(dp(78),Math.round(a.guides.picture.top)-dp(9)));
            bottom=Math.max(bottom,Math.min(dp(48),Math.round((h-a.guides.picture.bottom)*.55f)));
        }
        WindowInsets insets=root.getRootWindowInsets();
        if(insets!=null && insets.getDisplayCutout()!=null){
            DisplayCutout c=insets.getDisplayCutout();
            top=Math.max(top,c.getSafeInsetTop()+dp(4));bottom=Math.max(bottom,c.getSafeInsetBottom());
            left+=c.getSafeInsetLeft();right+=c.getSafeInsetRight();
        }
        if(left!=liveOverlay.getPaddingLeft() || right!=liveOverlay.getPaddingRight() || top!=liveOverlay.getPaddingTop() || bottom!=liveOverlay.getPaddingBottom())
            liveOverlay.setPadding(left,top,right,bottom);
    }
    String t(String key){
        switch(key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+","_")){
            case "how_to_connect": return a.getString(R.string.ll_how_to_connect);
            case "connection_instructions": return a.getString(R.string.ll_connection_instructions);
            case "lens": return a.getString(R.string.ll_lens);
            case "resolution": return a.getString(R.string.ll_resolution);
            case "frame_rate": return a.getString(R.string.ll_frame_rate);
            case "codec": return a.getString(R.string.ll_codec);
            case "color": return a.getString(R.string.ll_color);
            case "camera": return a.getString(R.string.ll_camera);
            case "start_camera": return a.getString(R.string.ll_start_camera);
            case "arm_remote_start": return a.getString(R.string.ll_arm_remote_start);
            case "disarm_remote_start": return a.getString(R.string.ll_disarm_remote_start);
            case "mirror_screen": return a.getString(R.string.ll_mirror_screen);
            case "microphone": return a.getString(R.string.ll_microphone);
            case "auto": return a.getString(R.string.ll_auto);
            case "send_phone_mic_to_obs": return a.getString(R.string.ll_send_phone_mic_to_obs);
            case "auto_lip_sync_reference": return a.getString(R.string.ll_auto_lip_sync_reference);
            case "settings": return a.getString(R.string.ll_settings);
            case "stop_camera": return a.getString(R.string.ll_stop_camera);
            case "flip_camera": return a.getString(R.string.ll_flip_camera);
            case "camera_controls": return a.getString(R.string.ll_camera_controls);
            case "waiting_for_camera": return a.getString(R.string.ll_waiting_for_camera);
            case "pause_picture_unavailable": return a.getString(R.string.ll_pause_picture_unavailable);
            case "tally_light": return a.getString(R.string.ll_tally_tally_light);
            case "on_air": return a.getString(R.string.ll_tally_on_air);
            case "in_preview": return a.getString(R.string.ll_tally_in_preview);
            case "connection_lost": return a.getString(R.string.ll_tally_connection_lost);
            case "calibrating_lip_sync": return a.getString(R.string.ll_tally_calibrating_lip_sync);
            case "lip_sync_locked": return a.getString(R.string.ll_tally_lip_sync_locked);
            case "low_battery": return a.getString(R.string.ll_tally_low_battery);
            case "red": return a.getString(R.string.ll_tally_red);
            case "amber": return a.getString(R.string.ll_tally_amber);
            case "green": return a.getString(R.string.ll_tally_green);
            case "blue": return a.getString(R.string.ll_tally_blue);
            case "purple": return a.getString(R.string.ll_tally_purple);
            case "white": return a.getString(R.string.ll_tally_white);
            case "pulse": return a.getString(R.string.ll_tally_pulse);
            case "reset_to_defaults": return a.getString(R.string.ll_tally_reset_to_defaults);
            case "move_up": return a.getString(R.string.ll_tally_move_up);
            case "move_down": return a.getString(R.string.ll_tally_move_down);
            case "pro_interface": return a.getString(R.string.ll_pro_interface);
            case "standard_interface": return a.getString(R.string.ll_standard_interface);
            case "format": return a.getString(R.string.ll_format);
            case "battery": return a.getString(R.string.ll_battery);
            case "tint": return a.getString(R.string.ll_tint);
            case "drop": return a.getString(R.string.ll_drop);
            case "paused": return a.getString(R.string.ll_paused);
            case "live": return a.getString(R.string.ll_live);
            case "waiting": return a.getString(R.string.ll_waiting);
            case "ready": return a.getString(R.string.ll_ready);
            case "armed": return a.getString(R.string.ll_armed);
            case "obs_connected": return a.getString(R.string.ll_obs_connected);
            case "not_connected": return a.getString(R.string.ll_not_connected);
            case "no_wi_fi_address": return a.getString(R.string.ll_no_wi_fi_address);
            case "resume": return a.getString(R.string.ll_resume);
            case "pause": return a.getString(R.string.ll_pause);
            case "focus": return a.getString(R.string.ll_focus);
            case "wb": return a.getString(R.string.ll_wb);
            case "ev": return a.getString(R.string.ll_ev);
            case "iso": return a.getString(R.string.ll_iso);
            case "shutter": return a.getString(R.string.ll_shutter);
            case "front_camera": return a.getString(R.string.ll_front_camera);
            case "rear_camera": return a.getString(R.string.ll_rear_camera);
            case "back": return a.getString(R.string.ll_back);
            case "done": return a.getString(R.string.ll_done);
            case "apply": return a.getString(R.string.ll_apply);
            case "camera_settings": return a.getString(R.string.ll_camera_settings);
            case "frame_guides": return a.getString(R.string.ll_frame_guides);
            case "stabilization": return a.getString(R.string.video_stabilization);
            case "anti_flicker": return a.getString(R.string.anti_flicker);
            case "calibrate": return a.getString(R.string.calibrate_wb);
            case "zoom": return a.getString(R.string.ll_zoom);
            case "exposure_compensation": return a.getString(R.string.ll_exposure_compensation);
            case "manual_iso_and_shutter": return a.getString(R.string.ll_manual_iso_and_shutter);
            case "auto_exposure": return a.getString(R.string.ll_auto_exposure);
            case "lock": return a.getString(R.string.ll_lock);
            case "unlock": return a.getString(R.string.ll_unlock);
            case "lock_exposure": return a.getString(R.string.ll_lock_exposure);
            case "unlock_exposure": return a.getString(R.string.ll_unlock_exposure);
            case "lock_white_balance": return a.getString(R.string.ll_lock_white_balance);
            case "auto_white_balance": return a.getString(R.string.ll_auto_white_balance);
            case "torch": return a.getString(R.string.ll_torch);
            case "video_codec": return a.getString(R.string.ll_video_codec);
            case "encoder_quality": return a.getString(R.string.ll_encoder_quality);
            case "zoom_factor": return a.getString(R.string.ll_zoom_factor);
            case "focus_0_near_1_far_": return a.getString(R.string.ll_focus_0_near_1_far_);
            case "manual": return a.getString(R.string.ll_manual);
            case "exposure_compensation_ev_": return a.getString(R.string.ll_exposure_compensation_ev_);
            case "shutter_denominator_1_s_": return a.getString(R.string.ll_shutter_denominator_1_s_);
            case "off": return a.getString(R.string.ll_off);
            case "grid": return a.getString(R.string.ll_grid);
            case "balanced": return a.getString(R.string.ll_balanced);
            case "maximum": return a.getString(R.string.ll_maximum);
            case "ae_af_lock": return a.getString(R.string.ll_ae_af_lock);
            case "face_priority_focus": return a.getString(R.string.ll_face_priority_focus);
            case "on": return a.getString(R.string.ll_on);
            case "sync_locked": return a.getString(R.string.ll_sync_locked);
            case "measuring_sync": return a.getString(R.string.ll_measuring_sync);
            case "recalibrating": return a.getString(R.string.ll_recalibrating);
            default: return key;
        }
    }
    String optionLabel(String key){
        if(key.startsWith("Rear "))return t("Rear camera")+" "+key.substring(5);
        if(key.startsWith("Front "))return t("Front camera")+" "+key.substring(6);
        if(key.equals("h264"))return "H.264";
        if(key.equals("hevc") || key.equals("sdr") || key.equals("hlg"))return key.toUpperCase(Locale.ROOT);
        return t(key);
    }
    int dp(float n){return Math.round(n*a.getResources().getDisplayMetrics().density);}
    FrameLayout.LayoutParams frame(int w,int h,int gravity){return new FrameLayout.LayoutParams(w,h,gravity);}
    LinearLayout column(){LinearLayout box=new LinearLayout(a);box.setOrientation(LinearLayout.VERTICAL);return box;}
    GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    TextView text(String label,int sp,int color,boolean bold){
        TextView view=new TextView(a);view.setText(label);view.setTextSize(sp);view.setTextColor(color);
        if(bold)view.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        return view;
    }
    void action(View v,Runnable fn){v.setOnClickListener(b->fn.run());v.setFocusable(true);}
    void margin(LinearLayout parent,View v,int top){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(top);parent.addView(v,lp);}
    LinearLayout group(int top){LinearLayout box=column();box.setBackground(shape(card,14));margin(form,box,top);return box;}
    void divider(LinearLayout box){View line=new View(a);line.setBackgroundColor(0x448e8e93);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,1);lp.leftMargin=dp(16);box.addView(line,lp);}
    TextView row(LinearLayout box,String label,int color){TextView v=text(label,16,color,false);v.setGravity(Gravity.CENTER_VERTICAL);v.setPadding(dp(16),dp(5),dp(16),dp(5));v.setMinHeight(dp(40));box.addView(v);return v;}
    void icon(TextView view,int id,int tint){
        android.graphics.drawable.Drawable drawable=a.getDrawable(id).mutate();
        drawable.setTint(tint);
        drawable.setBounds(0,0,dp(22),dp(22));
        view.setCompoundDrawablesRelative(drawable,null,null,null);
        view.setCompoundDrawablePadding(dp(8));
        view.setPadding(dp(16),view.getPaddingTop(),dp(16),view.getPaddingBottom());
    }
    TextView actionRow(String label,int bg,int color,Runnable fn,int top){TextView v=text(label,17,color,true);v.setBackground(shape(bg,14));v.setGravity(Gravity.CENTER);v.setMinHeight(dp(49));margin(form,v,top);action(v,fn);return v;}
    Switch toggle(LinearLayout box,String key,int mode){
        Switch sw=new Switch(a);sw.setText(t(key));sw.setTextColor(ink);sw.setTextSize(16);sw.setPadding(dp(16),0,dp(16),0);sw.setMinHeight(dp(49));
        sw.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        sw.setTrackTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},new int[]{BLUE,GREY}));
        box.addView(sw);sw.setOnCheckedChangeListener((b,on)->{if(!updating)a.audioMode(on?mode:2);});return sw;
    }
    TextView chip(LinearLayout box,String label,int bg,int fg,Runnable fn){
        TextView v=text(label,17,fg,true);v.setMinHeight(dp(44));v.setMinWidth(dp(44));v.setPadding(dp(12),0,dp(12),0);
        v.setGravity(Gravity.CENTER);v.setBackground(shape(bg,24));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
        lp.setMargins(dp(3),dp(2),dp(3),dp(2));box.addView(v,lp);action(v,fn);return v;
    }
    void refresh(){
        int systemUi=a.live?View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY:0;
        View decor=a.getWindow().getDecorView();
        if(decor.getSystemUiVisibility()!=systemUi)decor.setSystemUiVisibility(systemUi);
        tallyLight.refresh();
        setup.setVisibility(a.live?View.GONE:View.VISIBLE);
        liveOverlay.setVisibility(a.live?(idleCover.getVisibility()==View.VISIBLE?View.INVISIBLE:View.VISIBLE):View.GONE);
        if(!a.live)trayOpen=false;
        boolean professional=a.live && a.proInterface;
        topBar.setVisibility(professional?View.GONE:View.VISIBLE);
        controls.setVisibility(professional?View.GONE:View.VISIBLE);
        LinearLayout target=professional?pro.panel:controls;
        if(tray.getParent()!=target){
            ((ViewGroup)tray.getParent()).removeView(tray);
            target.addView(tray);
        }
        tabStrip.setVisibility(professional?View.GONE:View.VISIBLE);
        if(!trayOpen)pickingWhite=false;
        pro.showing(professional);
        boolean attached=a.peer!=null;
        boolean interrupted=a.paused && a.hold.reason().equals("camera");
        String state=a.live?(a.paused?(interrupted?"Waiting for camera":"Paused"):attached?"Live":"Waiting"):a.armed?(attached?"Ready":"Armed"):(attached?"OBS connected":"Not connected");
        int tone=a.live && attached && !a.paused?GREEN:state.equals("Not connected")?GREY:AMBER;
        connection.setText(a.hostName.isEmpty()?"OBS Studio":a.hostName);
        connectionState.setText("●  "+t(state));
        android.text.SpannableString colored=new android.text.SpannableString(connectionState.getText());
        colored.setSpan(new android.text.style.ForegroundColorSpan(tone),0,1,0);
        connectionState.setText(colored);
        address.setText(a.address==null || a.address.isEmpty()?t("No Wi-Fi address"):a.address);
        arm.setText(t(a.armed?"Disarm Remote Start":"Arm Remote Start"));
        if(a.feed!=null){
            cameraTitle.setText(t(a.feed.isFront()?"Front camera":"Rear camera")+"   ›");
            cameraDetails.setText(a.feed.resolution()+"   ·   "+a.feed.fps+" fps   ·   "+a.feed.codec.toUpperCase(Locale.ROOT)+(a.feed.color.equals("hlg")?"   ·   HDR":""));
            lens.setText(zoomLabel(a.feed.zoom*a.feed.lensFactor(a.feed.lens)));
            lens.setContentDescription(t("Zoom")+" "+lens.getText());
            standard.syncLens();
        }
        updating=true;microphone.setChecked(a.audioMode==0);reference.setChecked(a.audioMode==1);updating=false;
        micSource.setVisibility(a.audioMode==0?View.VISIBLE:View.GONE);
        String sync=a.syncState;
        boolean locked=sync.equals("locked"),measuring=sync.equals("measuring"),relocking=sync.equals("relocking");
        syncPill.setVisibility(attached && (locked || measuring || relocking)?View.VISIBLE:View.GONE);
        syncPill.setText(t(locked?"Sync locked":measuring?"Measuring sync":"Recalibrating")+(locked?"  ↻":""));
        syncPill.setTextColor(locked?GREEN:measuring?BLUE:AMBER);
        syncPill.setEnabled(locked);
        String liveLabel=state.equals("Waiting")?a.getString(R.string.waiting_obs):t(state);
        android.text.SpannableString status=new android.text.SpannableString("●  "+liveLabel+"   ﹀");
        status.setSpan(new android.text.style.ForegroundColorSpan(tone),0,1,0);
        status.setSpan(new android.text.style.ForegroundColorSpan(0x99ffffff),status.length()-1,status.length(),0);
        liveStatus.setTextColor(Color.WHITE);liveStatus.setText(status);
        int maxStatus=liveOverlay.getWidth()-liveOverlay.getPaddingLeft()-liveOverlay.getPaddingRight()-dp(104);
        if(maxStatus>0)liveStatus.setMaxWidth(maxStatus);
        pause.setEnabled(!interrupted);pause.setAlpha(interrupted?.55f:1f);
        standard.icon(pause,a.paused?R.drawable.ic_live_play:R.drawable.ic_live_pause,44,22,a.paused?BLUE:StandardControls.BUTTON);pause.setContentDescription(t(a.paused?"Resume":"Pause"));
        tray.setVisibility(trayOpen?View.VISIBLE:View.GONE);
        if(trayOpen)syncDial();
        standard.stylePanel();
    }
    String selected="EV";
    final Map<String,TextView> tabs=new LinkedHashMap<>();
    SeekBar dial;
    TextView value;
    void setupSlider(){
        HorizontalScrollView strip=new HorizontalScrollView(a);tabStrip=strip;
        strip.setHorizontalScrollBarEnabled(false);strip.setFillViewport(true);
        tray.addView(strip,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout choices=new LinearLayout(a);choices.setGravity(Gravity.CENTER);strip.addView(choices);
        for(String key:new String[]{"Zoom","Focus","WB","Tint","EV","ISO","Shutter","Torch"}){
            TextView choice=text(t(key),14,Color.WHITE,true);choice.setGravity(Gravity.CENTER);choice.setMinHeight(dp(44));choice.setPadding(dp(7),0,dp(7),0);
            tabs.put(key,choice);choices.addView(choice);action(choice,()->{selected=key;pickingWhite=false;syncDial();});
        }
        value=text("",15,YELLOW,true);value.setGravity(Gravity.CENTER);tray.addView(value);
        dial=new SeekBar(a);dial.setMax(100);dial.setProgressTintList(ColorStateList.valueOf(YELLOW));dial.setThumbTintList(ColorStateList.valueOf(YELLOW));dial.setContentDescription(t("Camera controls"));
        tray.addView(dial,new LinearLayout.LayoutParams(-1,dp(44)));
        dial.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
            public void onProgressChanged(SeekBar s,int i,boolean user){if(user && a.feed!=null)adjust(i/100.);}
        });
        extraStrip=new HorizontalScrollView(a);extraStrip.setHorizontalScrollBarEnabled(false);
        extraStrip.setFillViewport(true);extras=new LinearLayout(a);extras.setGravity(Gravity.CENTER);
        extraStrip.addView(extras);tray.addView(extraStrip,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout actions=new LinearLayout(a);actions.setGravity(Gravity.CENTER);tray.addView(actions);
        chooseLens=chip(actions,t("Lens"),GLASS,Color.WHITE,()->{
            pickLens();
        });
        autoDial=chip(actions,t("Auto"),GLASS,Color.WHITE,()->{
            if(selected.equals("Focus")) a.command(Json.object("cmd","focus","mode","auto"));
            else if(selected.equals("Zoom")) a.command(Json.object("cmd","zoom","value",1));
            else if(selected.equals("WB") || selected.equals("Tint")) a.command(Json.object("cmd","white_balance","mode","auto"));
            else if(selected.equals("Torch")) toggleTorch();
            else if(selected.equals("EV")) a.command(Json.object("cmd","exposure_bias","value",0));
            else a.command(Json.object("cmd","sensor_dial","parameter",selected,"fixed",false));
            syncDial();
        });
        lockDial=chip(actions,t("Lock"),GLASS,Color.WHITE,()->{
            CameraFeed f=a.feed;if(f==null)return;
            a.command(Json.object("cmd","lock","target",lockTarget(),"on",!dialLocked(f)));
            syncDial();
        });
        syncDial();
    }
    static String zoomLabel(double zoom){
        return (Math.abs(zoom-Math.rint(zoom))<.005?Long.toString(Math.round(zoom)):String.format(Locale.ROOT,"%.1f",zoom))+"×";
    }
    void toggleTorch(){
        CameraFeed f=a.feed;if(f!=null && f.hasTorch())a.command(Json.object("cmd","flashlight","on",!f.torch));
    }
    void openTorchDial(){
        if(a.feed==null || a.feed.dialRange("Torch")==null)return;
        selected="Torch";trayOpen=true;refresh();
    }
    void pickLens(){
        CameraFeed f=a.feed;if(f==null)return;
        ChoiceSheet sheet=new ChoiceSheet(this);sheet.page("Lens",null);
        for(String name:f.lenses.keySet()){
            sheet.row(name,zoomLabel(f.lensFactor(name)),name.equals(f.lens),()->{
                if(!name.equals(f.lens))a.command(Json.object("cmd","selectLens","label",name));
                sheet.dialog.dismiss();
            });
        }
        sheet.show();
    }
    private void syncExtras(CameraFeed f){
        if(!selected.equals("WB") && !selected.equals("Tint"))pickingWhite=false;
        String key=f.lens+"/"+f.color+"/"+selected+"/"+f.faceFocus+"/"+f.naturalMotion+"/"+pickingWhite;
        if(key.equals(extraKey))return;
        extraKey=key;extras.removeAllViews();
        if(selected.equals("Zoom")){
            for(double step:new double[]{1,2,3,5,10})if(step<=f.maxZoom())
                chip(extras,zoomLabel(step*f.lensFactor(f.lens)),GLASS,Color.WHITE,()->a.command(Json.object("cmd","zoom","value",step)));
        }else if(selected.equals("WB") || selected.equals("Tint")){
            for(int k:new int[]{3200,4300,5600})
                chip(extras,k+" K",GLASS,Color.WHITE,()->a.command(Json.object("cmd","white_balance","mode","locked","temperature",k,"tint",0)));
            if(a.feed.color.equals("sdr"))chip(extras,t("Calibrate"),GLASS,pickingWhite?YELLOW:Color.WHITE,()->{
                pickingWhite=!pickingWhite;syncDial();
                if(pickingWhite)Toast.makeText(a,a.getString(R.string.sample_neutral),Toast.LENGTH_SHORT).show();
            });
        }else if(selected.equals("Shutter") && f.color.equals("sdr")){
            chip(extras,a.getString(R.string.natural_motion),GLASS,f.naturalMotion?YELLOW:Color.WHITE,
                    ()->a.command(Json.object("cmd","natural_motion","on",!f.naturalMotion)));
        }else if(selected.equals("Focus") && f.supportsFaceFocus()){
            chip(extras,t("Face-priority focus"),GLASS,f.faceFocus?YELLOW:Color.WHITE,
                    ()->a.command(Json.object("cmd","focus","faces",!f.faceFocus)));
        }
        extraStrip.setVisibility(extras.getChildCount()==0?View.GONE:View.VISIBLE);
    }
    String lockTarget(){
        if(selected.equals("WB") || selected.equals("Tint"))return "whiteBalance";
        return selected.equals("Focus")?"focus":"exposure";
    }
    boolean dialLocked(CameraFeed f){
        switch(lockTarget()){
            case "focus":return f.focus>=0;
            case "whiteBalance":return f.whiteLocked;
            default:return f.exposureFixed();
        }
    }
    void syncDial(){
        CameraFeed f=a.feed;
        if(f==null){value.setText(t(selected));return;}
        String first=null;
        for(Map.Entry<String,TextView> tab:tabs.entrySet()){
            boolean supported=f.dialRange(tab.getKey())!=null;
            tab.getValue().setVisibility(supported?View.VISIBLE:View.GONE);
            if(supported && first==null)first=tab.getKey();
        }
        if(f.dialRange(selected)==null && first!=null)selected=first;
        for(Map.Entry<String,TextView> tab:tabs.entrySet()){
            boolean active=tab.getKey().equals(selected);
            tab.getValue().setSelected(active);
            tab.getValue().setTextColor(active?YELLOW:Color.WHITE);
        }
        Range<Double> range=f.dialRange(selected);
        dial.setEnabled(range!=null);
        chooseLens.setVisibility(selected.equals("Zoom")?View.VISIBLE:View.GONE);
        if(a.proInterface)syncExtras(f);else extraKey="";
        if(range==null){value.setText(t("Auto"));return;}
        boolean canLock=selected.equals("Focus") || (selected.equals("WB") || selected.equals("Tint"))
                && Boolean.TRUE.equals(f.info.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE))
                || selected.equals("EV") && Boolean.TRUE.equals(f.info.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE));
        lockDial.setVisibility(canLock?View.VISIBLE:View.GONE);
        lockDial.setText(t(dialLocked(f)?"Unlock":"Lock"));
        autoDial.setText(selected.equals("Zoom")?zoomLabel(f.lensFactor(f.lens)):selected.equals("Torch")?t(f.torch?"Off":"On"):t("Auto"));
        double reading;
        switch(selected){
            case "Zoom":reading=f.zoom;break;
            case "Tint":reading=f.tint;break;
            case "Torch":reading=f.torch?f.torchLevel:0;break;
            case "Focus": reading=f.focus>=0?f.focus:f.measuredFocus;break;
            case "WB": reading=f.temperature>0?f.temperature:5000;break;
            case "ISO": reading=f.iso>0?f.iso:f.measuredIso;break;
            case "Shutter": reading=f.shutter>0?f.shutter:f.measuredShutter;break;
            default: reading=f.ev;
        }
        double low=range.getLower(),high=range.getUpper(),actual=range.clamp(reading);
        double progress=(actual-low)/(high-low);
        if(selected.equals("ISO") || selected.equals("Shutter"))progress=Math.log(actual/low)/Math.log(high/low);
        if(selected.equals("Shutter"))progress=1-progress;
        dial.setProgress((int)Math.round(progress*100));
        if(standard!=null)standard.stylePanel();
        if(selected.equals("Torch"))value.setText(Math.round(100*reading/high)+"%");
        else if(selected.equals("Zoom"))value.setText(String.format(Locale.ROOT,"%.2f×",reading*f.lensFactor(f.lens)));
        else if(selected.equals("Tint"))value.setText(String.format(Locale.ROOT,"%+.0f",reading));
        else if(selected.equals("EV"))value.setText(String.format(Locale.ROOT,"%+.1f EV",reading));
        else if(selected.equals("Focus"))value.setText(f.focus<0?t("Auto"):String.format(Locale.ROOT,"%.2f",reading));
        else if(selected.equals("WB"))value.setText(f.sampledGains!=null?a.getString(R.string.sample_done):f.temperature<=0?t("Auto"):Math.round(reading)+" K");
        else if(selected.equals("ISO"))value.setText("ISO "+Math.round(reading));
        else value.setText("1/"+Math.round(1e9/Math.max(1,reading)));
    }
    void adjust(double fraction){
        CameraFeed f=a.feed;
        Range<Double> range=f.dialRange(selected);
        if(range==null)return;
        double low=range.getLower(),high=range.getUpper();
        double linear=low+fraction*(high-low);
        JSONObject j;
        if(selected.equals("Torch"))j=Json.object("cmd","flashlight","on",Math.round(linear)>0,"strength",Math.max(1,Math.round(linear)));
        else if(selected.equals("Zoom"))j=Json.object("cmd","zoom","value",linear);
        else if(selected.equals("Tint"))j=Json.object("cmd","white_balance","mode","locked","temperature",f.temperature>0?f.temperature:5000,"tint",linear);
        else if(selected.equals("Focus"))j=Json.object("cmd","focus","mode","locked","lensPosition",linear);
        else if(selected.equals("WB"))j=Json.object("cmd","white_balance","mode","locked","temperature",Math.round(linear),"tint",f.tint);
        else if(selected.equals("EV"))j=Json.object("cmd","exposure_bias","value",linear);
        else {
            long iso=f.iso>0?f.iso:f.measuredIso;
            long ns=f.shutter>0?f.shutter:f.measuredShutter;
            if(selected.equals("ISO"))iso=Math.round(low*Math.pow(high/low,fraction));
            else ns=Math.round(low*Math.pow(high/low,1-fraction));
            j=Json.object("cmd","sensor_dial","parameter",selected,"fixed",true,"value",selected.equals("ISO")?iso:ns);
        }
        a.command(j);
    }
}
