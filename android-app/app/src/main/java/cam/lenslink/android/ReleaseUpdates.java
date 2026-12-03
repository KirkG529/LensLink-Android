package cam.lenslink.android;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** Check the Android release channel on launch. Only a user tap opens GitHub. */
final class ReleaseUpdates {
    static final String REPO = "https://github.com/KirkG529/LensLink-Android";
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
        prefs=activity.getSharedPreferences("releaseUpdates",0);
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

    static String available(JSONArray releases,String installed) {
        String highest=installed;
        for(int i=0;i<releases.length();i++){
            JSONObject r=releases.optJSONObject(i);
            if(r==null || r.optBoolean("draft"))continue;
            String tag=r.optString("tag_name");
            if(!tag.startsWith("android-v"))continue;
            String version=tag.substring(9);
            if(!newer(version,highest))continue;
            JSONArray assets=r.optJSONArray("assets");
            if(assets==null)continue;
            String name="LensLink-Android-"+version+".apk";
            for(int k=0;k<assets.length();k++){
                JSONObject asset=assets.optJSONObject(k);
                if(asset!=null && name.equals(asset.optString("name")) && "uploaded".equals(asset.optString("state"))
                        && (REPO+"/releases/download/"+tag+"/"+name).equals(asset.optString("browser_download_url"))){
                    highest=version;
                    break;
                }
            }
        }
        return highest.equals(installed)?"":highest;
    }

    static String fetch(String installed) throws Exception {
        HttpsURLConnection conn=(HttpsURLConnection)new URL(
                "https://api.github.com/repos/KirkG529/LensLink-Android/releases?per_page=30").openConnection();
        try {
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("User-Agent","LensLink-Android/"+installed);
            conn.setRequestProperty("Accept","application/vnd.github+json");
            if(conn.getResponseCode()!=200)throw new IOException("Release API unavailable");
            try(InputStream stream=conn.getInputStream(); ByteArrayOutputStream body=new ByteArrayOutputStream()){
                byte[] chunk=new byte[8192];
                for(int n;(n=stream.read(chunk))!=-1;){
                    if(body.size()+n>1024*1024)throw new IOException("Response too large");
                    body.write(chunk,0,n);
                }
                return available(new JSONArray(body.toString(StandardCharsets.UTF_8.name())),installed);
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
        String page=REPO+"/releases/tag/android-v"+available;
        try{activity.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(page)));}
        catch(ActivityNotFoundException missing){Toast.makeText(activity,page,Toast.LENGTH_LONG).show();}
    }
}
