package cam.lenslink.android;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.TextView;
import android.view.View;
import android.content.pm.PackageInfo;
import android.provider.Settings;
import java.io.File;
import android.widget.Toast;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** Check the Android release channel on launch. Downloads require a user tap. Installation requires system confirmation. */
final class ReleaseUpdates {
    static final String BASE = "https://data.cldproxy.uno/lenslink/android";
    private static final Pattern VERSION = Pattern.compile(
            "(\\d{1,6})\\.(\\d{1,6})\\.(\\d{1,6})(?:-(alpha|beta|rc)\\.(\\d{1,6}))?");
    private static final long HOUR = 3600000L;
    final CameraActivity activity;
    private final SharedPreferences prefs;
    private final TextView row;
    private final String installed;
    static final int INSTALL_PERMISSION=103;
    final long installedCode;
    private UpdateApk available;
    private Thread transfer;
    private boolean busy, reportResult;
    private int percent;

    ReleaseUpdates(CameraActivity activity, View action, TextView row, TextView versionLabel) {
        this.activity=activity;this.row=row;
        prefs=activity.getSharedPreferences("r2ReleaseUpdates",0);
        try {
            PackageInfo own=activity.getPackageManager().getPackageInfo(activity.getPackageName(),0);
            installed=own.versionName;installedCode=own.getLongVersionCode();
        }catch(android.content.pm.PackageManager.NameNotFoundException e){throw new IllegalStateException(e);}
        versionLabel.setText("v"+installed);
        versionLabel.setContentDescription(activity.getString(R.string.installed_version,installed));
        try{
            UpdateApk cached=new UpdateApk(new JSONObject(prefs.getString("manifest","{}")));
            if(cached.newerThan(installed,installedCode))available=cached;
        }catch(Exception ignored){/* Older clients stored only the version name. */}
        if(prefs.getLong("ownerBuild",0)!=installedCode){
            File[] stale=UpdateApk.directory(activity).listFiles();
            if(stale!=null)for(File file:stale)file.delete();
            prefs.edit().putLong("ownerBuild",installedCode).remove("waitingPermission").remove("next").apply();
        }
        render();
        action.setOnClickListener(v->{
            if(transfer!=null)return;
            if(available!=null)offer();else check(true);
        });
    }
    static boolean validVersion(String version){return parts(version)!=null;}

    private static int[] parts(String version) {
        Matcher m=VERSION.matcher(version);
        if(!m.matches())return null;
        String channel=m.group(4);
        int rank=channel==null?3:channel.equals("rc")?2:channel.equals("beta")?1:0;
        return new int[]{Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3)),rank,m.group(5)==null?0:Integer.parseInt(m.group(5))};
    }

    static boolean newer(String candidate,String base) {
        int[] a=parts(candidate),b=parts(base);
        if(a==null || b==null)return false;
        for(int i=0;i<a.length;i++)if(a[i]!=b[i])return a[i]>b[i];
        return false;
    }

    static String apkUrl(String version) {
        if(parts(version)==null)throw new IllegalArgumentException("Invalid Android version");
        return BASE+"/releases/android-v"+version+"/LensLink-Android-"+version+".apk";
    }

    static String available(JSONObject manifest,String installed) throws IOException {
        UpdateApk target=new UpdateApk(manifest);
        return newer(target.version,installed)?target.version:"";
    }
    static String fetch(String installed) throws Exception {
        UpdateApk target=latest(installed);
        return newer(target.version,installed)?target.version:"";
    }
    static UpdateApk latest(String installed) throws Exception {
        HttpsURLConnection conn=(HttpsURLConnection)new URL(BASE+"/latest.json").openConnection();
        try {
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Cache-Control","no-cache");
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("User-Agent","LensLink-Android/"+installed);
            conn.setRequestProperty("Accept","application/json");
            if(conn.getResponseCode()!=200)throw new IOException("Update feed unavailable");
            try(InputStream stream=conn.getInputStream(); ByteArrayOutputStream body=new ByteArrayOutputStream()){
                byte[] chunk=new byte[8192];
                for(int n;(n=stream.read(chunk))!=-1;){
                    if(body.size()+n>1024*1024)throw new IOException("Response too large");
                    body.write(chunk,0,n);
                }
                return new UpdateApk(new JSONObject(body.toString(StandardCharsets.UTF_8.name())));
            }
        } finally { conn.disconnect(); }
    }

    void check(boolean manual) {
        if(transfer!=null)return;
        if(busy){reportResult|=manual;return;}
        long now=System.currentTimeMillis(), next=prefs.getLong("next",0);
        if(!manual && now<next && next-now<=24*HOUR)return;
        busy=true;reportResult=manual;render();
        new Thread(()->{
            UpdateApk result=null;
            try{result=latest(installed);}catch(Exception ignored){/* Keep cached verified metadata for retry. */}
            final UpdateApk found=result;
            activity.runOnUiThread(()->{
                if(activity.isFinishing() || activity.isDestroyed())return;
                SharedPreferences.Editor edit=prefs.edit();
                if(found!=null){
                    available=found.newerThan(installed,installedCode)?found:null;
                    edit.putString("manifest",found.manifest.toString());
                }
                edit.putLong("next",System.currentTimeMillis()+(found==null?HOUR:24*HOUR)).apply();
                busy=false;render();
                if(!home())return;
                if(found!=null && available!=null && activity.hasWindowFocus() &&
                        (reportResult || !found.sha.equals(prefs.getString("notified","")))){
                    prefs.edit().putString("notified",found.sha).apply();offer();
                }else if(reportResult && (found==null || available==null))
                    message(found==null?R.string.update_failed:R.string.update_current);
            });
        },"LensLink release check").start();
    }
    private boolean home(){return activity.visible && !activity.live && !activity.sharing && !activity.isFinishing() && !activity.isDestroyed();}
    private void message(int id){Toast.makeText(activity,id,Toast.LENGTH_LONG).show();}
    private void render(){
        if(transfer!=null)row.setText(activity.getString(R.string.update_progress,percent));
        else if(available!=null)row.setText(activity.getString(R.string.update_available,available.label()));
        else row.setText(busy?R.string.update_checking:R.string.update_check);
    }
    private void offer(){
        UpdateApk target=available;if(target==null || transfer!=null)return;
        new android.app.AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.update_available,target.label()).replace("  ›",""))
                .setMessage(R.string.update_prompt).setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.update_view,(dialog,which)->download(target)).show();
    }
    private void download(UpdateApk target){
        if(transfer!=null)return;
        percent=0;
        transfer=new Thread(()->{
            File ready=null;
            try{ready=target.prepare(activity,pct->activity.runOnUiThread(()->{
                if(transfer!=null && !activity.isDestroyed()){percent=pct;render();}
            }));}catch(Exception error){android.util.Log.w("LensLink","Update download or verification failed",error);}
            File apk=ready;
            activity.runOnUiThread(()->{
                transfer=null;
                if(activity.isFinishing() || activity.isDestroyed())return;
                render();
                if(!home())return;
                if(apk==null){
                    available=null;prefs.edit().remove("manifest").remove("next").apply();render();
                    message(R.string.update_download_failed);return;
                }
                requestInstall(target,apk);
            });
        },"LensLink APK download");
        render();transfer.start();
    }
    private void requestInstall(UpdateApk target,File apk){
        try{
            if(!activity.getPackageManager().canRequestPackageInstalls()){
                prefs.edit().putString("waitingPermission",target.sha).apply();
                Intent settings=new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.getPackageName()));
                activity.startActivityForResult(settings,INSTALL_PERMISSION);
                return;
            }
            Intent install=new Intent(Intent.ACTION_INSTALL_PACKAGE);
            install.setDataAndType(UpdateProvider.uri(activity,apk),UpdateProvider.MIME);
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(install);
        }catch(ActivityNotFoundException | SecurityException error){message(R.string.update_install_failed);}
    }
    void permissionReturned(){
        String expected=prefs.getString("waitingPermission","");
        prefs.edit().remove("waitingPermission").apply();
        if(available==null || !expected.equals(available.sha))return;
        if(activity.getPackageManager().canRequestPackageInstalls())download(available);
        else message(R.string.update_permission_needed);
    }
    void close(){if(transfer!=null)transfer.interrupt();}
}
