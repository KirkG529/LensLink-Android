package cam.lenslink.android;

import org.json.JSONException;
import org.json.JSONObject;

final class Json {
    static JSONObject object(Object... entries) {
        JSONObject result = new JSONObject();
        try {
            for (int i = 0; i < entries.length; i += 2)
                result.put((String)entries[i], entries[i + 1]);
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        return result;
    }
}
