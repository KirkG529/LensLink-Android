package cam.lenslink.android;

import android.app.Instrumentation;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;
import java.io.*;
import java.net.Socket;
import java.util.function.BooleanSupplier;

/** Tests the operator interface against a real camera, microphone, and reading peer. */
final class ProInterfaceCheck {
    final CameraActivity a;
    final Instrumentation test;
    ProInterfaceCheck(CameraActivity a,Instrumentation test){this.a=a;this.test=test;}
    private void await(BooleanSupplier condition,String failure)throws Exception{
        long end=SystemClock.elapsedRealtime()+10000;
        do{
            boolean[] ok={false};test.runOnMainSync(()->ok[0]=condition.getAsBoolean());
            if(ok[0])return;
            Thread.sleep(60);
        }while(SystemClock.elapsedRealtime()<end);
        throw new AssertionError(failure);
    }

    private void layout(int w,int h){
        for(int i=0;i<2;i++){
            a.ui.root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
            a.ui.root.layout(0,0,w,h);
        }
    }
    private void snapshotStandard(CameraUi ui,String name) throws Exception {
        int w=ui.dp(390),h=ui.dp(844);layout(w,h);
        Bitmap picture=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);Canvas canvas=new Canvas(picture);
        canvas.drawColor(0xff55575a);ui.liveOverlay.draw(canvas);
        try(FileOutputStream out=a.openFileOutput("phone-standard-"+name+".png",0)){
            picture.compress(Bitmap.CompressFormat.PNG,100,out);
        }finally{picture.recycle();}
    }
    String run() throws Exception{
        await(()->a.feed!=null && a.image.isAvailable(),"camera unavailable");
        boolean before=a.proInterface;
        test.runOnMainSync(()->{a.launch();a.setProInterface(true);});
        try(Socket observer=new Socket("127.0.0.1",Wire.PORT)){
            Thread reader=new Thread(()->{
                try{byte[] b=new byte[65536];InputStream input=observer.getInputStream();while(input.read(b)>=0){}}
                catch(IOException closed){}
            });
            reader.start();
            await(()->a.peer!=null && a.peer.totals()[0]>20,"no video reached peer");
            if(a.audioMode==0)await(()->a.audio!=null && Float.isFinite(a.audio.peakDb),"no microphone level");
            Thread.sleep(1150);
            Throwable[] problem={null};
            test.runOnMainSync(()->{
                try{
                    CameraUi ui=a.ui;
                    for(int[] size:new int[][]{{320,640},{390,844},{844,390}}){
                        int w=ui.dp(size[0]),h=ui.dp(size[1]);
                        layout(w,h);
                        View ev=ui.pro.parameter("EV");
                        if(ev==null || !ev.isShown() || ev.getWidth()<ui.dp(25))
                            throw new AssertionError("EV cell clipped in "+size[0]);
                        if(!ev.performClick() || !ui.trayOpen || !ui.selected.equals("EV") || ui.tray.getParent()!=ui.pro.panel)
                            throw new AssertionError("EV did not open under the parameter row");
                        layout(w,h);
                        int[] where=new int[2],origin=new int[2];
                        ui.tray.getLocationOnScreen(where);ui.root.getLocationOnScreen(origin);
                        if(where[0]<origin[0] || where[1]<origin[1] || where[0]-origin[0]+ui.tray.getWidth()>w+1
                                || where[1]-origin[1]+ui.tray.getHeight()>h)
                            throw new AssertionError("Dial outside phone viewport");
                        if(ui.lockDial.isShown()){
                            boolean locked=a.feed.exposureLocked;
                            ui.lockDial.performClick();
                            if(locked==a.feed.exposureLocked)throw new AssertionError("AE lock unchanged");
                            ui.lockDial.performClick();
                            if(locked!=a.feed.exposureLocked)throw new AssertionError("AE lock not restored");
                        }
                        ev.performClick();
                        layout(w,h);
                        if(size[0]!=320){
                            Bitmap picture=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                            Canvas canvas=new Canvas(picture);canvas.drawColor(Color.BLACK);
                            // Only draw controls. Real camera/mic readings, no camera image.
                            int[] at=new int[2];ui.pro.getLocationOnScreen(at);
                            canvas.translate(at[0]-origin[0],at[1]-origin[1]);ui.pro.draw(canvas);
                            try(FileOutputStream out=a.openFileOutput("phone-pro-"+size[0]+".png",0)){
                                picture.compress(Bitmap.CompressFormat.PNG,100,out);
                            }finally{picture.recycle();}
                        }
                    }
                    a.setProInterface(false);
                    CameraFeed feed=a.feed;
                    if(feed.maxZoom()>=2){
                        double old=feed.zoom;
                        ui.lens.performClick();
                        if(ui.trayOpen || !ui.standard.rulerOpen)throw new AssertionError("Live zoom button");
                        android.widget.TextView preset=(android.widget.TextView)ui.standard.zoomChips.get(2.0);
                        preset.performClick();
                        snapshotStandard(ui,"zoom");
                        if(Math.abs(feed.zoom-2)>.001 || a.peer==null)throw new AssertionError("2x preset did not reach camera");
                        android.graphics.Rect crop=feed.request.get(android.hardware.camera2.CaptureRequest.SCALER_CROP_REGION);
                        android.graphics.Rect active=feed.info.get(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                        if(crop==null || crop.width()>active.width()*.55)throw new AssertionError("2x sensor crop missing");
                        a.command(Json.object("cmd","zoom","value",old));
                    }
                    if(feed.dialRange("WB")!=null){
                        ui.opener.performClick();ui.standard.labels.get("WB").performClick();
                        ui.standard.lights.getChildAt(2).performClick();
                        if(feed.temperature!=5500 || !feed.whiteLocked)throw new AssertionError("daylight marker");
                        snapshotStandard(ui,"white-balance");
                        ui.standard.labels.get("WB").performClick();
                        if(feed.whiteLocked || feed.temperature!=0)throw new AssertionError("WB auto restore");
                    }
                    ui.trayOpen=false;ui.refresh();
                    if(!ui.controls.isShown() || ui.tray.getParent()!=ui.controls || !a.live || a.peer==null)
                        throw new AssertionError("Returning to Standard interrupted stream");
                }catch(Throwable t){problem[0]=t;}
            });
            if(problem[0]!=null)throw new AssertionError(problem[0]);
            if(a.feed.supportsManualColor()){
                test.runOnMainSync(()->a.command(Json.object("cmd","white_balance","mode","locked","temperature",5600,"tint",0)));
                try{
                    await(()->a.feed.lastGains!=null && a.feed.lastMatrix!=null,"missing camera color metadata");
                    boolean[] calibrated={false};
                    test.runOnMainSync(()->{
                        try{calibrated[0]=a.feed.balanceSample(new double[]{.30,.27,.24});}
                        catch(android.hardware.camera2.CameraAccessException e){throw new AssertionError(e);}
                    });
                    if(!calibrated[0])throw new AssertionError("sampled balance was not applied");
                    await(()->a.feed.sampledGains.equals(a.feed.request.get(android.hardware.camera2.CaptureRequest.COLOR_CORRECTION_GAINS)),"sample gains not applied");
                }finally{test.runOnMainSync(()->a.command(Json.object("cmd","white_balance","mode","auto")));}
            }
            return "live video counters and microphone meter; 320/390/844 dp; parameter panel; 2x sensor crop; white balance presets, sampled gains and auto restore; return to Standard";
        }finally{test.runOnMainSync(()->{a.stopCapture();a.setProInterface(before);});}
    }
}
