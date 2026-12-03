package cam.lenslink.android;

import android.media.*;
import android.os.Bundle;
import android.os.Handler;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

final class StreamEncoder implements AutoCloseable {
    interface Output {
        void frame(boolean key, long timestamp, byte[] data);
        void failure(String error);
    }
    final MediaCodec codec;
    Surface input;
    final int maxBitrate;
    private int currentBitrate;
    private boolean running;
    private byte[] headers = new byte[0];
    static String encoderName(String mime,int width,int height,int fps,boolean hdr) {
        MediaFormat spec=MediaFormat.createVideoFormat(mime,width,height);
        spec.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        spec.setInteger(MediaFormat.KEY_FRAME_RATE,fps);
        if(hdr)spec.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10);
        return new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(spec);
    }
    StreamEncoder(String mime, int width, int height, int fps, int bitrate, boolean hdr, Handler thread, Output output) throws Exception {
        String name=encoderName(mime,width,height,fps,hdr);
        if(name==null)throw new IllegalArgumentException("Encoder unavailable for "+width+"×"+height+" @ "+fps);
        codec = MediaCodec.createByCodecName(name);
        try {
            maxBitrate=codec.getCodecInfo().getCapabilitiesForType(mime).getVideoCapabilities().getBitrateRange().getUpper();
            currentBitrate=Math.min(bitrate,maxBitrate);
            MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps);
            format.setInteger(MediaFormat.KEY_BIT_RATE, currentBitrate);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            if (hdr) {
                format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10);
                format.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT2020);
                format.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_HLG);
                format.setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED);
            }
            codec.setCallback(new MediaCodec.Callback() {
                public void onInputBufferAvailable(MediaCodec c, int i) {}
                public void onOutputFormatChanged(MediaCodec c, MediaFormat format) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    for (int i = 0; format.containsKey("csd-" + i); i++) {
                        ByteBuffer buffer = format.getByteBuffer("csd-" + i).duplicate();
                        byte[] part = new byte[buffer.remaining()];
                        buffer.get(part);
                        bytes.write(part, 0, part.length);
                    }
                    headers = bytes.toByteArray();
                }
                public void onOutputBufferAvailable(MediaCodec c, int index, MediaCodec.BufferInfo info) {
                    if (!running) return;
                    try {
                        if (info.size == 0 || (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return;
                        ByteBuffer buffer = c.getOutputBuffer(index);
                        buffer.position(info.offset).limit(info.offset + info.size);
                        boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        int prefix = key ? headers.length : 0;
                        byte[] data = new byte[prefix + info.size];
                        if (key) System.arraycopy(headers, 0, data, 0, prefix);
                        buffer.get(data, prefix, info.size);
                        output.frame(key, info.presentationTimeUs * 1000L, data);
                    } finally { c.releaseOutputBuffer(index, false); }
                }
                public void onError(MediaCodec c, MediaCodec.CodecException e) {
                    if (running) output.failure(e.getDiagnosticInfo());
                }
            }, thread);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            input = codec.createInputSurface();
            running = true;
            codec.start();
        } catch (Exception error) { close(); throw error; }
    }
    void setBitrate(int value) {
        if(!running || value==currentBitrate)return;
        Bundle params=new Bundle();
        params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,value);
        try{
            codec.setParameters(params);
            currentBitrate=value;
        }catch(IllegalArgumentException | IllegalStateException e){
            android.util.Log.w("LensLink","Encoder rejected a live bitrate adjustment",e);
        }
    }
    void keyframe() {
        Bundle args = new Bundle();
        args.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
        if (running) codec.setParameters(args);
    }
    public void close() {
        running = false;
        codec.release();
        if (input != null) input.release();
    }
}
