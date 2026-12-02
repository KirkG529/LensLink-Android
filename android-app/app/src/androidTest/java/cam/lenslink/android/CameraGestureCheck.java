package cam.lenslink.android;

import android.app.Instrumentation;
import android.content.SharedPreferences;
import android.graphics.*;
import android.hardware.camera2.*;
import android.hardware.camera2.params.MeteringRectangle;
import android.os.SystemClock;
import android.view.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Dispatch gestures through the live UI and inspect metadata returned by the camera HAL. */
final class CameraGestureCheck {
    final Instrumentation test;
    final CameraActivity app;

    CameraGestureCheck(Instrumentation test,CameraActivity app){this.test=test;this.app=app;}

    void until(BooleanSupplier ready,String what) throws Exception {
        long deadline=SystemClock.elapsedRealtime()+8000;
        do {
            boolean[] done={false};
            test.runOnMainSync(()->done[0]=ready.getAsBoolean());
            if(done[0])return;
            Thread.sleep(40);
        }while(SystemClock.elapsedRealtime()<deadline);
        throw new AssertionError(what);
    }
    void one(int action,long down,float x,float y) {
        test.runOnMainSync(()->{
            MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0);
            app.ui.root.dispatchTouchEvent(event);
            event.recycle();
        });
    }
    void two(int action,long down,float x,float y,float radius){
        test.runOnMainSync(()->{
            MotionEvent.PointerProperties[] ids=new MotionEvent.PointerProperties[2];
            MotionEvent.PointerCoords[] coords=new MotionEvent.PointerCoords[2];
            for(int i=0;i<2;i++){
                ids[i]=new MotionEvent.PointerProperties();ids[i].id=i;ids[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
                coords[i]=new MotionEvent.PointerCoords();
                coords[i].x=x+(i==0?-radius:radius);coords[i].y=y;coords[i].pressure=1;coords[i].size=1;
            }
            MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,2,ids,coords,
                    0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
            app.ui.root.dispatchTouchEvent(event);
            event.recycle();
        });
    }
    TotalCaptureResult metadata() throws Exception {
        CompletableFuture<TotalCaptureResult> result=new CompletableFuture<>();
        test.runOnMainSync(()->{
            try{
                CameraFeed f=app.feed;
                f.session.capture(f.request.build(),new CameraCaptureSession.CaptureCallback(){
                    @Override public void onCaptureCompleted(CameraCaptureSession s,CaptureRequest r,TotalCaptureResult reply){
                        result.complete(reply);
                    }
                },app.main);
            }catch(Exception e){result.completeExceptionally(e);}
        });
        return result.get(4,TimeUnit.SECONDS);
    }
    void press(float x,float y,boolean hold) throws Exception {
        long down=SystemClock.uptimeMillis();one(MotionEvent.ACTION_DOWN,down,x,y);
        Thread.sleep(hold?ViewConfiguration.getLongPressTimeout()+160:55);
        one(MotionEvent.ACTION_UP,down,x,y);
    }
    static void require(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    // Hold the writer still to reproduce a full TCP send queue deterministically.
    // A real ADB forward can buffer several seconds before the handset sees backpressure.
    private void checkBackpressure() throws Exception {
        try(java.net.Socket socket=new java.net.Socket()){
            Wire.Peer peer=app.wire.new Peer(socket);
            byte[] frame=new byte[100];
            peer.send(3,1,0,frame);
            require(peer.queue.isEmpty(),"media preceded HELLO");
            peer.json(1,Json.object("protocol",1));
            peer.json(2,Json.object("codec","h264"));
            peer.send(3,0,0,frame);
            require(peer.outstandingFrames==0,"first frame was not independently decodable");
            peer.send(3,1,0,frame);
            for(int i=0;i<20;i++)peer.send(3,0,i+1,frame);
            require(!peer.closed.get() && peer.awaitKey && peer.outstandingFrames==12,"queue overflow broke connection");
            byte[] audio=new byte[3840];
            for(int i=0;i<100;i++)peer.send(10,0,i,audio);
            require(peer.audioBytes>0 && peer.audioBytes<=200*1024,"audio budget");
            // Model completed writes. Only a fresh keyframe can resume video.
            peer.queue.clear();peer.outstandingFrames=0;peer.audioBytes=0;
            peer.send(3,0,22,frame);
            require(peer.outstandingFrames==0 && peer.keyRequested,"missing recovery request");
            peer.send(3,1,23,frame);peer.send(3,0,24,frame);
            require(peer.outstandingFrames==2 && !peer.awaitKey,"video did not resume at keyframe");
            peer.close();
        }
    }
    String run() throws Exception {
        until(()->app.feed!=null && app.image.isAvailable(),"camera surface unavailable");
        AdaptiveBitrate adaptive=new AdaptiveBitrate(2160,30,true,false,true);
        require(adaptive.current==36_000_000,"4K HEVC initial bitrate");
        require(adaptive.sample(1000,false,0,1,0,100_000_000)==27_000_000,"congestion backoff");
        for(int i=2;i<15;i++)adaptive.sample(i*1000L,false,0,0,5,100_000_000);
        require(adaptive.current<36_000_000,"congested ceiling ignored");
        AdaptiveBitrate stable=new AdaptiveBitrate(1080,30,false,false,false);
        require(stable.sample(1000,false,4,0,0,100_000_000)==2_000_000,"thermal ceiling");
        checkBackpressure();
        CameraFeed f=app.feed;
        SharedPreferences prefs=f.preferences;
        String key="controls."+f.lens;
        String stored=prefs.getString(key,null), lens=prefs.getString("lens",null);
        boolean facePresent=prefs.contains("faceFocus"), before=prefs.getBoolean("faceFocus",true);
        try {
            test.runOnMainSync(()->{app.command(Json.object("cmd","zoom","value",1));app.launch();});
            until(()->f.session!=null && !app.guides.picture.isEmpty(),"camera not ready");
            RectF frame=new RectF(app.guides.picture);
            float x=frame.left+.35f*frame.width(), y=frame.top+.42f*frame.height();
            press(x,y,true);
            until(()->f.pinnedPoint,"long press did not pin");
            TotalCaptureResult first=metadata();
            MeteringRectangle[] af=first.get(CaptureResult.CONTROL_AF_REGIONS);
            MeteringRectangle[] ae=first.get(CaptureResult.CONTROL_AE_REGIONS);
            boolean measuredAF=af!=null && af.length>0 && af[0].getMeteringWeight()>0;
            boolean measuredAE=ae!=null && ae.length>0 && ae[0].getMeteringWeight()>0;
            require(measuredAF || measuredAE,"no metering area reported by HAL");
            Rect old=(measuredAF?af:ae)[0].getRect();
            press(frame.right-.31f*frame.width(),y,false);
            until(()->!f.pinnedPoint && f.tapPoint!=null,"tap did not replace pinned spot");
            TotalCaptureResult second=metadata();
            MeteringRectangle[] moved=second.get(measuredAF?CaptureResult.CONTROL_AF_REGIONS:CaptureResult.CONTROL_AE_REGIONS);
            require(moved!=null && moved.length>0 && !moved[0].getRect().equals(old),"metering area did not move");
            test.runOnMainSync(()->app.command(Json.object("cmd","exposure","mode","auto")));
            long down=SystemClock.uptimeMillis();one(MotionEvent.ACTION_DOWN,down,x,y);
            for(int i=1;i<=6;i++){Thread.sleep(25);one(MotionEvent.ACTION_MOVE,down,x,y-i*frame.height()*.022f);}
            one(MotionEvent.ACTION_UP,down,x,y-frame.height()*.132f);
            Integer ev=metadata().get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION);
            boolean evAvailable=f.info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE).getUpper()>0;
            if(evAvailable)require(ev!=null && ev>0,"exposure swipe did not reach HAL");
            float radius=Math.min(frame.width(),frame.height())*.1f,cx=frame.centerX(),cy=frame.centerY();
            down=SystemClock.uptimeMillis();one(MotionEvent.ACTION_DOWN,down,cx-radius,cy);
            two(MotionEvent.ACTION_POINTER_DOWN | 1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT,down,cx,cy,radius);
            for(int i=1;i<=8;i++){Thread.sleep(28);two(MotionEvent.ACTION_MOVE,down,cx,cy,radius*(1+i*.16f));}
            two(MotionEvent.ACTION_POINTER_UP | 1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT,down,cx,cy,radius*2.28f);
            one(MotionEvent.ACTION_UP,down,cx-radius*2.28f,cy);
            Rect crop=metadata().get(CaptureResult.SCALER_CROP_REGION);
            require(f.zoom>1 && crop!=null && crop.width()<first.get(CaptureResult.SCALER_CROP_REGION).width(),"pinch did not zoom capture");
            if(f.manualExposure()){
                test.runOnMainSync(()->app.command(Json.object("cmd","exposure","mode","manual","iso",200,"shutterSeconds",.01)));
                press(x,y,false);
                TotalCaptureResult manual=metadata();
                require(f.manualActive() && manual.get(CaptureResult.CONTROL_AE_MODE)==CaptureResult.CONTROL_AE_MODE_OFF,"tap undid manual exposure");
            }
            if(f.supportsFaceFocus()){
                test.runOnMainSync(()->app.command(Json.object("cmd","focus","mode","auto","faces",true)));
                require(metadata().get(CaptureResult.STATISTICS_FACE_DETECT_MODE)!=CaptureResult.STATISTICS_FACE_DETECT_MODE_OFF,"face detection did not start");
                test.runOnMainSync(()->app.command(Json.object("cmd","focus","faces",false)));
                require(metadata().get(CaptureResult.STATISTICS_FACE_DETECT_MODE)==CaptureResult.STATISTICS_FACE_DETECT_MODE_OFF,"face detection did not stop");
            }
            return "Backpressure recovery passed; HAL metering AF="+measuredAF+" AE="+measuredAE+"; EV steps="+ev+"; zoom="+f.zoom+"; manual="+f.manualExposure()+"; face detection="+f.supportsFaceFocus();
        } finally {
            test.runOnMainSync(app::stopCapture);
            SharedPreferences.Editor restore=prefs.edit().putString(key,stored).putString("lens",lens);
            if(facePresent)restore.putBoolean("faceFocus",before);else restore.remove("faceFocus");
            restore.commit();
        }
    }
}
