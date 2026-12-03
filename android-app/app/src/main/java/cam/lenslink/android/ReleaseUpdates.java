package cam.lenslink.android;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.TextView;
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

/** Check the Android release channel on launch. A user tap opens the versioned APK on the R2 download domain. */
final class ReleaseUpdates {
    static final String BASE = "https://data.cldproxy.uno/lenslink/android";
    private static final Pattern VERSION = Pattern.compile(
            "(\\d{1,6})\\.(\\d{1,6})\\.(\\d{1,6})(?:-(alpha|beta|rc)\\.(\\d{1,6}))?");
    private static final long HOUR = 3600000L;
    final CameraActivity activity;
    private final SharedPreferences prefs;
    private final TextView row;
    private final String installed;
    private String available;
    private boolean busy, reportResult;

    ReleaseUpdates(CameraActivity activity, TextView row) {
        this.activity=activity;
        this.row=row;
        prefs=activity.getSharedPreferences("r2ReleaseUpdates",0);
        try {
            installed=activity.getPackageManager().getPackageInfo(activity.getPackageName(),0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) { throw new IllegalStateException(e); }
        available=prefs.getString("available","");
        render();
        row.setOnClickListener(v->{ if(newer(available,installed))open();else check(true); });
    }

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
        String version=manifest.optString("version");
        JSONObject apk=manifest.optJSONObject("apk");
        if(manifest.optInt("schema")!=1 || parts(version)==null || apk==null
                || !apkUrl(version).equals(apk.optString("url"))
                || !("LensLink-Android-"+version+".apk").equals(apk.optString("name"))
                || apk.optLong("size")<=0 || !apk.optString("sha256").matches("[0-9a-f]{64}"))
            throw new IOException("Invalid Android update manifest");
        return newer(version,installed)?version:"";
    }

    static String fetch(String installed) throws Exception {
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
                return available(new JSONObject(body.toString(StandardCharsets.UTF_8.name())),installed);
            }
        } finally { conn.disconnect(); }
    }

    void check(boolean manual) {
        if(busy){reportResult|=manual;return;}
        long now=System.currentTimeMillis(), next=prefs.getLong("next",0);
        if(!manual && now<next && next-now<=24*HOUR)return;
        busy=true;reportResult=manual;render();
        new Thread(()->{
            String result=null;
            try{result=fetch(installed);}catch(Exception unavailable){/* Retry on next launch or manual check. */}
            final String found=result;
            activity.runOnUiThread(()->{
                if(activity.isFinishing() || activity.isDestroyed())return;
                SharedPreferences.Editor edit=prefs.edit();
                if(found!=null){available=found;edit.putString("available",found);}
                edit.putLong("next",System.currentTimeMillis()+(found==null?HOUR:24*HOUR)).apply();
                busy=false;render();
                if(found!=null && newer(found,installed) && activity.visible && !activity.live && !activity.sharing
                        && activity.hasWindowFocus() && (reportResult || !found.equals(prefs.getString("notified","")))){
                    prefs.edit().putString("notified",found).apply();
                    new android.app.AlertDialog.Builder(activity)
                            .setTitle(activity.getString(R.string.update_available,found).replace("  ›",""))
                            .setMessage(R.string.update_prompt).setNegativeButton(android.R.string.cancel,null)
                            .setPositiveButton(R.string.update_view,(dialog,which)->open()).show();
                }
                if(reportResult && activity.visible && !activity.live && (found==null || found.isEmpty()))
                    Toast.makeText(activity,found==null?R.string.update_failed:R.string.update_current,Toast.LENGTH_SHORT).show();
            });
        },"LensLink release check").start();
    }

    private void render() {
        row.setText(newer(available,installed)?activity.getString(R.string.update_available,available):
                activity.getString(busy?R.string.update_checking:R.string.update_check));
    }

    private void open() {
        String page=apkUrl(available);
        try{activity.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(page)));}
        catch(ActivityNotFoundException missing){Toast.makeText(activity,page,Toast.LENGTH_LONG).show();}
    }
}
