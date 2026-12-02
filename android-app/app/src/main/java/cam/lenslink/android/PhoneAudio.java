package cam.lenslink.android;

import android.media.*;
import java.nio.*;


final class PhoneAudio implements AutoCloseable {
    interface Output { void audio(int type, long pts, byte[] samples); void failure(String reason); }
    private final AudioRecord record;
    private final Thread reader;
    private volatile boolean running = true;
    volatile boolean metering;
    volatile float peakDb=Float.NaN;
    PhoneAudio(android.content.Context context,boolean reference, AudioDeviceInfo device, AudioPlaybackCaptureConfiguration playback, Output output) throws Exception {
        if(context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Microphone permission required");
        int rate = reference ? 16000 : 48000;
        int mask = playback == null ? AudioFormat.CHANNEL_IN_MONO : AudioFormat.CHANNEL_IN_STEREO;
        int channels = mask == AudioFormat.CHANNEL_IN_MONO ? 1 : 2;
        AudioFormat format = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(mask).build();
        int size = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord.Builder builder = new AudioRecord.Builder().setAudioFormat(format)
                .setBufferSizeInBytes(Math.max(size, rate * channels / 5));
        if (playback != null) builder.setAudioPlaybackCaptureConfig(playback);
        else builder.setAudioSource(MediaRecorder.AudioSource.MIC);
        record = builder.build();
        try {
            if (device != null && !record.setPreferredDevice(device))
                throw new IllegalStateException("Microphone unavailable");
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                throw new IllegalStateException("Microphone did not start");
        } catch (Exception error) { record.release(); throw error; }
        reader = new Thread(() -> {
            short[] samples = new short[rate / 50 * channels];
            AudioTimestamp stamp = new AudioTimestamp();
            long position = 0;
            long origin = System.nanoTime();
            int peak=0;long meterStart=0;
            while (running) {
                int count = record.read(samples, 0, samples.length, AudioRecord.READ_BLOCKING);
                if (count <= 0) {
                    if (running) output.failure("Audio capture interrupted (" + count + ")");
                    break;
                }
                if (record.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS)
                    origin = stamp.nanoTime - stamp.framePosition * 1000000000L / rate;
                long pts = origin + position * 1000000000L / rate;
                position += count / channels;
                boolean duplicate = !reference && channels == 1;
                ByteBuffer bytes = ByteBuffer.allocate(count * (duplicate ? 4 : 2)).order(ByteOrder.LITTLE_ENDIAN);
                boolean observe=metering;
                for (int i = 0; i < count; i++) {
                    if(observe)peak=Math.max(peak,Math.abs((int)samples[i]));
                    bytes.putShort(samples[i]);
                    if (duplicate) bytes.putShort(samples[i]);
                }
                if(observe){
                    long now=System.nanoTime();
                    if(now-meterStart>=100_000_000L){
                        peakDb=peak==0?-90f:(float)(20*Math.log10(peak/32768.0));
                        peak=0;meterStart=now;
                    }
                }else{peakDb=Float.NaN;peak=0;meterStart=0;}
                output.audio(reference ? 9 : 10, pts, bytes.array());
            }
        }, "LensLink audio");
        reader.start();
    }
    public void close() {
        running = false;
        record.stop();
        try { reader.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        record.release();
    }
}
