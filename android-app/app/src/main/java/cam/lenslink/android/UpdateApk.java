package cam.lenslink.android;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.util.Log;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.function.IntConsumer;
import javax.net.ssl.HttpsURLConnection;

final class UpdateApk {
    final String version, url, sha;
    final long size, build;
    final JSONObject manifest;

    UpdateApk(JSONObject data) throws IOException {
        manifest=data;
        version=data.optString("version");
        build=data.optLong("build",0);
        JSONObject file=data.optJSONObject("apk");
        if(data.optInt("schema")!=1 || !ReleaseUpdates.validVersion(version) || file==null ||
                (data.has("build") && (build<1 || build>Integer.MAX_VALUE)))throw new IOException("Invalid update manifest");
        String filename="LensLink-Android-"+version+".apk";
        url=ReleaseUpdates.BASE+"/releases/android-v"+version+(build==0?"":"/build."+build)+"/"+filename;
        sha=file.optString("sha256");
        size=file.optLong("size");
        if(!url.equals(file.optString("url")) || !filename.equals(file.optString("name")) ||
                size<=0 || size>256L*1024*1024 || !sha.matches("[0-9a-f]{64}"))throw new IOException("Invalid APK metadata");
    }
    boolean newerThan(String name,long code){
        return ReleaseUpdates.newer(version,name) || (name.equals(version) && build>code);
    }
    String label(){return build==0?version:version+" ("+build+")";}

    static File directory(Context c){return new File(c.getCacheDir(),"app-updates");}
    File file(Context c){return new File(directory(c),sha+".apk");}

    /** Stage privately and publish the file to the installer only after all checks pass. */
    File prepare(Context c,IntConsumer progress) throws Exception {
        File dir=directory(c);
        if(!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())throw new IOException("No update cache");
        File ready=file(c);
        if(ready.isFile() && ready.length()==size){
            try(InputStream in=new FileInputStream(ready)){
                if(copyVerified(in,null,progress)){validatePackage(c,ready);return ready;}
            }
        }
        File part=File.createTempFile("download-",".apk",dir);
        HttpsURLConnection connection=(HttpsURLConnection)new URL(url).openConnection();
        try{
            connection.setConnectTimeout(10000);connection.setReadTimeout(20000);
            connection.setInstanceFollowRedirects(false);
            if(connection.getResponseCode()!=200)throw new IOException("APK download unavailable");
            try(InputStream in=connection.getInputStream();OutputStream out=new FileOutputStream(part)){
                if(!copyVerified(in,out,progress))throw new IOException("APK digest or size mismatch");
            }
            validatePackage(c,part);
            Files.move(part.toPath(),ready.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            return ready;
        }finally{
            connection.disconnect();
            if(part.exists() && !part.delete())Log.d("LensLink","Update cache cleanup deferred");
        }
    }
    boolean copyVerified(InputStream in,OutputStream out,IntConsumer progress) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        byte[] buf=new byte[32768];
        long count=0;int previous=-1;
        for(int n;(n=in.read(buf))!=-1;){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            count+=n;
            if(count>size)return false;
            digest.update(buf,0,n);if(out!=null)out.write(buf,0,n);
            int pct=(int)(100L*count/size);
            if(pct!=previous){progress.accept(pct);previous=pct;}
        }
        StringBuilder hex=new StringBuilder(64);
        for(byte b:digest.digest())hex.append(String.format(Locale.ROOT,"%02x",b & 255));
        return count==size && sha.contentEquals(hex);
    }
    private void validatePackage(Context c,File path) throws Exception {
        PackageManager pm=c.getPackageManager();
        PackageInfo own=pm.getPackageInfo(c.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
        PackageInfo next=pm.getPackageArchiveInfo(path.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES);
        if(next==null || !own.packageName.equals(next.packageName) || !version.equals(next.versionName)
                || next.getLongVersionCode()<=own.getLongVersionCode() || (build!=0 && build!=next.getLongVersionCode())
                || !trustedSigner(own.signingInfo,next.signingInfo))throw new IOException("APK identity or version mismatch");
    }
    private static boolean trustedSigner(SigningInfo own,SigningInfo next){
        if(own==null || next==null)return false;
        Signature[] active=own.getApkContentsSigners();
        if(active.length==1 && !next.hasMultipleSigners())
            return Arrays.asList(next.getSigningCertificateHistory()).contains(active[0]);
        return new HashSet<>(Arrays.asList(active)).equals(new HashSet<>(Arrays.asList(next.getApkContentsSigners())));
    }
}
