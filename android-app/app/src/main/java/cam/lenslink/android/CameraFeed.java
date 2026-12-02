package cam.lenslink.android;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.PointF;
import android.hardware.camera2.*;
import android.hardware.camera2.params.*;
import android.media.*;
import android.os.*;
import android.util.*;
import android.view.Surface;
import org.json.*;
import java.util.*;
import static android.hardware.camera2.CaptureRequest.*;

final class CameraFeed implements AutoCloseable {
    final Context context;
    final CameraManager manager;
    final android.content.SharedPreferences preferences;
    final Handler handler;
    final Map<String,String> lenses = new LinkedHashMap<>();
    CameraCharacteristics info;
    String lens;
    int width = 1920, height = 1080, fps = 30;
    String codec = "h264", quality = "maximum", color = "sdr";
    double zoom = 1, ev, focus = -1;
    double reframeZoom = 1, x = .5, y = .5;
    boolean torch, exposureLocked, whiteLocked, stabilization;
    int iso, measuredIso=200;
    long measuredShutter=10000000L;
    double measuredFocus=.5, temperature=0, tint=0;
    String flicker="auto";
    int focusSequence;
    final CameraCaptureSession.CaptureCallback readings = new CameraCaptureSession.CaptureCallback() {
        @Override public void onCaptureCompleted(CameraCaptureSession active,CaptureRequest sent,TotalCaptureResult result) {
            if(active!=session) return;
            Integer sensitivity=result.get(CaptureResult.SENSOR_SENSITIVITY);
            Long duration=result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            Float distance=result.get(CaptureResult.LENS_FOCUS_DISTANCE);
            if(sensitivity!=null) measuredIso=sensitivity;
            if(duration!=null) measuredShutter=duration;
            if(distance!=null && nearestFocus()>0) measuredFocus=1-distance/nearestFocus();
            updateMetering(result);
        }
    };

    PointF tapPoint;
    boolean pinnedPoint,faceFocus=true;
    private int faceMode;
    private Rect face;
    private long nextFaceUpdate, tapStarted;
    private boolean settledFocus;
    private double tapLight;

    long shutter;
    CaptureRequest.Builder request;
    CameraCaptureSession session;
    CameraDevice camera;
    StreamEncoder encoder;
    int generation;
    interface Events extends StreamEncoder.Output { void cameraUnavailable(); }
    final Events output;
    private boolean videoHeld, hasPreview;

    CameraFeed(Context context, Handler handler, Events output) throws Exception {
        this.context=context.getApplicationContext();
        manager = context.getSystemService(CameraManager.class);
        preferences = context.getSharedPreferences("camera", Context.MODE_PRIVATE);
        this.handler = handler;
        this.output = output;
        quality=preferences.getString("quality","maximum");
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            boolean front = Objects.equals(c.get(CameraCharacteristics.LENS_FACING), CameraCharacteristics.LENS_FACING_FRONT);
            String name = (front ? "Front " : "Rear ") + id;
            lenses.put(name, id);
            if (lens == null || (!front && isFront())) select(name);
        }
        String preferred=preferences.getString("lens","");
        if(lenses.containsKey(preferred)) select(preferred);
        if (lens == null) throw new IllegalStateException("No camera available");
        if (!sizes().contains(new Size(width,height))) {
            Size size = sizes().stream().filter(s -> s.getWidth() <= 1920).findFirst().orElse(sizes().get(0));
            width = size.getWidth(); height = size.getHeight();
        }
    }
    boolean isFront() { return Objects.equals(info.get(CameraCharacteristics.LENS_FACING), CameraCharacteristics.LENS_FACING_FRONT); }
    void select(String name) throws CameraAccessException {
        info = manager.getCameraCharacteristics(lenses.get(name));
        lens = name;
        clearMetering();
        int[] detectors=info.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES);
        faceMode=STATISTICS_FACE_DETECT_MODE_OFF;
        if(detectors!=null)for(int mode:detectors){
            if(mode==STATISTICS_FACE_DETECT_MODE_SIMPLE){faceMode=mode;break;}
            if(mode==STATISTICS_FACE_DETECT_MODE_FULL)faceMode=mode;
        }
        faceFocus=preferences.getBoolean("faceFocus",true);
        reframeZoom = 1; x = .5; y = .5;
        zoom = 1; ev = 0; focus = -1; iso = 0; shutter = 0;
        temperature=0; tint=0; focusSequence++; torch = false; exposureLocked = false; whiteLocked = false;
        try {
            JSONObject saved = new JSONObject(preferences.getString("controls."+name,"{}"));
            zoom = Math.max(1, Math.min(maxZoom(),saved.optDouble("zoom",1)));
            ev = saved.optDouble("ev",0);
            focus = saved.optDouble("focus",-1);
            if(manualExposure()) {
                iso = saved.optInt("iso",0);
                shutter = saved.optLong("shutter",0);
            }
            temperature = saved.optDouble("kelvin",0);
            tint = saved.optDouble("tint",0);
            whiteLocked = saved.optBoolean("whiteLocked",false);
            stabilization = saved.optBoolean("stabilization",false);
            flicker = saved.optString("flicker","auto");
        } catch (JSONException ignored) { /* Older settings may have no lens profile. */ }
    }
    void rememberLens() {
        JSONObject values = Json.object("zoom",zoom,"ev",ev,"focus",focus,"iso",iso,"shutter",shutter,
                "kelvin",temperature,"tint",tint,"whiteLocked",whiteLocked,"stabilization",stabilization,"flicker",flicker);
        preferences.edit().putString("controls."+lens,values.toString()).putString("lens",lens).apply();
    }
    List<Size> sizes() {
        StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        List<Size> result = Arrays.asList(map.getOutputSizes(MediaCodec.class));
        result.sort(Comparator.comparingInt(Size::getWidth).reversed());
        return result;
    }
    String resolution() { return height == 2160 ? "4K" : height + "p"; }
    boolean hlgAvailable() {
        if(Build.VERSION.SDK_INT<33) return false;
        DynamicRangeProfiles profiles=info.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES);
        if(profiles==null || !profiles.getSupportedProfiles().contains(DynamicRangeProfiles.HLG10)) return false;
        MediaFormat format=MediaFormat.createVideoFormat("video/hevc",width,height);
        format.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10);
        return new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)!=null;
    }
    boolean supportsFormat(Size size,int rate,String selectedCodec) {
        if(!sizes().contains(size)) return false;
        Range<Integer>[] ranges=info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if(ranges==null || Arrays.stream(ranges).noneMatch(r->r.getUpper()==rate)) return false;
        long duration=info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputMinFrameDuration(MediaCodec.class,size);
        if(duration>0 && duration*rate>1010000000L) return false;
        MediaFormat format=MediaFormat.createVideoFormat(selectedCodec.equals("hevc")?"video/hevc":"video/avc",size.getWidth(),size.getHeight());
        format.setInteger(MediaFormat.KEY_FRAME_RATE,rate);
        return new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)!=null;
    }
    AdaptiveBitrate bitrate;
    int previewWidth=1920,previewHeight=1080;
    void choosePreviewSize(int viewWidth,int viewHeight) {
        StreamConfigurationMap map=info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes=map.getOutputSizes(android.graphics.SurfaceTexture.class);
        int maxWidth=Math.min(width,Math.min(1920,Math.max(viewWidth,viewHeight)));
        Size best=null;
        // Same framing as the encoded image, with no second full-resolution 4K stream.
        for(Size item:sizes){
            if((long)item.getWidth()*height!=(long)item.getHeight()*width)continue;
            if(best==null || (item.getWidth()<=maxWidth && (best.getWidth()>maxWidth || item.getWidth()>best.getWidth()))
                    || (best.getWidth()>maxWidth && item.getWidth()<best.getWidth()))best=item;
        }
        if(best==null)best=Arrays.stream(sizes).min(Comparator.comparingDouble(item->
                Math.abs((double)item.getWidth()/item.getHeight()-(double)width/height))).orElse(new Size(width,height));
        previewWidth=best.getWidth();previewHeight=best.getHeight();
    }
    void start(Surface preview) throws Exception {
        if(context.checkSelfPermission(android.Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Camera permission required");
        close();
        final int token = generation;
        bitrate=new AdaptiveBitrate(height,fps,codec.equals("hevc"),color.equals("hlg"),quality.equals("maximum"));
        encoder = new StreamEncoder(codec.equals("hevc") ? "video/hevc" : "video/avc",
                width, height, fps, bitrate.current, color.equals("hlg"), handler, output);
        manager.openCamera(lenses.get(lens), new CameraDevice.StateCallback() {
            public void onOpened(CameraDevice opened) {
                if (token != generation) { opened.close(); return; }
                camera = opened;
                try {
                    request = opened.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                    if(!videoHeld)request.addTarget(encoder.input);
                    List<Surface> surfaces = new ArrayList<>();
                    surfaces.add(encoder.input);
                    hasPreview=preview!=null && !color.equals("hlg");
                    if (hasPreview) { request.addTarget(preview); surfaces.add(preview); }
                    CameraCaptureSession.StateCallback callback = new CameraCaptureSession.StateCallback() {
                        public void onConfigured(CameraCaptureSession active) {
                            if (token != generation) { active.close(); return; }
                            session = active;
                            try { apply(); } catch (Exception error) { output.failure(error.toString()); }
                        }
                        public void onConfigureFailed(CameraCaptureSession active) {
                            if (token == generation) output.failure("Capture format unavailable");
                        }
                    };
                    if (Build.VERSION.SDK_INT >= 33) {
                        List<OutputConfiguration> outputs = new ArrayList<>();
                        for (Surface surface : surfaces) {
                            OutputConfiguration cfg = new OutputConfiguration(surface);
                            cfg.setTimestampBase(OutputConfiguration.TIMESTAMP_BASE_MONOTONIC);
                            if(color.equals("hlg")) cfg.setDynamicRangeProfile(DynamicRangeProfiles.HLG10);
                            outputs.add(cfg);
                        }
                        opened.createCaptureSession(new SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                                outputs, handler::post, callback));
                    } else opened.createCaptureSession(surfaces,callback,handler);
                } catch (Exception error) { output.failure(error.toString()); }
            }
            public void onDisconnected(CameraDevice d) { d.close(); if(token == generation)output.cameraUnavailable(); }
            public void onError(CameraDevice d,int code) {
                d.close();
                if(token!=generation)return;
                if(code==ERROR_CAMERA_IN_USE || code==ERROR_MAX_CAMERAS_IN_USE || code==ERROR_CAMERA_DISABLED)
                    output.cameraUnavailable();
                else output.failure("Camera error "+code);
            }
        }, handler);
    }
    private void repeatCapture() throws CameraAccessException {
        if(!videoHeld || hasPreview)session.setRepeatingRequest(request.build(),readings,handler);
    }

    void holdVideo(boolean hold) throws CameraAccessException {
        if(videoHeld==hold)return;
        videoHeld=hold;
        if(request==null || encoder==null)return;
        if(hold)request.removeTarget(encoder.input);
        else request.addTarget(encoder.input);
        if(session==null)return;
        if(hold && !hasPreview)session.stopRepeating();
        else repeatCapture();
    }
    private <T> void set(CaptureRequest.Key<T> key, T value) {
        if (info.getAvailableCaptureRequestKeys().contains(key)) request.set(key,value);
    }
    private float maxZoom() { Float value = info.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM); return value == null ? 1 : value; }
    private float nearestFocus() { Float value = info.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE); return value == null ? 0 : value; }
    private static int bound(int value,int low,int high) { return Math.max(low,Math.min(value,high)); }
    boolean manualActive(){ return iso>0 && shutter>0; }

    void setGestureZoom(double value) throws CameraAccessException {
        zoom=Math.max(1,Math.min(maxZoom(),value));
        apply();
    }
    void setGestureBias(double value) throws CameraAccessException {
        Rational step=info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
        Range<Integer> range=info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
        if(range==null || step==null || step.doubleValue()<=0)return;
        int index=range.clamp((int)Math.round(value/step.doubleValue()));
        double actual=index*step.doubleValue();
        if(ev!=actual){ev=actual;apply();}
    }
    private void clearMetering() {
        tapPoint=null; pinnedPoint=false; face=null; settledFocus=false; tapLight=0;nextFaceUpdate=0;
    }
    private boolean regions(CameraCharacteristics.Key<Integer> limit) {
        Integer count=info.get(limit);
        return count!=null && count>0;
    }
    boolean meterAt(PointF uv,boolean pinned) throws CameraAccessException {
        if(session==null)return false;
        boolean tracksFocus=nearestFocus()>0 && regions(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
        boolean tracksExposure=!manualActive() && !exposureLocked && regions(CameraCharacteristics.CONTROL_MAX_REGIONS_AE);
        if(!tracksFocus && !tracksExposure)return false;
        clearMetering();
        tapStarted=SystemClock.elapsedRealtime();
        tapPoint=uv; pinnedPoint=pinned;
        if(tracksFocus){focusSequence++; focus=-1;}
        apply();
        if(tracksFocus && Objects.equals(request.get(CONTROL_AF_MODE),CONTROL_AF_MODE_AUTO)) {
            set(CONTROL_AF_TRIGGER,CONTROL_AF_TRIGGER_START);
            try{session.capture(request.build(),readings,handler);}
            finally{set(CONTROL_AF_TRIGGER,CONTROL_AF_TRIGGER_IDLE);}
        }
        rememberLens();
        return true;
    }
    private Rect sensorArea() {
        if(request!=null && Objects.equals(request.get(DISTORTION_CORRECTION_MODE),DISTORTION_CORRECTION_MODE_OFF)) {
            Rect pre=info.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE);
            if(pre!=null)return pre;
        }
        return info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
    }
    static Rect spotInCrop(Rect crop,int width,int height,PointF uv) {
        float scale=Math.min(crop.width()/(float)width,crop.height()/(float)height);
        int w=Math.max(1,Math.round(width*scale)),h=Math.max(1,Math.round(height*scale));
        int left=crop.left+(crop.width()-w)/2,top=crop.top+(crop.height()-h)/2;
        int side=Math.max(1,Math.round(Math.min(w,h)*.12f));
        int x=bound(left+Math.round(uv.x*w)-side/2,left,left+w-side);
        int y=bound(top+Math.round(uv.y*h)-side/2,top,top+h-side);
        return new Rect(x,y,x+side,y+side);
    }
    private void applyMetering(Rect crop) {
        boolean detect=faceFocus && tapPoint==null && (focus<0 || !manualActive());
        if(faceMode!=STATISTICS_FACE_DETECT_MODE_OFF)set(STATISTICS_FACE_DETECT_MODE,
                detect?faceMode:STATISTICS_FACE_DETECT_MODE_OFF);
        Rect target=tapPoint!=null?spotInCrop(crop,previewWidth,previewHeight,tapPoint):
                detect && face!=null?new Rect(face):null;
        MeteringRectangle[] point=target!=null && target.intersect(crop)?
                new MeteringRectangle[]{new MeteringRectangle(target,MeteringRectangle.METERING_WEIGHT_MAX)}:null;
        // A zero-weight region explicitly returns this algorithm to the device default.
        MeteringRectangle[] automatic={new MeteringRectangle(0,0,0,0,0)};
        if(regions(CameraCharacteristics.CONTROL_MAX_REGIONS_AF))
            set(CONTROL_AF_REGIONS,focus<0 && point!=null?point:automatic);
        if(regions(CameraCharacteristics.CONTROL_MAX_REGIONS_AE))
            set(CONTROL_AE_REGIONS,!manualActive() && !exposureLocked && point!=null?point:automatic);
    }

    private void updateMetering(TotalCaptureResult result) {
        long now=SystemClock.elapsedRealtime();
        if(tapPoint!=null){
            if(pinnedPoint || now-tapStarted<1200)return;
            Integer af=result.get(CaptureResult.CONTROL_AF_STATE);
            boolean scan=Objects.equals(af,CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN);
            boolean scene=Objects.equals(result.get(CaptureResult.CONTROL_AF_SCENE_CHANGE),
                    CaptureResult.CONTROL_AF_SCENE_CHANGE_DETECTED);
            double light=(double)measuredIso*measuredShutter;
            if(tapLight==0)tapLight=light;
            if(!scene && !(settledFocus && scan) && !(light>tapLight*4 || light<tapLight/4)){
                settledFocus|=Objects.equals(af,CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED);
                return;
            }
            clearMetering();
        } else {
            if(!faceFocus || faceMode==STATISTICS_FACE_DETECT_MODE_OFF || now<nextFaceUpdate)return;
            nextFaceUpdate=now+250;
            Face[] faces=result.get(CaptureResult.STATISTICS_FACES);
            Rect next=null;
            if(faces!=null)for(Face candidate:faces){
                Rect box=candidate.getBounds();
                if(next==null || (long)box.width()*box.height()>(long)next.width()*next.height())next=box;
            }
            if(next==null && face==null)return;
            if(next!=null && face!=null && Math.abs(next.centerX()-face.centerX())<Math.max(4,face.width()/8)
                    && Math.abs(next.centerY()-face.centerY())<Math.max(4,face.height()/8)
                    && Math.abs(next.width()-face.width())<Math.max(4,face.width()/6))return;
            face=next;
        }
        try {
            Rect crop=request.get(SCALER_CROP_REGION);
            applyMetering(crop==null?sensorArea():crop);
            repeatCapture();
        } catch(CameraAccessException e){output.failure(e.toString());}
    }
    void apply() throws CameraAccessException {
        if (session == null) return;
        Range<Integer>[] ranges = info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges != null) Arrays.stream(ranges).filter(r -> r.getUpper() == fps)
                .max(Comparator.comparingInt((Range<Integer> r) -> r.getLower().intValue())).ifPresent(r -> set(CONTROL_AE_TARGET_FPS_RANGE,r));
        Rect area = sensorArea();
        zoom = Math.max(1,Math.min(maxZoom(),zoom));
        SensorCrop crop = SensorCrop.calculate(area.width(), area.height(), width, height,
                zoom, reframeZoom, x, y, maxZoom());
        reframeZoom = crop.magnification;
        x = crop.centerX;
        y = crop.centerY;
        int left = area.left + crop.left;
        int top = area.top + crop.top;
        Rect region=new Rect(left,top,left+crop.width,top+crop.height);
        set(SCALER_CROP_REGION,region);
        applyMetering(region);
        if (nearestFocus() > 0) {
            int[] modes = info.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            if (focus >= 0) {
                set(CONTROL_AF_MODE,CONTROL_AF_MODE_OFF);
                set(LENS_FOCUS_DISTANCE,(float)((1-focus)*nearestFocus()));
            } else if (Arrays.stream(modes).anyMatch(v -> v == CONTROL_AF_MODE_CONTINUOUS_VIDEO)) {
                set(CONTROL_AF_MODE,CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            } else if (Arrays.stream(modes).anyMatch(v -> v == CONTROL_AF_MODE_CONTINUOUS_PICTURE)){
                set(CONTROL_AF_MODE,CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            } else if (Arrays.stream(modes).anyMatch(v -> v == CONTROL_AF_MODE_AUTO)){
                set(CONTROL_AF_MODE,CONTROL_AF_MODE_AUTO);
            }
        }
        if (Boolean.TRUE.equals(info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)))
            set(FLASH_MODE,torch ? FLASH_MODE_TORCH : FLASH_MODE_OFF);
        boolean manual = manualExposure() && iso > 0 && shutter > 0;
        set(CONTROL_AE_MODE,manual ? CONTROL_AE_MODE_OFF : CONTROL_AE_MODE_ON);
        if (manual) {
            set(SENSOR_SENSITIVITY,info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE).clamp(iso));
            set(SENSOR_EXPOSURE_TIME,info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE).clamp(Math.min(shutter,1000000000L/fps)));
        } else {
            Rational step = info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
            Range<Integer> range = info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
            if (range != null && step != null && step.floatValue() > 0)
                set(CONTROL_AE_EXPOSURE_COMPENSATION,range.clamp(Math.round((float)ev / step.floatValue())));
        }
        if (Boolean.TRUE.equals(info.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE))) set(CONTROL_AE_LOCK,exposureLocked);
        if (Boolean.TRUE.equals(info.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE))) set(CONTROL_AWB_LOCK,whiteLocked);
        int[] stab = info.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
        if (stab != null && Arrays.stream(stab).anyMatch(v -> v == CONTROL_VIDEO_STABILIZATION_MODE_ON))
            set(CONTROL_VIDEO_STABILIZATION_MODE,stabilization ? CONTROL_VIDEO_STABILIZATION_MODE_ON : CONTROL_VIDEO_STABILIZATION_MODE_OFF);
        int flickerMode="50".equals(flicker)?CONTROL_AE_ANTIBANDING_MODE_50HZ:
                "60".equals(flicker)?CONTROL_AE_ANTIBANDING_MODE_60HZ:"off".equals(flicker)?CONTROL_AE_ANTIBANDING_MODE_OFF:CONTROL_AE_ANTIBANDING_MODE_AUTO;
        int[] options=info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES);
        if(options!=null && Arrays.stream(options).anyMatch(v->v==flickerMode)) set(CONTROL_AE_ANTIBANDING_MODE,flickerMode);
        if(temperature>0 && supportsManualColor()) {
            set(CONTROL_AWB_LOCK,false);
            set(CONTROL_AWB_MODE,CONTROL_AWB_MODE_OFF);
            set(COLOR_CORRECTION_MODE,COLOR_CORRECTION_MODE_TRANSFORM_MATRIX);
            // Approximate neutral gains. Camera-specific calibration can refine the result.
            double ratio=temperature/5000.0;
            float green=(float)Math.pow(2,tint/300);
            float red=(float)(1.85*Math.pow(ratio,.8));
            float blue=(float)(1.65*Math.pow(ratio,-.85));
            float scale=Math.min(1,Math.min(green,Math.min(red,blue)));
            set(COLOR_CORRECTION_GAINS,new RggbChannelVector(red/scale,green/scale,green/scale,blue/scale));
            int[] identity={1,1,0,1,0,1,0,1,1,1,0,1,0,1,0,1,1,1};
            set(COLOR_CORRECTION_TRANSFORM,new ColorSpaceTransform(identity));
        } else set(CONTROL_AWB_MODE,CONTROL_AWB_MODE_AUTO);
        repeatCapture();
    }
    Range<Double> dialRange(String key) {
        switch(key){
            case "EV":
                Range<Integer> steps=info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
                Rational step=info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
                if(steps!=null && step!=null && step.doubleValue()>0 && steps.getUpper()>steps.getLower())
                    return new Range<>(steps.getLower()*step.doubleValue(),steps.getUpper()*step.doubleValue());
                break;
            case "Focus":
                if(nearestFocus()>0 && info.getAvailableCaptureRequestKeys().contains(LENS_FOCUS_DISTANCE))
                    return new Range<>(0.,1.);
                break;
            case "Zoom":
                if(maxZoom()>1)return new Range<>(1.,(double)maxZoom());
                break;
            case "Tint":
                if(supportsManualColor())return new Range<>(-150.,150.);
                break;
            case "WB":
                if(supportsManualColor())return new Range<>(2500.,8000.);
                break;
            case "ISO":
                Range<Integer> isoRange=info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
                if(manualExposure() && isoRange!=null && isoRange.getUpper()>isoRange.getLower())
                    return new Range<>(isoRange.getLower().doubleValue(),isoRange.getUpper().doubleValue());
                break;
            case "Shutter":
                Range<Long> times=info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
                if(manualExposure() && times!=null){
                    double max=Math.min(times.getUpper(),1e9/fps);
                    if(max>times.getLower())return new Range<>(times.getLower().doubleValue(),max);
                }
                break;
        }
        return null;
    }
    boolean supportsManualColor() {
        return Arrays.stream(info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES))
                .anyMatch(v -> v == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING);
    }
    void focusTo(double target,double seconds) {
        clearMetering();
        int token=++focusSequence;
        double start=focus<0?measuredFocus:focus;
        if(seconds<=0 || !Double.isFinite(seconds)) { focus=target; return; }
        long begin=System.nanoTime();
        handler.post(new Runnable() {
            public void run() {
                if(token!=focusSequence || session==null) return;
                double fraction=Math.min(1,(System.nanoTime()-begin)/(1e9*Math.min(10,seconds)));
                focus=start+(target-start)*fraction*fraction*(3-2*fraction);
                try { apply(); } catch(CameraAccessException e) { output.failure(e.toString()); return; }
                if(fraction<1) handler.postDelayed(this,33);
            }
        });
    }
    boolean manualExposure() {
        return Arrays.stream(info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES))
                .anyMatch(v -> v == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR);
    }
    boolean supportsReframe() {
        return Objects.equals(info.get(CameraCharacteristics.SCALER_CROPPING_TYPE),
                CameraCharacteristics.SCALER_CROPPING_TYPE_FREEFORM) && maxZoom() > 1;
    }
    void settings(JSONObject j) throws CameraAccessException {
        switch (j.optString("cmd")) {
            case "zoom": zoom = j.optDouble("value",zoom); break;
            case "reframe":
                if (!supportsReframe()) return;
                reframeZoom = j.optDouble("zoom",reframeZoom);
                x = j.optDouble("x",x);
                y = j.optDouble("y",y);
                break;
            case "exposure_bias":
                setGestureBias(j.optDouble("value",ev));
                rememberLens();return;
            case "focus":
                if(j.has("faces")){
                    faceFocus=j.optBoolean("faces");
                    face=null;
                    preferences.edit().putBoolean("faceFocus",faceFocus).apply();
                }
                if(j.has("mode")) focusTo("locked".equals(j.optString("mode"))?
                        Math.min(1,Math.max(0,j.optDouble("lensPosition",measuredFocus))):-1,j.optDouble("rampSeconds",0));
                break;
            case "anti_flicker": flicker=j.optString("mode","auto"); break;
            case "flashlight": torch = j.optBoolean("on",torch); break;
            case "stabilization": stabilization = !"off".equals(j.optString("mode")); break;
            case "exposure":
                if ("auto".equals(j.optString("mode"))) { iso = 0; shutter = 0; }
                else if (manualExposure()) { iso = j.optInt("iso",iso); shutter = (long)(1e9*j.optDouble("shutterSeconds",shutter/1e9)); }
                break;
            case "lock":
                String target = j.optString("target"); boolean locked = j.optBoolean("on",true);
                if (target.equals("all") || target.equals("exposure")) {
                    exposureLocked = locked;
                    if(!locked) { iso=0; shutter=0; }
                }
                if(target.equals("all") || target.equals("focus")) focusTo(locked?measuredFocus:-1,0);
                if (target.equals("all") || target.equals("whiteBalance")) { whiteLocked=locked; if(!locked){temperature=0;tint=0;} }
                break;
            case "white_balance":
                whiteLocked = "locked".equals(j.optString("mode"));
                temperature=whiteLocked && j.has("temperature")?Math.min(8000,Math.max(2500,j.optDouble("temperature",5000))):0;
                tint=Math.max(-150,Math.min(150,j.optDouble("tint",0)));
                break;
            default: return;
        }
        apply();
        rememberLens();
    }
    boolean supportsFaceFocus(){
        return faceMode!=STATISTICS_FACE_DETECT_MODE_OFF && (regions(CameraCharacteristics.CONTROL_MAX_REGIONS_AF)
                || regions(CameraCharacteristics.CONTROL_MAX_REGIONS_AE));
    }
    private String formatKey="";
    private JSONObject formats;
    private JSONObject formatOptions() {
        String key=lens+"/"+width+"x"+height+"/"+fps+"/"+codec+"/"+color;
        if(key.equals(formatKey))return formats;
        JSONArray resolutions=new JSONArray(),rates=new JSONArray(),codecs=new JSONArray();
        for(Size size:sizes()) if(size.getWidth()*9==size.getHeight()*16 && supportsFormat(size,fps,codec))
            resolutions.put(size.getHeight()==2160?"4K":size.getHeight()+"p");
        Size current=new Size(width,height);
        for(int f:new int[]{24,25,30,50,60,120}) if(supportsFormat(current,f,codec)) rates.put(f);
        for(String c:new String[]{"h264","hevc"}) if((!color.equals("hlg") || c.equals("hevc")) && supportsFormat(current,fps,c)) codecs.put(c);
        JSONArray colors=new JSONArray().put("sdr");
        if(hlgAvailable()) colors.put("hlg");
        formats=Json.object("resolutions",resolutions,"frameRates",rates,"codecs",codecs,"colors",colors);
        formatKey=key;
        return formats;
    }
    JSONObject state() {
        JSONObject available=formatOptions();
        Range<Integer> sensitivities=info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
        Range<Long> times=info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
        return Json.object("supportsReframe",supportsReframe(),"reframe",reframeZoom>1 ? Json.object("zoom",reframeZoom,"x",x,"y",y) : null,"minISO",sensitivities==null?0:sensitivities.getLower(),"maxISO",sensitivities==null?0:sensitivities.getUpper(),
                "minShutterSeconds",times==null?0:times.getLower()/1e9,"maxShutterSeconds",times==null?0:Math.min(1.0/fps,times.getUpper()/1e9),
                "supportsWhiteBalanceLock",Boolean.TRUE.equals(info.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE)),
                "whiteBalanceTemperature",temperature,"whiteBalanceTint",tint,"hdr",color.equals("hlg"),
                "stabilization",stabilization?"standard":"off","antiFlicker",flicker,"resolutions",available.opt("resolutions"),"frameRates",available.opt("frameRates"),"codecs",available.opt("codecs"),"colors",available.opt("colors"),"color",color,
                "hasFlashlight",Boolean.TRUE.equals(info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)),"flashlight",torch,
                "camera",isFront() ? "front":"back","lens",lens,"lenses",new JSONArray(lenses.keySet()),
                "zoom",zoom,"maxZoom",maxZoom(),"faceFocus",faceFocus,"supportsFaceFocus",supportsFaceFocus(),"focusMode",focus >= 0 ? "locked":"auto",
                "lensPosition",focus < 0 ? measuredFocus : focus,"exposureBias",ev,"supportsManualExposure",manualExposure(),
                "exposureMode",iso > 0 && shutter > 0 ? "manual":"auto","iso",iso==0?measuredIso:iso,"shutterSeconds",(shutter==0?measuredShutter:shutter)/1e9,
                "whiteBalanceMode",whiteLocked?"locked":"auto","resolution",resolution(),"fps",fps,"codec",codec,"quality",quality);
    }
    public void close() {
        generation++;
        videoHeld=false;hasPreview=false;
        clearMetering();
        if (session != null) { session.close(); session = null; }
        if (camera != null) { camera.close(); camera = null; }
        if (encoder != null) { encoder.close(); encoder = null; }
        request = null;
    }
}
