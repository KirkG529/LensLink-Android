package cam.lenslink.android;

import android.app.Instrumentation;
import android.content.pm.PackageManager;
import android.hardware.camera2.*;
import android.os.SystemClock;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Exercise foreground camera loss without changing the tablet's system privacy settings. */
final class InterruptionCheck {
    final CameraActivity app;
    final Instrumentation test;
    InterruptionCheck(CameraActivity app,Instrumentation test){this.app=app;this.test=test;}

    private boolean await(BooleanSupplier condition,int seconds) throws InterruptedException{
        long deadline=SystemClock.elapsedRealtime()+seconds*1000L;
        boolean[] ready={false};
        do{
            test.runOnMainSync(()->ready[0]=condition.getAsBoolean());
            if(ready[0])return true;
            Thread.sleep(50);
        }while(SystemClock.elapsedRealtime()<deadline);
        return false;
    }
    private void require(BooleanSupplier condition,String label)throws Exception{
        if(!await(condition,12))throw new AssertionError(label);
    }
    String run() throws Exception {
        require(()->app.feed!=null && app.preview!=null,"surface unavailable");
        test.runOnMainSync(app::launch);
        CameraDevice competing=null;
        try{
            require(()->app.feed.session!=null && app.live,"camera did not start");
            Thread.sleep(1100);
            PhoneAudio originalAudio=app.audio;
            Wire originalListener=app.wire;
            CompletableFuture<CameraDevice> opened=new CompletableFuture<>();
            test.runOnMainSync(()->{
                try{
                    if(app.checkSelfPermission(android.Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
                        throw new SecurityException("Camera permission required");
                    app.feed.manager.openCamera(app.feed.lenses.get(app.feed.lens),new CameraDevice.StateCallback(){
                        public void onOpened(CameraDevice d){opened.complete(d);}
                        public void onError(CameraDevice d,int error){d.close();opened.complete(null);}
                        public void onDisconnected(CameraDevice d){d.close();opened.complete(null);}
                    },app.main);
                }catch(CameraAccessException e){opened.complete(null);}
            });
            competing=opened.get(6,TimeUnit.SECONDS);
            boolean preempted=await(()->app.paused && app.hold.reason().equals("camera"),2);
            if(!preempted)test.runOnMainSync(app::cameraUnavailable);
            require(()->app.paused && app.live && app.hold.reason().equals("camera"),"missing camera hold");
            if(competing!=null){
                Thread.sleep(1800);
                require(()->app.paused,"resumed while the camera was busy");
                competing.close();competing=null;
            }
            require(()->!app.paused && app.feed.session!=null,"camera did not resume automatically");
            if(originalListener!=app.wire || originalAudio!=app.audio)throw new AssertionError("lost audio or listener");
            test.runOnMainSync(()->app.command(Json.object("cmd","pause_stream")));
            test.runOnMainSync(app::cameraUnavailable);
            require(()->app.paused && app.hold.reason().equals("user") && app.feed.session!=null,
                    "operator pause lost after reopening camera");
            test.runOnMainSync(()->app.command(Json.object("cmd","resume_stream")));
            require(()->!app.paused && app.feed.session!=null,"operator resume failed");
            return "camera loss="+(preempted?"Camera2 preemption":"injected callback")
                    +"; automatically resumed; audio/listener retained; operator pause retained";
        } finally{
            if(competing!=null)competing.close();
            test.runOnMainSync(app::stopCapture);
        }
    }
}
