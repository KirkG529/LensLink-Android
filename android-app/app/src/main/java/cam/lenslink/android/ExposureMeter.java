package cam.lenslink.android;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.hardware.camera2.CameraAccessException;
import android.util.Range;

/** Meter the displayed SDR image only while one sensor setting is automatic. */
final class ExposureMeter {
    private Bitmap sample;
    private CameraFeed previous;
    private String lens;
    private boolean engaged;
    private double target=.18;

    void tick(CameraActivity a) {
        CameraFeed f=a.feed;
        if(f==null || !a.live || a.paused || !f.softwareMeter() || f.session==null || !a.image.isAvailable()){
            engaged=false;return;
        }
        RectF rect=a.guides.picture;
        if(rect.isEmpty() || a.image.getWidth()==0 || a.image.getHeight()==0)return;
        if(sample==null)sample=Bitmap.createBitmap(48,48,Bitmap.Config.ARGB_8888);
        if(a.image.getBitmap(sample)==null)return;
        double sum=0,weights=0;
        for(int y=0;y<48;y++)for(int x=0;x<48;x++){
            float px=(x+.5f)*a.image.getWidth()/48,py=(y+.5f)*a.image.getHeight()/48;
            if(!rect.contains(px,py))continue;
            int c=sample.getPixel(x,y);
            double l=.2126*linear(Color.red(c))+.7152*linear(Color.green(c))+.0722*linear(Color.blue(c));
            double weight=1+2*Math.max(0,1-Math.hypot((px-rect.centerX())/rect.width()*2,(py-rect.centerY())/rect.height()*2));
            sum+=weight*l;weights+=weight;
        }
        if(weights==0)return;
        double light=Math.max(.002,sum/weights);
        if(!engaged || previous!=f || !f.lens.equals(lens)){
            target=Math.max(.13,Math.min(.23,light));previous=f;lens=f.lens;engaged=true;
        }
        double desired=Math.max(.01,Math.min(.9,target*Math.pow(2,f.ev)));
        double stops=Math.log(desired/light)/Math.log(2);
        if(Math.abs(stops)<.10 && !(f.naturalMotion && !f.shutterFixed && f.shutter>f.autoShutterLimit()))return;
        double ratio=Math.pow(2,Math.max(-1,Math.min(1,.65*stops)));
        Range<Double> iso=f.dialRange("ISO"),time=f.dialRange("Shutter");
        if(iso==null || time==null)return;
        double product=(double)f.iso*f.shutter*ratio;
        long shutter=f.shutter;int sensitivity=f.iso;
        if(!f.shutterFixed){
            double next=Math.min(f.autoShutterLimit(),time.clamp(product/f.iso));
            shutter=Math.round(time.clamp(next));
        }
        if(!f.isoFixed)sensitivity=(int)Math.round(iso.clamp(product/shutter));
        if(sensitivity!=f.iso || shutter!=f.shutter){
            f.iso=sensitivity;f.shutter=shutter;
            try{f.apply();if(a.ui.trayOpen)a.ui.syncDial();}
            catch(CameraAccessException e){a.failure(e.toString());}
        }
    }
    private static double linear(int value){
        double x=value/255.;return x<=.04045?x/12.92:Math.pow((x+.055)/1.055,2.4);
    }
}
