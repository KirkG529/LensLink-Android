package cam.lenslink.android;

import org.json.JSONArray;
import org.json.JSONObject;

final class UpdateCheck {
    private static JSONObject release(String version,boolean draft,String asset) throws Exception {
        String tag="android-v"+version;
        return new JSONObject().put("tag_name",tag).put("draft",draft).put("assets",new JSONArray().put(
                new JSONObject().put("name",asset).put("state","uploaded").put("browser_download_url",
                ReleaseUpdates.REPO+"/releases/download/"+tag+"/"+asset)));
    }
    static void run() throws Exception {
        JSONArray list=new JSONArray();
        list.put(release("0.1.0-alpha.9",false,"LensLink-Android-0.1.0-alpha.9.apk"));
        list.put(release("0.1.0-alpha.10",false,"LensLink-Android-0.1.0-alpha.10.apk"));
        list.put(release("9.0.0",true,"LensLink-Android-9.0.0.apk"));
        list.put(release("9.0.1",false,"Windows.exe"));
        if(!"0.1.0-alpha.10".equals(ReleaseUpdates.available(list,"0.1.0-alpha.2"))
                || !ReleaseUpdates.available(list,"0.1.0").isEmpty()
                || ReleaseUpdates.newer("1.0.0-alpha.1","1.0.0")
                || !ReleaseUpdates.newer("1.0.0","1.0.0-rc.3")
                || ReleaseUpdates.newer("hello","0.1.0"))throw new AssertionError("Android release selection");
    }
}
