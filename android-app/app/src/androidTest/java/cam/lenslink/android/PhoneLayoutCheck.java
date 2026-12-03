package cam.lenslink.android;

import android.app.*;
import android.content.Intent;
import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import java.io.*;

/** Exercise the actual view tree at phone sizes without changing the tablet display settings. */
public final class PhoneLayoutCheck extends Instrumentation {
    private String networkCheck;
    private boolean gestures,interruption,professional;
    @Override public void onCreate(Bundle args) { super.onCreate(args); networkCheck=args==null?null:args.getString("updatesFrom"); professional=args!=null && "true".equals(args.getString("professional")); interruption=args!=null && "true".equals(args.getString("interruption")); gestures=args!=null && "true".equals(args.getString("gestures")); start(); }
    @Override public void onStart() {
        Bundle report = new Bundle();
        CameraActivity activity = null;
        try {
            Intent intent = new Intent(getTargetContext(), CameraActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = (CameraActivity) startActivitySync(intent);
            CameraActivity app = activity;
            UpdateCheck.run();
            if(networkCheck!=null){
                String version=ReleaseUpdates.fetch(networkCheck);
                if(!ReleaseUpdates.newer(version,networkCheck))throw new AssertionError("No newer Android APK found");
                report.putString("update",version);finish(Activity.RESULT_OK,report);return;
            }
            if(professional){
                report.putString("checks",new ProInterfaceCheck(app,this).run());
                finish(Activity.RESULT_OK,report);
                return;
            }
            if(interruption){
                report.putString("checks",new InterruptionCheck(app,this).run());
                finish(Activity.RESULT_OK,report);
                return;
            }
            if(gestures){
                report.putString("checks",new CameraGestureCheck(this,app).run());
                finish(Activity.RESULT_OK,report);
                return;
            }
            final Throwable[] failure = {null};
            runOnMainSync(() -> {
                try {
                    for (int[] size : new int[][]{{320,640},{390,844},{844,390}}) {
                        CameraUi ui=app.ui;
                        int w=ui.dp(size[0]), h=ui.dp(size[1]);
                        for(int sensor:new int[]{0,90,270})for(int turn=0;turn<4;turn++) {
                            Matrix m=CameraActivity.previewTransform(w,h,1920,1080,sensor,turn);
                            RectF fitted=new RectF(0,0,w,h);
                            m.mapRect(fitted);
                            float ratio=(sensor/90+turn)%2==0?16f/9:9f/16;
                            if(Math.abs(fitted.width()/fitted.height()-ratio)>.001f
                                    || fitted.left < -1 || fitted.top < -1
                                    || Math.abs(fitted.centerX()-w/2f)>1 || Math.abs(fitted.centerY()-h/2f)>1
                                    || Math.min(Math.abs(fitted.width()-w),Math.abs(fitted.height()-h))>1)
                                throw new AssertionError("Camera preview aspect or bounds");
                        }
                        // Package-private views only; no global resolution or density override.
                        ((View)ui.form.getParent()).getLayoutParams().width=w;
                        ui.form.getLayoutParams().width=w;
                        for(boolean live:new boolean[]{false,true}) {
                            app.live=live;
                            ui.trayOpen=false;
                            ui.refresh();
                            if(live)ui.opener.performClick();
                            ui.root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                                    View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
                            ui.root.layout(0,0,w,h);
                            if (!live && (ui.form.getWidth()>w || ui.arm.getWidth()<ui.dp(44)))
                                throw new AssertionError("Setup action bounds");
                            if (live && (ui.tray.getWidth()>w || ui.tray.getHeight()>h || ui.tray.getVisibility()!=View.VISIBLE))
                                throw new AssertionError("Live controls clipped");
                            if(size[0]==390) {
                                Bitmap screenshot=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                                ui.root.draw(new Canvas(screenshot));
                                try(FileOutputStream out=app.openFileOutput(live?"phone-live.png":"phone-setup.png",0)){
                                    screenshot.compress(Bitmap.CompressFormat.PNG,100,out);
                                } finally { screenshot.recycle(); }
                            }
                        }
                    }
                } catch(Throwable t) { failure[0]=t; }
                finally { app.live=false; app.ui.refresh(); }
            });
            if(failure[0]!=null) throw new AssertionError(failure[0]);
            report.putString("checks","320x640, 390x844, 844x390 dp; setup, live controls and preview aspect across camera/display rotations");
            finish(Activity.RESULT_OK, report);
        } catch(Throwable t) {
            report.putString("error",t.toString());
            finish(Activity.RESULT_CANCELED, report);
        } finally {
            if(activity!=null) activity.finish();
        }
    }
}
