package cam.lenslink.android;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import org.json.JSONObject;

public final class ScreenService extends Service implements Wire.Events, StreamEncoder.Output, PhoneAudio.Output {
    static final String STOP = "cam.lenslink.android.STOP_SCREEN";
    static volatile boolean active;
    // Activity and projection service share the main process and main looper.
    static final java.util.Set<Runnable> stopListeners=new java.util.LinkedHashSet<>();
    final Handler main = new Handler(Looper.getMainLooper());
    MediaProjection projection;
    VirtualDisplay display;
    Wire wire;
    volatile Wire.Peer peer;
    StreamEncoder encoder;
    PhoneAudio audio;
    int width,height,dpi,fps=30;
    boolean terminating;
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if(intent==null || STOP.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        if(projection!=null) return START_NOT_STICKY;
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("screen","Screen sharing",NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop=PendingIntent.getService(this,12,new Intent(this,ScreenService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE);
        Notification note=new Notification.Builder(this,"screen").setContentTitle("Sharing screen with OBS")
                .setSmallIcon(android.R.drawable.presence_video_online).setOngoing(true)
                .addAction(new Notification.Action.Builder(null,"Stop sharing",stop).build()).build();
        startForeground(11,note,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        try {
            Intent consent=intent.getParcelableExtra("consent");
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,consent);
            projection.registerCallback(new MediaProjection.Callback() {
                public void onStop() { stopSelf(); }
                public void onCapturedContentResize(int w,int h) {
                    if(!terminating && display!=null && (width!=even(w) || height!=even(h))) {
                        try { configure(w,h); } catch(Exception e) { failure(e.toString()); }
                    }
                }
            },main);
            DisplayMetrics metrics=new DisplayMetrics();
            getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(metrics);
            dpi=metrics.densityDpi; configure(metrics.widthPixels,metrics.heightPixels);
            wire=new Wire(this,this); wire.start();
            if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED) {
                AudioPlaybackCaptureConfiguration capture=new AudioPlaybackCaptureConfiguration.Builder(projection)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build();
                audio=new PhoneAudio(this,false,null,capture,this);
            }
            active=true;
        } catch(Exception e) { failure(e.toString()); }
        return START_NOT_STICKY;
    }
    int even(int n) { return Math.max(2,n/2*2); }
    void configure(int w,int h) throws Exception {
        width=even(w); height=even(h);
        if(display!=null) display.setSurface(null);
        if(encoder!=null) { encoder.close(); encoder=null; }
        encoder=new StreamEncoder("video/avc",width,height,fps,(int)Math.min(32000000,(long)width*height*fps/6),false,main,this);
        if(display==null) {
            display=projection.createVirtualDisplay("LensLink Screen",width,height,dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,encoder.input,null,main);
        } else { display.resize(width,height,dpi); display.setSurface(encoder.input); }
        config();
    }
    void config() {
        if(peer==null || encoder==null) return;
        peer.json(2,Json.object("kind","screen","codec","h264","width",width,"height",height,"fps",fps));
        encoder.keyframe();
    }
    public void connected(Wire.Peer p) { main.post(()->{
        if(terminating || p.closed.get()) return;
        p.json(1,Json.object("name",Build.MODEL,"app","LensLink Android","protocol",1,"kind","screen"));
        peer=p; config();
    }); }
    public void disconnected(Wire.Peer p) { main.post(()->{ if(peer==p) peer=null; }); }
    public void control(Wire.Peer p,JSONObject msg) { main.post(()->{
        if(peer!=p || !"set_format".equals(msg.optString("cmd"))) return;
        int requested=msg.optInt("fps",fps);
        if(requested!=fps && (requested==30 || requested==60)) {
            fps=requested;
            try { configure(width,height); } catch(Exception e) { failure(e.toString()); }
        }
    }); }
    public void frame(boolean key,long pts,byte[] bytes) { Wire.Peer p=peer; if(p!=null) p.send(3,key?1:0,pts,bytes); }
    public void audio(int type,long pts,byte[] bytes) { Wire.Peer p=peer; if(p!=null) p.send(type,0,pts,bytes); }
    @Override public void requestKeyframe(Wire.Peer source) {
        main.post(()->{if(peer==source && encoder!=null)encoder.keyframe();});
    }
    public void failed(String reason) { failure(reason); }
    public void failure(String reason) {
        main.post(()->{ android.util.Log.e("LensLinkScreen",reason); stopSelf(); });
    }
    @Override public void onDestroy() {
        terminating=true; active=false;
        if(wire!=null) wire.close();
        peer=null;
        if(audio!=null) audio.close();
        if(display!=null) display.release();
        if(encoder!=null) encoder.close();
        if(projection!=null) projection.stop();
        stopForeground(STOP_FOREGROUND_REMOVE);
        for(Runnable listener:new java.util.ArrayList<>(stopListeners))listener.run();
        super.onDestroy();
    }
}
