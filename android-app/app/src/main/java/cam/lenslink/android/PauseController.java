package cam.lenslink.android;

import android.os.Handler;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraManager;
import android.util.Log;
import java.util.concurrent.*;

/** Worker owns the short-lived still codec. All stream state and sends use the activity looper. */
final class PauseController {
    private final CameraActivity app;
    private final Handler main;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private Future<?> preparing;
    private int generation;
    private byte[] lastCameraKey,still,frozenThumbnail;
    private int keyWidth,keyHeight;
    private String keyCodec;
    private boolean keyHdr;
    private long lastSent;
    private boolean needCameraKey, operatorHold, waitingForCamera, recovering;
    private CameraManager watched;
    private final CameraManager.AvailabilityCallback availability=new CameraManager.AvailabilityCallback(){
        @Override public void onCameraAvailable(String id){
            if(waitingForCamera && !recovering && app.feed!=null && id.equals(app.feed.lenses.get(app.feed.lens)))scheduleRetry();
        }
        @Override public void onCameraUnavailable(String id){
            if(waitingForCamera && !recovering && app.feed!=null && id.equals(app.feed.lenses.get(app.feed.lens)))
                main.removeCallbacks(reopen);
        }
    };

    PauseController(CameraActivity app){this.app=app;main=app.main;}

    String reason(){return operatorHold?"user":"camera";}

    void reset(){
        stopWatching();
        operatorHold=false;
        clearStill();
        lastCameraKey=null;frozenThumbnail=null;
    }
    private void clearStill(){
        generation++;
        if(preparing!=null){preparing.cancel(true);preparing=null;}
        main.removeCallbacks(repeat);
        still=null;needCameraKey=true;
    }
    void destroy(){reset();worker.shutdownNow();}

    void cameraFrame(boolean key,long pts,byte[] data){
        if(key && recovering){
            stopWatching();
            if(operatorHold)route(true);
            else{
                app.paused=false;clearStill();
                app.status.setText("");
            }
            app.state();app.display();
        }
        if(key && app.live && !app.paused){
            lastCameraKey=data;keyWidth=app.feed.width;keyHeight=app.feed.height;
            keyCodec=app.feed.codec;keyHdr=app.feed.color.equals("hlg");
        }
        if(!app.live || app.paused || app.peer==null)return;
        if(needCameraKey && !key)return;
        needCameraKey=false;
        send(key,pts,data);
    }
    private void send(boolean key,long pts,byte[] data){
        Wire.Peer peer=app.peer;
        if(peer==null)return;
        lastSent=Math.max(pts,lastSent+1);
        peer.send(3,key?1:0,lastSent,data);
    }

    void pause(){
        if(!app.live || app.paused)return;
        operatorHold=true;app.paused=true;frozenThumbnail=null;
        route(true);buildStill(false);
    }
    void resume(){
        if(!app.live || !app.paused)return;
        operatorHold=false;
        if(waitingForCamera)return;
        app.paused=false;
        clearStill();
        try{
            if(app.feed.encoder==null)app.feed.start(app.preview);
            else{app.feed.holdVideo(false);app.feed.encoder.keyframe();}
        }catch(Exception e){app.failure(e.toString());}
    }

    private void route(boolean hold){
        try{app.feed.holdVideo(hold);}
        catch(CameraAccessException | IllegalStateException e){Log.w("LensLink","Cannot change camera targets",e);}
    }

    // Camera2 delivers these callbacks on the capture handler (the activity looper).
    // Watch only while the source is foregrounded and waiting for a usable camera.
    void interrupted(){
        if(!app.live || app.feed==null)return;
        CameraFeed feed=app.feed;
        feed.close();
        recovering=false;waitingForCamera=true;
        if(!app.paused){
            app.paused=true;operatorHold=false;frozenThumbnail=null;
            buildStill(true);
        }
        if(watched==null){
            watched=feed.manager;
            watched.registerAvailabilityCallback(availability,main);
        }
        scheduleRetry();app.state();app.display();
    }

    private void scheduleRetry(){
        if(!main.hasCallbacks(reopen))main.postDelayed(reopen,1500);
    }
    private final Runnable reopen=new Runnable(){
        @Override public void run(){
            if(!app.live || !app.visible || !waitingForCamera || recovering || app.feed==null)return;
            try{
                recovering=true;
                app.feed.start(app.preview);
            }catch(CameraAccessException e){
                recovering=false;
                app.feed.close();
                scheduleRetry();
            }catch(Exception e){
                recovering=false;
                app.failure(e.toString());
            }
        }
    };
    private void stopWatching(){
        waitingForCamera=false;recovering=false;
        main.removeCallbacks(reopen);
        if(watched!=null){
            watched.unregisterAvailabilityCallback(availability);
            watched=null;
        }
    }

    void changeFormat() throws Exception {
        clearStill();
        if(waitingForCamera){
            app.feed.close();recovering=false;scheduleRetry();
        }else{
            app.feed.start(app.preview);
            app.feed.holdVideo(true);
        }
        buildStill(waitingForCamera);
    }

    private void buildStill(boolean freedCamera){
        int token=++generation;
        CameraFeed feed=app.feed;
        HeldPicture picture=new HeldPicture(feed.width,feed.height,feed.codec,"hlg".equals(feed.color));
        byte[] source=lastCameraKey,thumbnail=frozenThumbnail;
        HeldPicture previous=source==null || thumbnail!=null?null:new HeldPicture(keyWidth,keyHeight,keyCodec,keyHdr);
        preparing=worker.submit(()->{
            try{
                byte[] pixels=previous==null?thumbnail:previous.thumbnail(source);
                if(Thread.currentThread().isInterrupted())return;
                byte[] result=picture.encode(pixels);
                main.post(()->{
                    if(token!=generation || !app.live || !app.paused)return;
                    frozenThumbnail=pixels;still=result;
                    repeat.run();
                });
            }catch(CancellationException ignored){
                // A resume, format change, or stop superseded the still.
            }catch(Exception error){
                main.post(()->{
                    if(token!=generation || app.feed!=feed || !app.paused)return;
                    if(!freedCamera){
                        // Some phones have just one encoder instance for this resolution.
                        // Keep the current microphone and TCP session while freeing that slot.
                        Log.w("LensLink","Retrying the pause frame with the camera encoder released",error);
                        feed.close();buildStill(true);
                    }else{
                        Log.e("LensLink","Pause frame unavailable",error);
                        app.status.setText(app.ui.t("Pause picture unavailable"));
                    }
                });
            }
        });
    }

    void peerReady(){
        needCameraKey=true;
        if(app.paused && still!=null)repeat.run();
        else if(app.feed!=null && app.feed.encoder!=null)app.feed.encoder.keyframe();
    }
    private final Runnable repeat=new Runnable(){
        @Override public void run(){
            main.removeCallbacks(this);
            if(!app.live || !app.paused || still==null)return;
            send(true,System.nanoTime(),still);
            main.postDelayed(this,1000);
        }
    };
}
