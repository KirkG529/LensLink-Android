package cam.lenslink.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

final class FrameGuides extends View {
    final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    final android.graphics.RectF picture=new android.graphics.RectF();
    private float markerX,markerY;
    private String lockLabel="";
    private long markerUntil;
    private final Paint marker=new Paint(Paint.ANTI_ALIAS_FLAG);
    void showFocus(float x,float y,boolean pinned,String label) {
        markerX=(x-picture.left)/picture.width();
        markerY=(y-picture.top)/picture.height();
        lockLabel=pinned?label:"";
        markerUntil=pinned?Long.MAX_VALUE:android.os.SystemClock.uptimeMillis()+1000;
        invalidate();
        if(!pinned)postInvalidateDelayed(1000);
    }
    void clearFocusMarker(){ if(markerUntil!=0){markerUntil=0;invalidate();} }

    String guide = "off";
    FrameGuides(Context context) {
        super(context);
        line.setStyle(Paint.Style.STROKE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    @Override protected void onDraw(Canvas c) {
        float w=getWidth(), h=getHeight();
        c.save();
        if(!picture.isEmpty()) {
            c.clipRect(picture);
            c.translate(picture.left,picture.top);
            w=picture.width(); h=picture.height();
        }
        line.setColor(0xbbffffff); line.setStrokeWidth(2);
        if(guide.equals("grid")) {
            for(int i=1;i<=2;i++) {
                c.drawLine(w*i/3,0,w*i/3,h,line);
                c.drawLine(0,h*i/3,w,h*i/3,line);
            }
        } else if(!guide.equals("off")) {
            float ratio=guide.equals("4:3") ? 4f/3 : Float.parseFloat(guide);
            float boxWidth=Math.min(w,h*ratio), boxHeight=boxWidth/ratio;
            c.drawRect((w-boxWidth)/2,(h-boxHeight)/2,(w+boxWidth)/2,(h+boxHeight)/2,line);
        }
        if(android.os.SystemClock.uptimeMillis()<markerUntil){
            float den=getResources().getDisplayMetrics().density;
            float cx=w*markerX,cy=h*markerY,r=36*den;
            marker.setColor(CameraUi.YELLOW);
            marker.setStyle(Paint.Style.STROKE);
            marker.setStrokeWidth(1.5f*den);
            c.drawRoundRect(cx-r,cy-r,cx+r,cy+r,5*den,5*den,marker);
            if(!lockLabel.isEmpty()){
                marker.setStyle(Paint.Style.FILL);marker.setTextSize(12*den);
                marker.setTextAlign(Paint.Align.CENTER);
                float half=marker.measureText(lockLabel)/2+7*den;
                float base=Math.min(h-5*den,cy+r+17*den);
                float center=Math.max(half,Math.min(w-half,cx));
                c.drawRoundRect(center-half,base-14*den,center+half,base+4*den,8*den,8*den,marker);
                marker.setColor(android.graphics.Color.BLACK);
                c.drawText(lockLabel,center,base,marker);
            }
        }
        c.restore();
    }
}
