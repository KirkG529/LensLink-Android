package cam.lenslink.android;

/** Once-per-second controller following the camera sender's Stable and Maximum profiles. */
final class AdaptiveBitrate {
    final int target;
    final boolean maximum;
    int current;
    private int stableSeconds, lastCongestedRate;
    private long lastCongestion;

    AdaptiveBitrate(int height,int fps,boolean hevc,boolean hdr,boolean maximum){
        long base=height<=720?4_000_000L:height<=1080?8_000_000L:
                Math.min(60_000_000L,30_000_000L*height*height/(2160L*2160));
        if(hevc)base=base*6/10;
        if(hdr)base=base*5/4;
        if(fps>120)base*=2;else if(fps>60)base=base*3/2;
        this.target=(int)base;
        this.maximum=maximum;
        current=maximum?target*2:target;
    }

    int sample(long nowMs,boolean usb,int thermal,long dropped,long delayMillis,int codecLimit){
        int divisor=thermal>=4?4:thermal>=3?2:1;
        long base=Math.max(1_000_000,target/divisor);
        int ceiling=(int)Math.min(codecLimit,base*(maximum?(usb?6:4):1));
        if(dropped>0 || delayMillis>200){
            lastCongestedRate=current;
            lastCongestion=nowMs;
            stableSeconds=0;
            current=Math.min(ceiling,Math.max(1_000_000,(int)(current*.75)));
        }else if(current>ceiling){
            current=ceiling;
            stableSeconds=0;
        }else if(maximum && delayMillis>60){
            stableSeconds=0;
        }else if(++stableSeconds>=(maximum?3:10)){
            stableSeconds=0;
            int next=Math.min(ceiling,(int)(current*(maximum?1.15:1.10)));
            if(lastCongestedRate>0 && nowMs-lastCongestion<60_000 && next>=lastCongestedRate)
                next=Math.min(next,(int)(lastCongestedRate*.9));
            current=Math.max(current,next);
        }
        return current;
    }
}
