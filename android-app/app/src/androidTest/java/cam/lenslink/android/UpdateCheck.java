package cam.lenslink.android;

import org.json.JSONObject;
import java.io.IOException;

final class UpdateCheck {
    static void run() throws Exception {
        String version="0.1.0-alpha.10";
        JSONObject apk=new JSONObject().put("name","LensLink-Android-"+version+".apk")
                .put("url",ReleaseUpdates.apkUrl(version)).put("size",1234)
                .put("sha256","0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        JSONObject manifest=new JSONObject().put("schema",1).put("version",version).put("apk",apk);
        if(!version.equals(ReleaseUpdates.available(manifest,"0.1.0-alpha.9"))
                || !ReleaseUpdates.available(manifest,version).isEmpty()
                || !ReleaseUpdates.available(manifest,"0.1.0").isEmpty()
                || !ReleaseUpdates.newer("1.0.0","1.0.0-rc.3"))
            throw new AssertionError("Android release ordering");
        apk.put("url","https://example.org/another.apk");
        try{ReleaseUpdates.available(manifest,"0.1.0-alpha.1");}
        catch(IOException expected){return;}
        throw new AssertionError("Unexpected APK URL accepted");
    }
}
