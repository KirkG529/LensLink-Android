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
    private final Map<String,Double> fieldsOfView=new LinkedHashMap<>();
    CameraCharacteristics info;
    String lens;
    CaptureRates captureRates;
    private boolean constrained;
    int width = 1920, height = 1080, fps = 30;
    int preferredFps = fps;
    String codec = "h264", quality = "maximum", color = "sdr";
    double zoom = 1, ev, focus = -1;
    double reframeZoom = 1, x = .5, y = .5;
    boolean torch, exposureLocked, whiteLocked, stabilization;
    boolean isoFixed,shutterFixed,naturalMotion;
    int torchLevel=1;
    int iso, measuredIso=200;
    RggbChannelVector lastGains, sampledGains;
    ColorSpaceTransform lastMatrix, sampledMatrix;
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
            lastGains=result.get(CaptureResult.COLOR_CORRECTION_GAINS);
            lastMatrix=result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM);
            if(Objects.equals(sent.get(CONTROL_AWB_MODE),CONTROL_AWB_MODE_OFF)){
                if(lastGains==null)lastGains=sent.get(COLOR_CORRECTION_GAINS);
                if(lastMatrix==null)lastMatrix=sent.get(COLOR_CORRECTION_TRANSFORM);
            }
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
            float[] focal=c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            android.util.SizeF sensor=c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            if(focal!=null && focal.length>0 && sensor!=null && sensor.getWidth()>0 && focal[0]>0)
                fieldsOfView.put(name,focal[0]/(double)sensor.getWidth());
            if (lens == null || (!front && isFront())) select(name);
        }
        String preferred=preferences.getString("lens","");
        if(rememberSettings() && lenses.containsKey(preferred)) select(preferred);
        if (lens == null) throw new IllegalStateException("No camera available");
        if (!sizes().contains(new Size(width,height))) {
            Size size = sizes().stream().filter(s -> s.getWidth() <= 1920).findFirst().orElse(sizes().get(0));
            width = size.getWidth(); height = size.getHeight();
        }
        restoreFormat();
        if(manualExposure())updateExposureMode();
    }
    private void restoreFormat() {
        if(!rememberSettings())return;
        Size saved = new Size(preferences.getInt("videoWidth",width), preferences.getInt("videoHeight",height));
        String savedCodec = preferences.getString("videoCodec",codec), savedColor = preferences.getString("videoColor",color);
        preferredFps = preferences.getInt("videoFps",fps);
        int rate = supportedLensRate(saved,savedCodec,savedColor);
        if (rate > 0) {
            width=saved.getWidth();height=saved.getHeight();fps=rate;codec=savedCodec;color=savedColor;
        }
    }
    boolean rememberSettings(){return preferences.getBoolean("rememberSettings",true);}
    void rememberFormat() {
        if(!rememberSettings())return;
        preferences.edit().putInt("videoWidth",width).putInt("videoHeight",height).putInt("videoFps",preferredFps)
                .putString("videoCodec",codec).putString("videoColor",color).apply();
    }
    double lensFactor(String name){
        String side=name.startsWith("Front ")?"Front ":"Rear ";
        for(Map.Entry<String,Double> entry:fieldsOfView.entrySet())if(entry.getKey().startsWith(side))
            return fieldsOfView.getOrDefault(name,entry.getValue())/entry.getValue();
        return 1;
    }
    boolean isFront() { return Objects.equals(info.get(CameraCharacteristics.LENS_FACING), CameraCharacteristics.LENS_FACING_FRONT); }
    void select(String name) throws CameraAccessException {
        info = manager.getCameraCharacteristics(lenses.get(name));
        lens = name;
        captureRates = new CaptureRates(info);
        lastGains=sampledGains=null;lastMatrix=sampledMatrix=null;
        torchLevel=1;
        if(Build.VERSION.SDK_INT>=35 && maxTorch()>1){
            Integer level=info.get(CameraCharacteristics.FLASH_TORCH_STRENGTH_DEFAULT_LEVEL);
            if(level!=null)torchLevel=level;
        }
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
        isoFixed=false;shutterFixed=false;naturalMotion=false;
        temperature=0; tint=0; focusSequence++; torch = false; exposureLocked = false; whiteLocked = false;
        try {
            JSONObject saved = new JSONObject(rememberSettings()?preferences.getString("controls."+name,"{}"):"{}");
            zoom = Math.max(1, Math.min(maxZoom(),saved.optDouble("zoom",1)));
            ev = saved.optDouble("ev",0);
            focus = saved.optDouble("focus",-1);
            if(hasManualSensor()) {
                iso = saved.optInt("iso",0);
                shutter = saved.optLong("shutter",0);
                isoFixed=saved.optBoolean("isoFixed",iso>0);
                shutterFixed=saved.optBoolean("shutterFixed",shutter>0);
                naturalMotion=saved.optBoolean("naturalMotion",false);
            }
            temperature = saved.optDouble("kelvin",0);
            tint = saved.optDouble("tint",0);
            whiteLocked = saved.optBoolean("whiteLocked",false);
            JSONArray gains=saved.optJSONArray("sampleGains"),matrix=saved.optJSONArray("sampleMatrix");
            if(whiteLocked && gains!=null && matrix!=null && gains.length()==4 && matrix.length()==18){
                int[] elements=new int[18];for(int i=0;i<18;i++)elements[i]=matrix.getInt(i);
                sampledMatrix=new ColorSpaceTransform(elements);
                sampledGains=new RggbChannelVector((float)gains.getDouble(0),(float)gains.getDouble(1),
                        (float)gains.getDouble(2),(float)gains.getDouble(3));
            }
            stabilization = saved.optBoolean("stabilization",false);
            flicker = saved.optString("flicker","auto");
        } catch (JSONException ignored) { /* Older settings may have no lens profile. */ }
    }
    // A slower lens may temporarily limit capture without changing the user's target.
    int supportedLensRate(Size size,String selectedCodec,String selectedColor) {
        for(int rate:captureRates.candidates().headSet(preferredFps,true).descendingSet())
            if(supportsFormat(size,rate,selectedCodec,selectedColor))return rate;
        return 0;
    }
    void rememberLens() {
        if(!rememberSettings())return;
        JSONObject values = Json.object("zoom",zoom,"ev",ev,"focus",focus,"iso",iso,"shutter",shutter,
                "isoFixed",isoFixed,"shutterFixed",shutterFixed,"naturalMotion",naturalMotion,
                "kelvin",temperature,"tint",tint,"whiteLocked",whiteLocked,"stabilization",stabilization,"flicker",flicker);
        if(sampledGains!=null && sampledMatrix!=null){
            int[] matrix=new int[18];sampledMatrix.copyElements(matrix,0);
            float[] gains=new float[4];sampledGains.copyTo(gains,0);
            try{values.put("sampleMatrix",new JSONArray(matrix));values.put("sampleGains",new JSONArray(gains));}
            catch(JSONException invalid){throw new IllegalStateException(invalid);}
        }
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
        return true;
    }
    boolean supportsFormat(Size size,int rate,String selectedCodec) {
        return supportsFormat(size,rate,selectedCodec,color);
    }
    boolean supportsFormat(Size size,int rate,String selectedCodec,String selectedColor) {
        if(!sizes().contains(size))return false;
        boolean hdr=selectedColor.equals("hlg");
        if(hdr && (!selectedCodec.equals("hevc") || !hlgAvailable()))return false;
        if(captureRates.regularRange(size,rate)==null && (hdr || !captureRates.highSpeedSupports(size,rate)))return false;
        return StreamEncoder.encoderName(selectedCodec.equals("hevc")?"video/hevc":"video/avc",
                size.getWidth(),size.getHeight(),rate,hdr)!=null;
    }
    AdaptiveBitrate bitrate;
    int previewWidth=1920,previewHeight=1080;
    void choosePreviewSize(int viewWidth,int viewHeight) {
        StreamConfigurationMap map=info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size outputSize=new Size(width,height);
        if(captureRates.regularRange(outputSize,fps)==null && captureRates.highSpeedSupports(outputSize,fps)){
            previewWidth=width;previewHeight=height;return;
        }
        Size[] sizes=map.getOutputSizes(android.graphics.SurfaceTexture.class);
        int maxWidth=Math.min(width,Math.min(1920,Math.max(viewWidth,viewHeight)));
        Size best=null;
        // Same framing as the encoded image, with no second full-resolution 4K stream.
        for(Size item:sizes){
            if((long)item.getWidth()*height!=(long)item.getHeight()*width || !captureRates.previewSupports(item,fps))continue;
            if(best==null || (item.getWidth()<=maxWidth && (best.getWidth()>maxWidth || item.getWidth()>best.getWidth()))
                    || (best.getWidth()>maxWidth && item.getWidth()<best.getWidth()))best=item;
        }
        if(best==null)best=Arrays.stream(sizes).filter(item->captureRates.previewSupports(item,fps)).min(Comparator.comparingDouble(item->
                Math.abs((double)item.getWidth()/item.getHeight()-(double)width/height))).orElse(new Size(width,height));
        previewWidth=best.getWidth();previewHeight=best.getHeight();
    }
    void start(Surface preview) throws Exception {
        if(context.checkSelfPermission(android.Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Camera permission required");
        close();
        final int token = generation;
        Size size=new Size(width,height);
        Range<Integer> normal=captureRates.regularRange(size,fps);
        constrained=normal==null && captureRates.highSpeedSupports(size,fps);
        Range<Integer> target=constrained?new Range<>(fps,fps):normal;
        bitrate=new AdaptiveBitrate(height,fps,codec.equals("hevc"),color.equals("hlg"),quality.equals("maximum"));
        encoder = new StreamEncoder(codec.equals("hevc") ? "video/hevc" : "video/avc",
                width, height, fps, bitrate.current, color.equals("hlg"), handler, output);
        manager.openCamera(lenses.get(lens), new CameraDevice.StateCallback() {
            public void onOpened(CameraDevice opened) {
                if (token != generation) { opened.close(); return; }
                camera = opened;
                try {
                    request = opened.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                    if(target!=null)request.set(CONTROL_AE_TARGET_FPS_RANGE,target);
                    if(!videoHeld)request.addTarget(encoder.input);
                    List<Surface> surfaces = new ArrayList<>();
                    surfaces.add(encoder.input);
                    hasPreview=preview!=null && !color.equals("hlg");
                    if (hasPreview) { request.addTarget(preview); surfaces.add(preview); }
                    CameraCaptureSession.StateCallback callback = new CameraCaptureSession.StateCallback() {
                        public void onConfigured(CameraCaptureSession active) {
                            if (token != generation) { active.close(); return; }
                            session = active;
                            try { apply(); rememberFormat(); } catch (Exception error) { output.failure(error.toString()); }
                        }
                        public void onConfigureFailed(CameraCaptureSession active) {
                            if (token == generation) output.failure("Capture format unavailable");
                        }
                    };
                    List<OutputConfiguration> outputs = new ArrayList<>();
                    for (Surface surface : surfaces) {
                        OutputConfiguration cfg = new OutputConfiguration(surface);
                        if (Build.VERSION.SDK_INT >= 33) {
                            cfg.setTimestampBase(OutputConfiguration.TIMESTAMP_BASE_MONOTONIC);
                            if(color.equals("hlg")) cfg.setDynamicRangeProfile(DynamicRangeProfiles.HLG10);
                        }
                        outputs.add(cfg);
                    }
                    SessionConfiguration config=new SessionConfiguration(constrained?
                            SessionConfiguration.SESSION_HIGH_SPEED:SessionConfiguration.SESSION_REGULAR,
                            outputs, handler::post, callback);
                    if(target!=null)config.setSessionParameters(request.build());
                    opened.createCaptureSession(config);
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
        if(videoHeld && !hasPreview)return;
        CaptureRequest frame=request.build();
        if(session instanceof CameraConstrainedHighSpeedCaptureSession){
            CameraConstrainedHighSpeedCaptureSession fast=(CameraConstrainedHighSpeedCaptureSession)session;
            fast.setRepeatingBurst(fast.createHighSpeedRequestList(frame),readings,handler);
        }else session.setRepeatingRequest(frame,readings,handler);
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
    float maxZoom() { Float value = info.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM); return value == null ? 1 : value; }
    private float nearestFocus() { Float value = info.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE); return value == null ? 0 : value; }
    private static int bound(int value,int low,int high) { return Math.max(low,Math.min(value,high)); }
    boolean exposureFixed(){ return exposureLocked || (isoFixed && shutterFixed); }
    boolean softwareMeter(){
        return !constrained && color.equals("sdr") && manualActive() && !exposureLocked && (!isoFixed || !shutterFixed);
    }
    long autoShutterLimit(){
        long longest=1000000000L/fps;
        if(!naturalMotion)return longest;
        long cap=longest/2;
        if(flicker.equals("50") || flicker.equals("60")){
            long period=1000000000L/(2*Integer.parseInt(flicker));
            long cycles=Math.min(Math.round(cap/(double)period),longest/period);
            if(cycles>0)cap=cycles*period;
        }
        return cap;
    }
    void updateExposureMode(){
        if(!color.equals("sdr") && (isoFixed || shutterFixed)){isoFixed=true;shutterFixed=true;}
        if(!isoFixed && !shutterFixed && (!naturalMotion || !color.equals("sdr"))){
            iso=0;shutter=0;return;
        }
        Range<Double> ir=dialRange("ISO"),sr=dialRange("Shutter");
        if(ir==null || sr==null)return;
        iso=(int)Math.round(ir.clamp((double)(iso>0?iso:measuredIso)));
        shutter=Math.round(sr.clamp((double)(shutter>0?shutter:measuredShutter)));
        if(!shutterFixed)shutter=Math.round(sr.clamp((double)Math.min(shutter,autoShutterLimit())));
    }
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
        if(!constrained && tracksFocus && Objects.equals(request.get(CONTROL_AF_MODE),CONTROL_AF_MODE_AUTO)) {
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
        if(Build.VERSION.SDK_INT>=35 && maxTorch()>1)set(FLASH_STRENGTH_LEVEL,torch?torchLevel:null);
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
        if(sampledGains!=null && sampledMatrix!=null && supportsManualColor()){
            set(CONTROL_AWB_LOCK,false);
            set(CONTROL_AWB_MODE,CONTROL_AWB_MODE_OFF);
            set(COLOR_CORRECTION_MODE,COLOR_CORRECTION_MODE_TRANSFORM_MATRIX);
            set(COLOR_CORRECTION_GAINS,sampledGains);
            set(COLOR_CORRECTION_TRANSFORM,sampledMatrix);
        }else if(temperature>0 && supportsManualColor()) {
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
    // The sample is in display RGB; undo the current colour transform before
    // applying channel ratios to the sensor gains of the frame we sampled.
    boolean balanceSample(double[] rgb) throws CameraAccessException {
        if(!supportsManualColor() || lastMatrix==null || lastGains==null)return false;
        float[] matrix=new float[9];
        for(int row=0;row<3;row++)for(int col=0;col<3;col++)matrix[row*3+col]=lastMatrix.getElement(col,row).floatValue();
        android.graphics.Matrix transform=new android.graphics.Matrix(),inverse=new android.graphics.Matrix();
        transform.setValues(matrix);
        if(!transform.invert(inverse))return false;
        inverse.getValues(matrix);
        double mean=(rgb[0]+rgb[1]+rgb[2])/3;
        double[] ratio=new double[3];
        for(int i=0;i<3;i++){
            int n=i*3;
            double observed=rgb[0]*matrix[n]+rgb[1]*matrix[n+1]+rgb[2]*matrix[n+2];
            double neutral=mean*(matrix[n]+matrix[n+1]+matrix[n+2]);
            if(observed<=0 || neutral<=0)return false;
            ratio[i]=neutral/observed;
        }
        double r=lastGains.getRed()*ratio[0],ge=lastGains.getGreenEven()*ratio[1];
        double go=lastGains.getGreenOdd()*ratio[1],b=lastGains.getBlue()*ratio[2];
        double unit=Math.min(Math.min(r,b),Math.min(ge,go));
        if(!Double.isFinite(unit) || unit<=0 || Math.max(Math.max(r,b),Math.max(ge,go))/unit>8)return false;
        sampledGains=new RggbChannelVector((float)(r/unit),(float)(ge/unit),(float)(go/unit),(float)(b/unit));
        sampledMatrix=lastMatrix;whiteLocked=true;temperature=0;tint=0;
        apply();rememberLens();return true;
    }
    boolean hasStabilization(){
        int[] modes=info.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
        return modes!=null && Arrays.stream(modes).anyMatch(v->v==CONTROL_VIDEO_STABILIZATION_MODE_ON);
    }
    String[] flickerChoices(){
        List<String> choices=new ArrayList<>();
        int[] modes=info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES);
        if(modes!=null)for(int mode:modes){
            switch(mode){
                case CONTROL_AE_ANTIBANDING_MODE_50HZ:choices.add("50 Hz");break;
                case CONTROL_AE_ANTIBANDING_MODE_60HZ:choices.add("60 Hz");break;
                case CONTROL_AE_ANTIBANDING_MODE_AUTO:choices.add("Auto");break;
                case CONTROL_AE_ANTIBANDING_MODE_OFF:choices.add("Off");break;
            }
        }
        return choices.toArray(new String[0]);
    }
    boolean hasTorch(){return Boolean.TRUE.equals(info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));}
    int maxTorch(){
        if(Build.VERSION.SDK_INT<35 || !hasTorch())return 0;
        Integer max=info.get(CameraCharacteristics.FLASH_TORCH_STRENGTH_MAX_LEVEL);
        return max==null?0:max;
    }
    Range<Double> dialRange(String key) {
        switch(key){
            case "Torch":return maxTorch()>1?new Range<>(0.,(double)maxTorch()):null;
            case "EV":
                Range<Integer> steps=info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
                Rational step=info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
                if(steps!=null && step!=null && step.doubleValue()>0 && steps.getUpper()>steps.getLower())
                    return new Range<>(steps.getLower()*step.doubleValue(),steps.getUpper()*step.doubleValue());
                break;
            case "Focus":
                if(!constrained && nearestFocus()>0 && info.getAvailableCaptureRequestKeys().contains(LENS_FOCUS_DISTANCE))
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
        return !constrained && Arrays.stream(info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES))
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
    boolean manualExposure() {return !constrained && hasManualSensor();}
    private boolean hasManualSensor() {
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
            case "flashlight":
                torch=hasTorch() && j.optBoolean("on",torch);
                if(j.has("strength"))torchLevel=bound(j.optInt("strength",torchLevel),1,Math.max(1,maxTorch()));
                break;
            case "stabilization": stabilization = !"off".equals(j.optString("mode")); break;
            case "exposure":
                if ("auto".equals(j.optString("mode"))) { isoFixed=false;shutterFixed=false;iso=0;shutter=0;updateExposureMode(); }
                else if(manualExposure()){
                    isoFixed=true;shutterFixed=true;iso=j.optInt("iso",measuredIso);
                    shutter=Math.round(1e9*j.optDouble("shutterSeconds",measuredShutter/1e9));updateExposureMode();
                }
                break;
            case "sensor_dial":
                if(!manualExposure())return;
                boolean fixed=j.optBoolean("fixed",true);
                if(j.optString("parameter").equals("ISO")){
                    isoFixed=fixed;if(fixed)iso=j.optInt("value",iso>0?iso:measuredIso);
                }else{
                    shutterFixed=fixed;if(fixed)shutter=j.optLong("value",shutter>0?shutter:measuredShutter);
                }
                if(!color.equals("sdr")){isoFixed=fixed;shutterFixed=fixed;}
                exposureLocked=false;updateExposureMode();break;
            case "natural_motion":
                if(!manualExposure() || !color.equals("sdr"))return;
                naturalMotion=j.optBoolean("on");updateExposureMode();break;
            case "lock":
                String target = j.optString("target"); boolean locked = j.optBoolean("on",true);
                if (target.equals("all") || target.equals("exposure")) {
                    exposureLocked = locked;
                    if(!locked) { isoFixed=false;shutterFixed=false;iso=0;shutter=0;updateExposureMode(); }
                }
                if(target.equals("all") || target.equals("focus")) focusTo(locked?measuredFocus:-1,0);
                if (target.equals("all") || target.equals("whiteBalance")) { whiteLocked=locked; if(!locked){temperature=0;tint=0;sampledGains=null;sampledMatrix=null;} }
                break;
            case "white_balance":
                sampledGains=null;sampledMatrix=null;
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
        for(int f:captureRates.candidates()) if(supportsFormat(current,f,codec)) rates.put(f);
        for(String c:new String[]{"h264","hevc"}) if((!color.equals("hlg") || c.equals("hevc")) && supportsFormat(current,fps,c)) codecs.put(c);
        JSONArray colors=new JSONArray().put("sdr");
        if(supportsFormat(current,fps,"hevc","hlg")) colors.put("hlg");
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
        videoHeld=false;hasPreview=false;constrained=false;
        clearMetering();
        if (session != null) { session.close(); session = null; }
        if (camera != null) { camera.close(); camera = null; }
        if (encoder != null) { encoder.close(); encoder = null; }
        request = null;
    }
}
