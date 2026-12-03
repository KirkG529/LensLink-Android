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
        manifest.put("build",4);
        apk.put("url",ReleaseUpdates.apkUrl(version).replace("/LensLink-Android-","/build.4/LensLink-Android-"));
        apk.put("size",3).put("sha256","ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        UpdateApk target=new UpdateApk(manifest);
        if(!target.newerThan(version,3) || target.newerThan(version,4) || target.newerThan(version,5))
            throw new AssertionError("Same-version build ordering");
        byte[] good={97,98,99},bad={97,98,100},longer={97,98,99,100};
        if(!target.copyVerified(new java.io.ByteArrayInputStream(good),null,pct->{})
                || target.copyVerified(new java.io.ByteArrayInputStream(bad),null,pct->{})
                || target.copyVerified(new java.io.ByteArrayInputStream(longer),null,pct->{}))
            throw new AssertionError("APK content verification");
        apk.put("url","https://example.org/another.apk");
        try{ReleaseUpdates.available(manifest,"0.1.0-alpha.1");}
        catch(IOException expected){return;}
        throw new AssertionError("Unexpected APK URL accepted");
    }
}
