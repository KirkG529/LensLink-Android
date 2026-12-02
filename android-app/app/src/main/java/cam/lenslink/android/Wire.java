package cam.lenslink.android;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** One ordered, bounded stream per OBS connection. A slow peer reconnects at a keyframe. */
final class Wire implements AutoCloseable {
    interface Events {
        void connected(Peer peer);
        void control(Peer peer, JSONObject command);
        void disconnected(Peer peer);
        void failed(String message);
        void requestKeyframe(Peer peer);
    }
    static final int PORT = 9979;
    static final int MAGIC = 0x4f425343;
    static final int MAX_PAYLOAD = 16 * 1024 * 1024;
    private final ServerSocket listener;
    private final Events events;
    private volatile Peer current;
    private final NsdManager discovery;
    private NsdManager.RegistrationListener registration;
    Wire(Context context, Events events) throws IOException {
        discovery=context.getSystemService(NsdManager.class);
        this.events = events;
        listener = new ServerSocket();
        listener.setReuseAddress(true);
        listener.bind(new InetSocketAddress(PORT));
    }
    private void advertise(){
        NsdServiceInfo info=new NsdServiceInfo();
        info.setServiceName(Build.MODEL);
        info.setServiceType("_lenslink._tcp.");
        info.setPort(PORT);
        registration=new NsdManager.RegistrationListener(){
            public void onServiceRegistered(NsdServiceInfo service){}
            public void onServiceUnregistered(NsdServiceInfo service){}
            public void onRegistrationFailed(NsdServiceInfo service,int code){Log.w("LensLink","Discovery registration failed: "+code);}
            public void onUnregistrationFailed(NsdServiceInfo service,int code){Log.w("LensLink","Discovery removal failed: "+code);}
        };
        try{discovery.registerService(info,NsdManager.PROTOCOL_DNS_SD,registration);}
        catch(RuntimeException e){registration=null; Log.w("LensLink","Local network discovery unavailable",e);}
    }
    void start() {
        advertise();
        new Thread(() -> {
            while (!listener.isClosed()) {
                try {
                    Socket socket = listener.accept();
                    synchronized (this) {
                        if (listener.isClosed() || current != null) {
                            socket.close();
                            continue;
                        }
                        socket.setTcpNoDelay(true);
                        socket.setKeepAlive(true);
                        current = new Peer(socket);
                        current.start();
                    }
                } catch (IOException error) {
                    if (!listener.isClosed()) events.failed(error.getMessage());
                }
            }
        }, "LensLink accept").start();
    }
    private static final class Packet {
        final int type;
        final byte[] header,payload;
        final long queuedAt=System.nanoTime();
        Packet(int type,int flags,long pts,byte[] payload){
            this.type=type;
            this.payload=payload;
            header=ByteBuffer.allocate(20).putInt(MAGIC).put((byte)1).put((byte)type)
                    .putShort((short)flags).putLong(pts).putInt(payload.length).array();
        }
    }
    final class Peer implements AutoCloseable {
        final Socket socket;
        final ArrayBlockingQueue<Packet> queue = new ArrayBlockingQueue<>(192);
        int outstandingFrames, audioBytes;
        long droppedVideo, maxFrameDelay;
        long sentFrames,sentBytes,totalDropped;
        long[] totals(){synchronized(queue){return new long[]{sentFrames,sentBytes,totalDropped};}}
        long[] takePressure(){
            synchronized(queue){
                long[] sample={droppedVideo,maxFrameDelay/1_000_000};
                droppedVideo=0;maxFrameDelay=0;
                return sample;
            }
        }
        boolean announced,configured,awaitKey=true,keyRequested;
        long lastWrite=System.nanoTime();
        final AtomicBoolean closed = new AtomicBoolean();
        Thread writer;
        Peer(Socket socket) { this.socket = socket; }
        void json(int type, JSONObject body) {
            send(type, 0, 0, body.toString().getBytes(StandardCharsets.UTF_8));
        }
        void send(int type, int flags, long pts, byte[] data) {
            if (closed.get()) return;
            if (data.length > MAX_PAYLOAD) { close(); return; }
            boolean stalled=false,wantKey=false;
            synchronized(queue){
                if(type!=1 && !announced)return;
                if(queue.isEmpty() && outstandingFrames==0 && audioBytes==0)lastWrite=System.nanoTime();
                boolean full=queue.remainingCapacity()==0;
                boolean video=type==3,audio=type==9 || type==10;
                boolean key=(flags&1)!=0;
                if(video && !configured)return;
                if(video && (full || outstandingFrames>=12 || awaitKey && !key)){
                    if(full || outstandingFrames>=12){droppedVideo++;totalDropped++;}
                    awaitKey=true;
                    if(key)keyRequested=false;
                    if(!keyRequested && outstandingFrames<=6){wantKey=true;keyRequested=true;}
                } else if(!(audio && (full || audioBytes+data.length>200*1024))){
                    if(!full){
                        queue.add(new Packet(type,flags,pts,data));
                        if(type==1)announced=true;
                        if(type==2){configured=true;awaitKey=true;keyRequested=false;}
                        if(video){outstandingFrames++;awaitKey=false;keyRequested=false;}
                        if(audio)audioBytes+=data.length;
                    } else if(type==1 || type==2)stalled=true;
                }
                stalled|=queue.size()>=12 && System.nanoTime()-lastWrite>10_000_000_000L;
            }
            if(stalled)close();
            else if(wantKey)events.requestKeyframe(this);
        }
        void start() {
            writer = new Thread(() -> {
                try {
                    // Buffer the header and small audio chunks together. Large encoded
                    // frames are written directly from the encoder-owned byte array.
                    OutputStream output = new BufferedOutputStream(socket.getOutputStream(),8192);
                    while (!closed.get()) {
                        Packet packet=queue.take();
                        output.write(packet.header);output.write(packet.payload);output.flush();
                        synchronized(queue){
                            if(packet.type==3){
                                outstandingFrames--;sentFrames++;sentBytes+=packet.payload.length;
                                maxFrameDelay=Math.max(maxFrameDelay,System.nanoTime()-packet.queuedAt);
                            }
                            if(packet.type==9 || packet.type==10)audioBytes-=packet.payload.length;
                            lastWrite=System.nanoTime();
                        }
                    }
                } catch (IOException | InterruptedException ignored) {
                } finally { close(); }
            }, "LensLink send");
            writer.start();
            events.connected(this);
            new Thread(() -> {
                try (DataInputStream input = new DataInputStream(new BufferedInputStream(socket.getInputStream()))) {
                    while (!closed.get()) {
                        if (input.readInt() != MAGIC || input.readUnsignedByte() != 1) break;
                        int type = input.readUnsignedByte();
                        input.readUnsignedShort();
                        long pts = input.readLong();
                        int length = input.readInt();
                        if (length < 0 || length > 16384) break;
                        byte[] data = new byte[length];
                        input.readFully(data);
                        if (type == 5 && length == 0)
                            send(6, 0, System.nanoTime(), ByteBuffer.allocate(8).putLong(pts).array());
                        if (type == 7) events.control(this, new JSONObject(new String(data, StandardCharsets.UTF_8)));
                    }
                } catch (Exception ignored) {
                } finally { close(); }
            }, "LensLink receive").start();
        }
        public void close() {
            if (!closed.compareAndSet(false, true)) return;
            try { socket.close(); } catch (IOException ignored) {}
            if (writer != null) writer.interrupt();
            queue.clear();
            synchronized (Wire.this) {
                if (current == this) current = null;
                events.disconnected(this);
            }
        }
    }
    public synchronized void close() {
        if(registration!=null){
            try{discovery.unregisterService(registration);}
            catch(IllegalArgumentException ignored){ /* Registration already failed. */ }
            registration=null;
        }
        try { listener.close(); } catch (IOException ignored) {}
        if (current != null) current.close();
    }
}
