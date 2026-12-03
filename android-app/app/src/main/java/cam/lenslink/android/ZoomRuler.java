package cam.lenslink.android;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

/** The iOS DialRuler uses 120 points per natural-log unit of magnification. */
final class ZoomRuler extends View {
    private final CameraUi ui;
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    ZoomRuler(CameraUi ui) {
        super(ui.a);this.ui=ui;
        setBackground(ui.shape(0x80000000,14));
        setContentDescription(ui.t("Zoom"));
        ink.setTextAlign(Paint.Align.CENTER);ink.setTypeface(Typeface.DEFAULT_BOLD);
        setFocusable(true);
    }
    @Override protected void onDraw(Canvas canvas) {
        CameraFeed f=ui.a.feed;
        if(f==null)return;
        float density=getResources().getDisplayMetrics().density;
        canvas.save();canvas.scale(density,density);
        float width=getWidth()/density,height=getHeight()/density,mid=width/2;
        double factor=f.lensFactor(f.lens),base=Math.log(factor),now=Math.log(f.zoom*factor),end=base+Math.log(f.maxZoom());
        for(double tick=base;tick<=end+.001;tick+=.1){
            float x=mid+(float)((tick-now)*120);
            if(x<4 || x>width-4)continue;
            ink.setColor(0x66ffffff);canvas.drawRect(x-.75f,height-16,x+.75f,height-8,ink);
        }
        for(double mark:new double[]{.5,1,2,3,5,10,15,20,25}){
            double tick=Math.log(mark);float x=mid+(float)((tick-now)*120);
            if(tick<base-.01 || tick>end+.01 || x<4 || x>width-4)continue;
            ink.setColor(0xbfffffff);canvas.drawRect(x-.75f,height-22,x+.75f,height-8,ink);
            ink.setTextSize(10);canvas.drawText(mark==.5?".5":Integer.toString((int)mark),x,height-28,ink);
        }
        ink.setColor(CameraUi.YELLOW);canvas.drawRoundRect(mid-1,6,mid+1,height-6,1,1,ink);
        canvas.restore();
    }
}
