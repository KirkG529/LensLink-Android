package cam.lenslink.android;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.display.DisplayManager;
import android.media.*;
import android.os.*;
import android.util.Size;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.net.*;
import java.util.*;

public final class CameraActivity extends Activity implements Wire.Events, CameraFeed.Events, PhoneAudio.Output {
    final Handler main = new Handler(Looper.getMainLooper());
    final PauseController hold=new PauseController(this);
    CameraFeed feed;
    Wire wire;
    volatile Wire.Peer peer;
    PhoneAudio audio;
    Surface preview;
    TextureView image;
    FrameGuides guides;
    final String[] guideChoices={"off","grid","2.39","1.85","4:3"};
    TextView status;
    CameraUi ui;
    String hostName="",hostTransport="";
    boolean armed,proInterface;
    int audioMode;
    boolean referenceRequested=true;
    String syncState="off";
    boolean live, paused, visible;
    String audioId = "auto", tally = "";
    String address;
    boolean sharing;
    final DisplayManager.DisplayListener displayChanges=new DisplayManager.DisplayListener(){
        @Override public void onDisplayAdded(int id){}
        @Override public void onDisplayRemoved(int id){}
        @Override public void onDisplayChanged(int id){ updatePreview(); }
    };
    final Runnable screenStopped=()->{
        sharing=false;
        if(visible && permitted())listen();
    };
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        armed=getPreferences(MODE_PRIVATE).getBoolean("armOnOpen",false);
        audioMode=getPreferences(MODE_PRIVATE).getInt("audioMode",0);
        proInterface=getPreferences(MODE_PRIVATE).getBoolean("proInterface",false);
        image=new TextureView(this);
        guides=new FrameGuides(this);
        ui=new CameraUi(this);
        status=ui.notice;
        image.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture t,int w,int h) {
                preview = new Surface(t);
                updatePreview();
                if (live) launch();
            }
            public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h) {
                if(live && feed!=null)t.setDefaultBufferSize(feed.previewWidth,feed.previewHeight);
                updatePreview();
            }
            public boolean onSurfaceTextureDestroyed(SurfaceTexture t) {
                stopCapture();
                if (preview != null) preview.release();
                preview = null;
                return true;
            }
            public void onSurfaceTextureUpdated(SurfaceTexture t) {}
        });
        if (!permitted()) requestPermissions(new String[]{Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO},1);
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==ReleaseUpdates.INSTALL_PERMISSION){ui.updates.permissionReturned();return;}
        if(request!=22 || result!=RESULT_OK || data==null) return;
        sharing=true;
        closeCameraSource();
        startForegroundService(new Intent(this,ScreenService.class).putExtra("consent",data));
        status.setText("Sharing screen - add LensLink Screen in OBS");
    }
    void shareScreen() {
        if(sharing || ScreenService.active) stopService(new Intent(this,ScreenService.class));
        else startActivityForResult(getSystemService(android.media.projection.MediaProjectionManager.class).createScreenCaptureIntent(),22);
    }
    void audioMode(int value) {
        if(audioMode==value) return;
        audioMode=value;
        referenceRequested=true;
        getPreferences(MODE_PRIVATE).edit().putInt("audioMode",value).apply();
        try { if(live) changeAudio(); state(); display(); } catch(Exception e) { failure(e.toString()); }
    }
    void cameraFormat() {
        if(feed==null) return;
        ChoiceSheet sheet=new ChoiceSheet(ui);
        formatPage(sheet);
        sheet.show();
    }
    void formatPage(ChoiceSheet sheet) {
        sheet.page("Camera",null);
        JSONObject capabilities=feed.state();
        String[] lenses=feed.lenses.keySet().toArray(new String[0]);
        sheet.row("Lens",ui.optionLabel(feed.lens)+"   ›",false,()->
                sheet.options("Lens",lenses,feed.lens,()->formatPage(sheet),
                        value->command(Json.object("cmd","selectLens","label",value))));
        formatRow(sheet,capabilities,"Resolution","resolutions","resolution",feed.resolution());
        sheet.row("Frame rate",feed.fps+" fps   ›",false,()->frameRates(sheet,()->formatPage(sheet)));
        formatRow(sheet,capabilities,"Codec","codecs","codec",feed.codec);
        formatRow(sheet,capabilities,"Color","colors","color",feed.color);
    }
    void formatRow(ChoiceSheet sheet,JSONObject caps,String label,String key,String field,String current) {
        String[] values=formatValues(caps,key);
        if(values.length==0)return;
        sheet.row(label,ui.optionLabel(current)+"   ›",false,()->
                sheet.options(label,values,current,()->formatPage(sheet),
                        value->command(Json.object("cmd","set_format",field,value))));
    }
    void cameraSettings(){new CameraOptions(this).show();}
    void moreCameraSettings() {
        if(feed==null) return;
        List<String> items=new ArrayList<>(Arrays.asList("Frame guides","Tally light","Color","Zoom"));
        if(feed.dialRange("Focus")!=null)items.add("Focus");
        if(feed.supportsFaceFocus())items.add("Face-priority focus");
        if(feed.dialRange("EV")!=null)items.add("Exposure compensation");
        if(feed.manualExposure())items.addAll(Arrays.asList("Manual ISO and shutter","Auto exposure"));
        if(Boolean.TRUE.equals(feed.info.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE)))
            items.add(feed.exposureLocked?"Unlock exposure":"Lock exposure");
        if(Boolean.TRUE.equals(feed.info.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE)))
            items.add(feed.whiteLocked?"Auto white balance":"Lock white balance");
        if(Boolean.TRUE.equals(feed.info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)))items.add("Torch");
        items.addAll(Arrays.asList("Frame rate","Video codec","Encoder quality"));
        if(live)items.add(0,"Format");
        if(feed.hasStabilization())items.add("Stabilization");
        if(feed.flickerChoices().length>1)items.add("Anti-flicker");
        items.add(0,proInterface?"Standard interface":"Pro interface");
        choose("Camera settings",items.toArray(new String[0]),option->{
            switch(option) {
                case "Standard interface": case "Pro interface":
                    setProInterface(option.equals("Pro interface"));break;
                case "Format": cameraFormat();break;
                case "Stabilization":
                    choose(option,new String[]{"On","Off"},v->command(Json.object("cmd","stabilization","mode",v.equals("On")?"standard":"off")));break;
                case "Anti-flicker":
                    choose(option,feed.flickerChoices(),v->command(Json.object("cmd","anti_flicker","mode",v.replace(" Hz","").toLowerCase(Locale.ROOT))));break;
                case "Face-priority focus":
                    ChoiceSheet toggle=new ChoiceSheet(ui);
                    toggle.options(option,new String[]{"On","Off"},feed.faceFocus?"On":"Off",null,
                            v->command(Json.object("cmd","focus","faces",v.equals("On"))));
                    toggle.show(); break;
                case "Tally light": ui.tallyLight.settings();break;
                case "Frame guides": choose(option,guideChoices,v->command(Json.object("cmd","monitor","guide",v))); break;
                case "Color": choose(option,feed.hlgAvailable()?new String[]{"sdr","hlg"}:new String[]{"sdr"},v->command(Json.object("cmd","set_format","color",v))); break;
                case "Zoom": number("Zoom factor",feed.zoom,value -> command(Json.object("cmd","zoom","value",value))); break;
                case "Focus": choose("Focus",new String[]{"Auto","Manual"},mode->{
                    if(mode.equals("Auto")) command(Json.object("cmd","focus","mode","auto"));
                    else number("Focus (0 near, 1 far)",0.5,value -> command(Json.object("cmd","focus","mode","locked","lensPosition",value)));
                }); break;
                case "Exposure compensation": number("Exposure compensation (EV)",feed.ev,value->command(Json.object("cmd","exposure_bias","value",value))); break;
                case "Manual ISO and shutter":
                    if(!feed.manualExposure()) { status.setText("Manual exposure unavailable on this lens"); break; }
                    number("ISO",200,iso->number("Shutter denominator (1/s)",60,
                            speed->{ if(iso>0 && speed>0) command(Json.object("cmd","exposure","mode","manual","iso",iso.intValue(),"shutterSeconds",1/speed)); })); break;
                case "Auto exposure": command(Json.object("cmd","exposure","mode","auto")); break;
                case "Lock exposure": case "Unlock exposure": command(Json.object("cmd","lock","target","exposure","on",option.startsWith("Lock"))); break;
                case "Lock white balance": case "Auto white balance": command(Json.object("cmd","lock","target","whiteBalance","on",option.startsWith("Lock"))); break;
                case "Torch": command(Json.object("cmd","flashlight","on",!feed.torch)); break;
                case "Frame rate": { ChoiceSheet sheet=new ChoiceSheet(ui);frameRates(sheet,null);sheet.show();break; }
                case "Video codec": chooseFormat(option,"codecs","codec",feed.codec); break;
                case "Encoder quality": choose(option,new String[]{"balanced","maximum"},v->command(Json.object("cmd","set_quality","quality",v))); break;
            }
        });
    }
    String[] formatValues(JSONObject capabilities,String key){
        JSONArray options=capabilities.optJSONArray(key);
        String[] values=new String[options==null?0:options.length()];
        for(int i=0;i<values.length;i++)values[i]=options.optString(i);
        return values;
    }
    void frameRates(ChoiceSheet sheet,Runnable up) {
        Size current=new Size(feed.width,feed.height);
        Map<String,JSONObject> choices=new LinkedHashMap<>();
        String selected=null;
        for(int rate:feed.captureRates.candidates()) {
            Size chosen=current;
            if(!feed.supportsFormat(current,rate,feed.codec)) {
                chosen=null;
                for(Size size:feed.sizes()) {
                    if(size.getWidth()*9!=size.getHeight()*16 || !feed.supportsFormat(size,rate,feed.codec))continue;
                    if(chosen==null || Math.abs(size.getHeight()-feed.height)<Math.abs(chosen.getHeight()-feed.height))chosen=size;
                }
                if(chosen==null)continue;
            }
            String resolution=chosen.getHeight()==2160?"4K":chosen.getHeight()+"p";
            String label=rate+" fps"+(chosen.equals(current)?"":" · "+resolution);
            if(rate==feed.fps)selected=label;
            choices.put(label,Json.object("cmd","set_format","fps",rate,"resolution",resolution));
        }
        sheet.options("Frame rate",choices.keySet().toArray(new String[0]),selected,up,key->command(choices.get(key)));
    }
    void chooseFormat(String label,String capability,String field,String current){
        String[] values=formatValues(feed.state(),capability);
        if(values.length==0)return;
        ChoiceSheet picker=new ChoiceSheet(ui);
        picker.options(label,values,current,null,value->command(Json.object("cmd","set_format",field,value)));
        picker.show();
    }
    void number(String title,double value,java.util.function.Consumer<Double> apply) {
        EditText field = new EditText(this);
        field.setSingleLine(); field.setText(String.valueOf(value)); field.selectAll();
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        new AlertDialog.Builder(this).setTitle(ui.t(title)).setView(field).setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(ui.t("Apply"),(d,w)->{
                    try {
                        double v=Double.parseDouble(field.getText().toString());
                        if(Double.isFinite(v)) apply.accept(v);
                    } catch(NumberFormatException ignored) { status.setText("Enter a number"); }
                }).show();
    }
    interface Choice { void set(String value); }
    void choose(String title,String[] values,Choice choice) {
        ChoiceSheet sheet=new ChoiceSheet(ui);
        sheet.options(title,values,null,null,choice::set);
        sheet.show();
    }
    boolean permitted() { return checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED; }
    @Override public void onRequestPermissionsResult(int code,String[] names,int[] results) {
        super.onRequestPermissionsResult(code,names,results);
        if(visible && permitted()) listen(); else status.setText("Camera permission required");
    }
    @Override protected void onStart() { super.onStart(); visible=true;
        ui.updates.check(false);
        getSystemService(DisplayManager.class).registerDisplayListener(displayChanges,main);
        ScreenService.stopListeners.add(screenStopped);
        sharing=ScreenService.active;
        if(permitted()) listen(); }
    void listen() {
        if(wire!=null || sharing || ScreenService.active) return;
        try {
            feed = new CameraFeed(this,main,this);
            wire = new Wire(this,this); wire.start();
            address = addresses(); display();
        } catch(Exception e) { status.setText(e.toString()); }
    }
    String addresses() throws Exception {
        List<String> result = new ArrayList<>();
        for (NetworkInterface net : Collections.list(NetworkInterface.getNetworkInterfaces()))
            if (net.isUp()) for (InetAddress ip : Collections.list(net.getInetAddresses()))
                if(ip instanceof Inet4Address && !ip.isLoopbackAddress()) result.add(ip.getHostAddress());
        return String.join(" / ",result);
    }
    private final Runnable idleTimeout=()->{
        if(!live || !visible || ui==null || idleMode().equals("standard") || !hasWindowFocus())return;
        ui.liveOverlay.setVisibility(View.INVISIBLE);
        boolean dim=idleMode().equals("dim");
        ui.idleCover.setBackgroundColor(dim?android.graphics.Color.BLACK:android.graphics.Color.TRANSPARENT);
        ui.idleCover.setVisibility(View.VISIBLE);
        if(dim){WindowManager.LayoutParams lp=getWindow().getAttributes();lp.screenBrightness=.02f;getWindow().setAttributes(lp);}
    };
    String idleMode(){return getPreferences(MODE_PRIVATE).getString("idleView","standard");}
    void wakeControls(){
        main.removeCallbacks(idleTimeout);
        if(ui!=null && ui.idleCover.getVisibility()==View.VISIBLE){
            ui.idleCover.setVisibility(View.GONE);ui.liveOverlay.setVisibility(live?View.VISIBLE:View.GONE);
            WindowManager.LayoutParams lp=getWindow().getAttributes();lp.screenBrightness=-1f;getWindow().setAttributes(lp);
        }
        if(live && !idleMode().equals("standard"))main.postDelayed(idleTimeout,10000);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        if(ui!=null && ui.idleCover.getVisibility()!=View.VISIBLE && event.getActionMasked()==MotionEvent.ACTION_DOWN)wakeControls();
        return super.dispatchTouchEvent(event);
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);if(focused && ui!=null)wakeControls();
    }
    @Override protected void onStop() {
        wakeControls();main.removeCallbacks(idleTimeout);
        visible=false;
        getSystemService(DisplayManager.class).unregisterDisplayListener(displayChanges);
        ScreenService.stopListeners.remove(screenStopped);
        closeCameraSource();
        super.onStop();
    }
    void closeCameraSource() {
        armed=false; stopCapture();
        if(wire!=null) wire.close();
        wire=null; peer=null; feed=null; referenceRequested=true;syncState="off";tally="";hostName="";hostTransport="";
    }
    void display() {
        if(feed==null || feed.tapPoint==null)guides.clearFocusMarker();
        if(ui!=null) ui.refresh();
    }
    // TextureView already accounts for the sensor mount angle, but stretches that
    // image to the view. Undo that stretch, rotate with the display and aspect-fit.
    static Matrix previewTransform(int width,int height,int bufferWidth,int bufferHeight,
                                   int sensorDegrees,int displayQuarterTurns) {
        boolean mountedSideways=sensorDegrees%180!=0;
        float naturalWidth=mountedSideways?bufferHeight:bufferWidth;
        float naturalHeight=mountedSideways?bufferWidth:bufferHeight;
        boolean displaySideways=displayQuarterTurns%2!=0;
        float scale=Math.min(width/(displaySideways?naturalHeight:naturalWidth),
                height/(displaySideways?naturalWidth:naturalHeight));
        Matrix matrix=new Matrix();
        matrix.setTranslate(-width/2f,-height/2f);
        matrix.postScale(naturalWidth/width,naturalHeight/height);
        matrix.postRotate(-90f*displayQuarterTurns);
        matrix.postScale(scale,scale);
        matrix.postTranslate(width/2f,height/2f);
        return matrix;
    }
    void setProInterface(boolean enabled){
        proInterface=enabled;
        getPreferences(MODE_PRIVATE).edit().putBoolean("proInterface",enabled).apply();
        ui.trayOpen=false;
        ui.selected="EV";
        updatePreview();display();
    }
    void updatePreview() {
        if(feed==null || image.getDisplay()==null || image.getWidth()==0 || image.getHeight()==0)return;
        Integer sensor=feed.info.get(CameraCharacteristics.SENSOR_ORIENTATION);
        Matrix matrix=previewTransform(image.getWidth(),image.getHeight(),feed.previewWidth,feed.previewHeight,
                sensor==null?0:sensor,image.getDisplay().getRotation());
        RectF source=new RectF(0,0,image.getWidth(),image.getHeight());
        RectF bounds=new RectF();matrix.mapRect(bounds,source);
        if(proInterface && image.getWidth()<image.getHeight()){
            float top=ui.liveOverlay.getPaddingTop();
            float room=image.getHeight()-top-ui.liveOverlay.getPaddingBottom()-ui.dp(110);
            if(room>0){
                float scale=Math.min((image.getWidth()-ui.dp(24))/bounds.width(),room/bounds.height());
                matrix.postScale(scale,scale);matrix.mapRect(bounds,source);
                matrix.postTranslate(image.getWidth()/2f-bounds.centerX(),top-bounds.top);
                matrix.mapRect(bounds,source);
            }
        }
        image.setTransform(matrix);
        guides.picture.set(bounds);ui.positionLiveControls();
        guides.invalidate();
    }
    final ExposureMeter meter=new ExposureMeter();
    final Runnable adaptBitrate=new Runnable(){
        @Override public void run(){
            if(!live || feed==null || feed.encoder==null)return;
            meter.tick(CameraActivity.this);
            if(peer!=null && !paused){
                long[] pressure=peer.takePressure();
                int thermal=getSystemService(PowerManager.class).getCurrentThermalStatus();
                int next=feed.bitrate.sample(SystemClock.elapsedRealtime(),"usb".equals(hostTransport),thermal,
                        pressure[0],pressure[1],feed.encoder.maxBitrate);
                feed.encoder.setBitrate(next);
            }
            main.postDelayed(this,1000);
        }
    };
    @Override protected void onDestroy(){ui.updates.close();hold.destroy();super.onDestroy();}
    void launch() {
        if(feed==null || !visible) return;
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.CAMERA},1);
            return;
        }
        try {
            if(image.isAvailable()){
                feed.choosePreviewSize(image.getWidth(),image.getHeight());
                SurfaceTexture texture=image.getSurfaceTexture();
                texture.setDefaultBufferSize(feed.previewWidth,feed.previewHeight);
                Surface oldPreview=preview;preview=new Surface(texture);
                if(oldPreview!=null)oldPreview.release();
            }
            updatePreview();
            if(live && paused)hold.changeFormat();
            else{
                hold.reset();
                feed.start(preview);
                live=true;paused=false;
            }
            if(audio==null)changeAudio();
            announce(true); display();wakeControls();
            main.removeCallbacks(adaptBitrate);main.postDelayed(adaptBitrate,1000);
        } catch(Exception e) { stopCapture(); status.setText(e.toString()); }
    }
    void stopCapture() {
        if(ui!=null)ui.pickingWhite=false;
        hold.reset();
        main.removeCallbacks(adaptBitrate);
        live=false; paused=false;wakeControls();
        if(audio!=null) { audio.close(); audio=null; }
        if(feed!=null) feed.close();
        announce(false); display();
    }
    AudioDeviceInfo[] devices() { return getSystemService(AudioManager.class).getDevices(AudioManager.GET_DEVICES_INPUTS); }
    void changeAudio() throws Exception {
        if(audio!=null) { audio.close(); audio=null; }
        int mode=audioMode;
        if(mode==2 || mode==1 && !referenceRequested || checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) return;
        AudioDeviceInfo selected=null;
        for(AudioDeviceInfo d:devices()) if(audioId.equals("port:"+d.getId())) selected=d;
        audio=new PhoneAudio(this,mode==1,selected,null,this);
        audio.metering=proInterface && live;
    }
    void announce(boolean config) {
        if(peer==null || feed==null) return;
        sendHello(peer);
        announceFormat(config);
    }
    void sendHello(Wire.Peer p){
        p.json(1,Json.object("name",Build.MODEL,"app","LensLink Android","protocol",1,
                "kind","camera","standby",!live,"armed",armed));
    }
    void announceFormat(boolean config){
        if(config && live) {
            peer.json(2,Json.object("codec",feed.codec,"width",feed.width,"height",feed.height,"fps",feed.fps,"kind","camera","color",feed.color));
            hold.peerReady();
        }
        state();
    }
    void state() {
        if(peer==null || feed==null) return;
        JSONObject s=feed.state();
        try {
            int thermal=getSystemService(PowerManager.class).getCurrentThermalStatus();
            s.put("thermal",thermal>=4?"critical":thermal>=3?"serious":thermal>0?"fair":"nominal");
            int battery=getSystemService(BatteryManager.class).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if(battery>=0 && battery<=100) s.put("battery",battery);
            s.put("monitor",Json.object("guide",guides.guide));
            s.put("paused",paused);
            if(paused) s.put("pauseReason",hold.reason());
            if(audio!=null && audioMode==0) {
                JSONArray inputs=new JSONArray().put(Json.object("id","auto","name","Auto"));
                for(AudioDeviceInfo d:devices()) inputs.put(Json.object("id","port:"+d.getId(),"name",d.getProductName().toString()));
                s.put("micEnabled",true).put("mic",audioId).put("mics",inputs);
            }
        } catch(JSONException e) { throw new IllegalStateException(e); }
        peer.json(8,s);
    }
    @Override public void connected(Wire.Peer p) { main.post(()->{ if(!visible || p.closed.get()) return; sendHello(p); ui.tallyLight.lost=false;peer=p; announceFormat(true); display(); }); }
    @Override public void disconnected(Wire.Peer p) { main.post(()->{ if(peer==p){ ui.tallyLight.lost=live;peer=null; tally=""; syncState="off";
            boolean restart=live && audioMode==1 && !referenceRequested;
            referenceRequested=true;
            if(restart)try{changeAudio();}catch(Exception error){failure(error.toString());}
             hostName=""; hostTransport="";  display(); } }); }
    @Override public void control(Wire.Peer p,JSONObject j) { main.post(()->{ if(peer==p) command(j); }); }
    void command(JSONObject j) {
        try {
            switch(j.optString("cmd")) {
                case "start_stream": if(!live && armed) launch(); else announce(false); break;
                case "stop_stream": stopCapture(); break;
                case "pause_stream": hold.pause(); break;
                case "resume_stream": hold.resume(); break;
                case "selectLens": case "flip":
                    String next=j.optString("label");
                    if(j.optString("cmd").equals("flip")) {
                        for(String name:feed.lenses.keySet()) if(name.startsWith(feed.isFront()?"Rear ":"Front ")) { next=name; break; }
                    }
                    if(feed.lenses.containsKey(next) && !next.equals(feed.lens)) {
                        String previous=feed.lens; feed.select(next);
                        Size size=new Size(feed.width,feed.height);
                        int rate=feed.supportedLensRate(size,feed.codec,feed.color);
                        if(rate==0){
                            feed.select(previous);
                            if(feed.manualExposure())feed.updateExposureMode();
                            Toast.makeText(this,R.string.lens_format_unavailable,Toast.LENGTH_SHORT).show();
                            break;
                        }
                        if(rate<feed.preferredFps && rate!=feed.fps)
                            Toast.makeText(this,ui.optionLabel(next)+" · "+rate+" fps",Toast.LENGTH_SHORT).show();
                        feed.fps=rate;
                        if(feed.manualExposure())feed.updateExposureMode();
                        feed.rememberLens();
                        if(live) launch();
                    }
                    break;
                case "set_format":
                    String res=j.optString("resolution",feed.resolution());
                    Size requested=null;
                    for(Size size:feed.sizes()) {
                        if(size.getWidth()*9!=size.getHeight()*16) continue;
                        if(res.equals(size.getHeight()+"p") || (res.equalsIgnoreCase("4K") && size.getHeight()==2160)) {
                            requested=size; break;
                        }
                    }
                    int fps=j.optInt("fps",feed.fps);
                    String color=j.optString("color",feed.color);
                    String codec=color.equals("hlg")?"hevc":j.optString("codec",feed.codec);
                    if(requested==null || !(codec.equals("hevc") || codec.equals("h264"))
                            || !(color.equals("sdr") || color.equals("hlg") && feed.hlgAvailable())
                            || !feed.supportsFormat(requested,fps,codec,color)) break;
                    feed.width=requested.getWidth(); feed.height=requested.getHeight();
                    feed.color=color; feed.codec=codec; feed.fps=fps;
                    if(j.has("fps"))feed.preferredFps=fps;
                    if(feed.manualExposure())feed.updateExposureMode();
                    if(live) launch(); break;
                case "set_quality":
                    feed.quality=j.optString("quality").equals("maximum")?"maximum":"balanced";
                    feed.preferences.edit().putString("quality",feed.quality).apply();
                    if(live) launch(); break;
                case "mic":
                    String id=j.optString("id");
                    if(id.equals("auto") || Arrays.stream(devices()).anyMatch(d->id.equals("port:"+d.getId()))) {
                        audioId=id; if(live) changeAudio();
                    }
                    break;
                case "identify": hostName=j.optString("host"); hostTransport=j.optString("transport"); display(); break;
                case "monitor":
                    String guide=j.optString("guide");
                    if(Arrays.asList(guideChoices).contains(guide)) { guides.guide=guide; guides.invalidate(); }
                    break;
                case "reference":
                    if(audioMode==1) {
                        boolean on=j.optBoolean("on",true);
                        if(referenceRequested!=on){referenceRequested=on;if(live)changeAudio();}
                    }
                    return;
                case "tally":
                    syncState=j.optString("sync","off");
                    tally=j.optBoolean("program")?"On air":j.optBoolean("preview")?"Preview":"";

                    break;
                default: feed.settings(j);
            }
            state(); display();
        } catch(Exception e) { status.setText(e.toString()); }
    }
    @Override public void frame(boolean key,long pts,byte[] data) {
        hold.cameraFrame(key,pts,data);
    }
    @Override public void audio(int type,long pts,byte[] samples) {
        Wire.Peer p=peer; if(p!=null) p.send(type,0,pts,samples);
    }
    @Override public void requestKeyframe(Wire.Peer source) {
        main.post(()->{if(peer==source)hold.peerReady();});
    }
    @Override public void failed(String error) { main.post(()->status.setText(error)); }
    @Override public void cameraUnavailable(){hold.interrupted();}
    @Override public void failure(String error) { main.post(()->{ stopCapture(); status.setText(error); }); }
}
