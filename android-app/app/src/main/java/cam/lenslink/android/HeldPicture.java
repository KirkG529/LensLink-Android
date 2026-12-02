package cam.lenslink.android;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.media.*;
import android.os.SystemClock;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.CancellationException;

/** Produces a self-contained video access unit once per pause. The live encoder stays
 * on its direct camera surface, so an unpaused stream does no thumbnail processing. */
final class HeldPicture {
    static final int THUMB_WIDTH=64, THUMB_HEIGHT=36;
    final int width,height;
    final boolean hdr;
    final String mime;
    private final int[] columns,weights;

    HeldPicture(int width,int height,String codec,boolean hdr){
        this.width=width;this.height=height;this.hdr=hdr;
        mime="hevc".equals(codec)?"video/hevc":"video/avc";
        columns=new int[width];weights=new int[width];
        for(int x=0;x<width;x++){
            int fx=x*(THUMB_WIDTH-1)*256/(width-1);
            columns[x]=Math.min(THUMB_WIDTH-2,fx>>8);
            weights[x]=fx-columns[x]*256;
        }
    }

    private static int colorFormat(boolean tenBit){
        return tenBit?MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010:
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible;
    }
    private static void checkDeadline(long deadline){
        if(Thread.currentThread().isInterrupted())throw new CancellationException();
        if(SystemClock.elapsedRealtime()>deadline)throw new IllegalStateException("Timed out waiting for a video frame");
    }
    private static byte[] bytes(ByteBuffer buffer){
        ByteBuffer copy=buffer.duplicate();
        byte[] data=new byte[copy.remaining()];
        copy.get(data);return data;
    }

    byte[] thumbnail(byte[] keyframe) {
        if(keyframe==null)return null;
        MediaCodec decoder=null;
        try{
            decoder=MediaCodec.createDecoderByType(mime);
            MediaFormat f=MediaFormat.createVideoFormat(mime,width,height);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT,colorFormat(hdr));
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,keyframe.length);
            decoder.configure(f,null,null,0);decoder.start();
            long deadline=SystemClock.elapsedRealtime()+1800;
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            int queued=0;
            for(;;){
                checkDeadline(deadline);
                if(queued<2){
                    int i=decoder.dequeueInputBuffer(10000);
                    if(i>=0){
                        if(queued==0)decoder.getInputBuffer(i).put(keyframe);
                        decoder.queueInputBuffer(i,0,queued==0?keyframe.length:0,0,
                                queued==0?MediaCodec.BUFFER_FLAG_KEY_FRAME:MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        queued++;
                    }
                }
                int i=decoder.dequeueOutputBuffer(info,10000);
                if(i>=0){
                    try{
                        if(info.size>0)try(Image image=decoder.getOutputImage(i)){
                            if(image!=null)return sample(image);
                        }
                    } finally{decoder.releaseOutputBuffer(i,false);}
                    if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
                }
            }
        }catch(CancellationException e){throw e;}
        catch(Exception e){Log.w("LensLink","Using the neutral pause background",e);}
        finally{if(decoder!=null)decoder.release();}
        return null;
    }

    private static byte[] sample(Image image){
        Rect crop=image.getCropRect();
        Image.Plane y=image.getPlanes()[0];
        ByteBuffer data=y.getBuffer();
        int start=data.position(), highByte=image.getFormat()==ImageFormat.YCBCR_P010?1:0;
        byte[] thumb=new byte[THUMB_WIDTH*THUMB_HEIGHT];
        for(int row=0;row<THUMB_HEIGHT;row++)for(int col=0;col<THUMB_WIDTH;col++){
            int x=crop.left+(2*col+1)*crop.width()/(2*THUMB_WIDTH);
            int py=crop.top+(2*row+1)*crop.height()/(2*THUMB_HEIGHT);
            thumb[row*THUMB_WIDTH+col]=data.get(start+py*y.getRowStride()+x*y.getPixelStride()+highByte);
        }
        return thumb;
    }

    byte[] encode(byte[] thumb) throws Exception {
        Exception last=null;
        int format=colorFormat(hdr);
        for(MediaCodecInfo codec:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            if(!codec.isEncoder() || !Arrays.asList(codec.getSupportedTypes()).contains(mime))continue;
            MediaCodecInfo.CodecCapabilities caps=codec.getCapabilitiesForType(mime);
            if(!caps.getVideoCapabilities().isSizeSupported(width,height)
                    || Arrays.stream(caps.colorFormats).noneMatch(v->v==format))continue;
            try{return encodeWith(codec.getName(),format,thumb);}
            catch(CancellationException e){throw e;}
            catch(Exception e){last=e;}
        }
        throw new IllegalStateException("No encoder produced the pause frame",last);
    }

    private byte[] encodeWith(String codecName,int color,byte[] thumb) throws Exception {
        MediaFormat f=MediaFormat.createVideoFormat(mime,width,height);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,color);
        f.setInteger(MediaFormat.KEY_FRAME_RATE,30);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,0);
        f.setInteger(MediaFormat.KEY_BIT_RATE,Math.min(16_000_000,Math.max(1_000_000,width*height*3)));
        f.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
        f.setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED);
        if(hdr){
            f.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10);
            f.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT2020);
            f.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_HLG);
        }
        MediaCodec codec=MediaCodec.createByCodecName(codecName);
        try{
            codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);codec.start();
            long deadline=SystemClock.elapsedRealtime()+3500;
            int queued=0;
            ByteArrayOutputStream headers=new ByteArrayOutputStream();
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            for(;;){
                checkDeadline(deadline);
                if(queued<2){
                    int i=codec.dequeueInputBuffer(10000);
                    if(i>=0){
                        int size=0;
                        if(queued==0){
                            try(Image image=codec.getInputImage(i)){
                                if(image==null)throw new IllegalStateException("Encoder has no writable YUV planes");
                                fill(image,thumb);
                            }
                            size=hdr?width*height*3:width*height*3/2;
                        }
                        codec.queueInputBuffer(i,0,size,queued*33333L,queued==0?0:MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        queued++;
                    }
                }
                int i=codec.dequeueOutputBuffer(info,10000);
                if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    MediaFormat out=codec.getOutputFormat();
                    for(int n=0;out.containsKey("csd-"+n);n++)headers.write(bytes(out.getByteBuffer("csd-"+n)));
                }else if(i>=0){
                    try{
                        if(info.size>0 && (info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0 && headers.size()==0){
                            ByteBuffer config=codec.getOutputBuffer(i);
                            config.position(info.offset).limit(info.offset+info.size);
                            headers.write(bytes(config));
                        }
                        if(info.size>0 && (info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0
                                && (info.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0){
                            ByteBuffer b=codec.getOutputBuffer(i);
                            b.position(info.offset).limit(info.offset+info.size);
                            headers.write(bytes(b));return headers.toByteArray();
                        }
                    }finally{codec.releaseOutputBuffer(i,false);}
                    if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)
                        throw new IllegalStateException("Encoder returned no keyframe");
                }
            }
        }finally{codec.release();}
    }

    private void fill(Image image,byte[] thumb) {
        Image.Plane[] planes=image.getPlanes();
        for(int channel=0;channel<3;channel++){
            Image.Plane plane=planes[channel];
            ByteBuffer out=plane.getBuffer();
            int origin=out.position(),step=plane.getPixelStride(),stride=plane.getRowStride();
            int cols=channel==0?width:width/2,rows=channel==0?height:height/2;
            int[] blended=new int[THUMB_WIDTH];
            int bytes=hdr?2:1;
            byte[] row=new byte[(cols-1)*step+bytes];
            if(channel!=0)Arrays.fill(row,(byte)128);
            if(hdr && channel!=0)for(int x=0;x<cols;x++)row[x*step]=0;
            for(int y=0;y<rows;y++){
                if(Thread.currentThread().isInterrupted())throw new CancellationException();
                if(channel==0)lumaRow(row,step,y,thumb,blended);
                int position=origin+y*stride;
                if(step==bytes || channel==0){
                    out.position(position);out.put(row);
                }else{
                    // U and V may alias interleaved storage. Change only this channel.
                    for(int x=0;x<cols;x++){
                        if(hdr)out.put(position+x*step,(byte)0);
                        out.put(position+x*step+bytes-1,(byte)128);
                    }
                }
            }
        }
    }

    private void lumaRow(byte[] row,int step,int y,byte[] thumb,int[] blended){
        int shorter=Math.min(width,height);
        int barWidth=shorter/14,barHeight=shorter/4,gap=shorter/22,halo=Math.max(1,barWidth/6);
        int top=(height-barHeight)/2,left=(width-2*barWidth-gap)/2,right=left+barWidth+gap;
        int fy=y*(THUMB_HEIGHT-1)*256/(height-1);
        int r=Math.min(THUMB_HEIGHT-2,fy>>8),wy=fy-r*256;
        if(thumb==null)Arrays.fill(blended,44);
        else for(int i=0;i<THUMB_WIDTH;i++)
            blended[i]=((thumb[r*THUMB_WIDTH+i]&255)*(256-wy)+(thumb[(r+1)*THUMB_WIDTH+i]&255)*wy)>>8;
        for(int x=0;x<width;x++){
            int col=columns[x],wx=weights[x];
            int lum=(blended[col]*(256-wx)+blended[col+1]*wx)>>8;
            lum=16+lum*45/100*219/255;
            boolean inBar=x>=left && x<left+barWidth || x>=right && x<right+barWidth;
            boolean edge=x>=left-halo && x<left+barWidth+halo || x>=right-halo && x<right+barWidth+halo;
            if(y>=top-halo && y<top+barHeight+halo && edge)lum=16;
            if(y>=top && y<top+barHeight && inBar)lum=220;
            row[x*step+(hdr?1:0)]=(byte)lum;
        }
    }
}
