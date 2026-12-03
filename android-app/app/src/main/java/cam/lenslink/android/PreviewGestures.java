package cam.lenslink.android;

import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.SurfaceTexture;
import android.view.*;

/** Handles gestures on the picture behind the live controls. */
final class PreviewGestures implements View.OnTouchListener {
    private final CameraActivity activity;
    private final ScaleGestureDetector pinch;
    private final GestureDetector single;
    private boolean multiple, dragging, changed;
    private double startBias;
    private float downY;
    private int dragAxis;
    private CameraFeed feed;

    PreviewGestures(CameraActivity activity) {
        this.activity=activity;
        pinch=new ScaleGestureDetector(activity,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector event){
                try {
                    feed.setGestureZoom(feed.zoom*event.getScaleFactor());
                    activity.ui.refresh();
                    changed=true;
                } catch(android.hardware.camera2.CameraAccessException e){activity.failure(e.toString());}
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        pinch.setStylusScaleEnabled(false);
        single=new GestureDetector(activity,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent event){return true;}
            @Override public boolean onSingleTapUp(MotionEvent e){return meter(e,false);}
            @Override public void onLongPress(MotionEvent e){meter(e,true);}
            @Override public boolean onScroll(MotionEvent first,MotionEvent now,float dx,float dy){
                if(first==null || multiple || feed.exposureFixed())return false;
                if(dragAxis==0)dragAxis=Math.abs(now.getY()-downY)>Math.abs(now.getX()-first.getX())?1:-1;
                if(dragAxis<0)return false;
                dragging=true;
                try {
                    feed.setGestureBias(startBias+6*(downY-now.getY())/activity.image.getHeight());
                    if(activity.ui.trayOpen)activity.ui.syncDial();
                    changed=true;
                } catch(android.hardware.camera2.CameraAccessException error){activity.failure(error.toString());}
                return true;
            }
        });
    }

    private boolean meter(MotionEvent event,boolean pinned) {
        if(multiple || dragging || feed==null || activity.feed!=feed || !activity.live)return false;
        float x=event.getX(), y=event.getY();
        if(!activity.guides.picture.contains(x,y))return false;
        if(activity.ui.pickingWhite && !pinned && activity.ui.trayOpen &&
                (activity.ui.selected.equals("WB") || activity.ui.selected.equals("Tint"))){
            sampleWhite(x,y);return true;
        }
        SurfaceTexture surface=activity.image.getSurfaceTexture();
        if(surface==null || feed.session==null)return false;
        Matrix inverse=new Matrix();
        if(!activity.image.getTransform(null).invert(inverse))return false;
        float[] xy={x,y};
        inverse.mapPoints(xy);
        float[] texture=new float[16];
        surface.getTransformMatrix(texture);
        PointF uv=bufferPoint(xy[0]/activity.image.getWidth(),xy[1]/activity.image.getHeight(),texture);
        try {
            if(!feed.meterAt(uv,pinned))return false;
            activity.guides.showFocus(x,y,pinned,activity.ui.t("AE/AF Lock"));
            activity.state();
            return true;
        } catch(android.hardware.camera2.CameraAccessException e){activity.failure(e.toString());return false;}
    }

    private void sampleWhite(float x,float y){
        android.graphics.Bitmap frame=activity.image.getBitmap(192,192);
        boolean success=false;
        if(frame!=null){
            try{
                int cx=Math.round(x*192/activity.image.getWidth()),cy=Math.round(y*192/activity.image.getHeight());
                double[] rgb={0,0,0};int used=0;
                for(int j=Math.max(0,cy-2);j<Math.min(192,cy+3);j++)for(int i=Math.max(0,cx-2);i<Math.min(192,cx+3);i++){
                    int color=frame.getPixel(i,j);
                    int r=android.graphics.Color.red(color),g=android.graphics.Color.green(color),b=android.graphics.Color.blue(color);
                    if(Math.min(r,Math.min(g,b))<12 || Math.max(r,Math.max(g,b))>248)continue;
                    rgb[0]+=linear(r);rgb[1]+=linear(g);rgb[2]+=linear(b);used++;
                }
                if(used>=6){for(int i=0;i<3;i++)rgb[i]/=used;success=feed.balanceSample(rgb);}
            }catch(android.hardware.camera2.CameraAccessException error){activity.failure(error.toString());}
            finally{frame.recycle();}
        }
        activity.ui.pickingWhite=!success;
        android.widget.Toast.makeText(activity,success?R.string.sample_done:R.string.sample_retry,android.widget.Toast.LENGTH_SHORT).show();
        activity.ui.syncDial();activity.state();
    }
    private static double linear(int channel){
        double v=channel/255.;return v<=.04045?v/12.92:Math.pow((v+.055)/1.055,2.4);
    }

    // The producer matrix includes the actual sensor rotation, front mirror and
    // the texture origin conversion. Input to this matrix is a GL coordinate.
    static PointF bufferPoint(float x,float y,float[] t) {
        float glY=1-y;
        return new PointF(Math.max(0,Math.min(1,t[0]*x+t[4]*glY+t[12])),
                Math.max(0,Math.min(1,t[1]*x+t[5]*glY+t[13])));
    }

    @Override public boolean onTouch(View view,MotionEvent e) {
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN) {
            feed=activity.feed;
            if(!activity.live || feed==null || !activity.guides.picture.contains(e.getX(),e.getY()))return false;
            startBias=feed.ev;downY=e.getY();dragAxis=0;
            multiple=false;dragging=false;changed=false;
        }
        if(feed==null || feed!=activity.feed || !activity.live)return false;
        if(action==MotionEvent.ACTION_POINTER_DOWN)multiple=true;
        pinch.onTouchEvent(e);
        single.onTouchEvent(e);
        if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
            if(changed){feed.rememberLens();activity.state();}
            feed=null;
        }
        return true;
    }
}
