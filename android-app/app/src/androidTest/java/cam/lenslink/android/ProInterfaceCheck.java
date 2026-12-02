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
                    if(!ui.controls.isShown() || ui.tray.getParent()!=ui.controls || !a.live || a.peer==null)
                        throw new AssertionError("Returning to Standard interrupted stream");
                }catch(Throwable t){problem[0]=t;}
            });
            if(problem[0]!=null)throw new AssertionError(problem[0]);
            return "live video counters and microphone meter; 320/390/844 dp; parameter panel; return to Standard";
        }finally{test.runOnMainSync(()->{a.stopCapture();a.setProInterface(before);});}
    }
}
