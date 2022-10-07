import org.apache.commons.io.IOUtils;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public class JSONParsing {
    private JSONObject obj;

    public JSONParsing(String filename) {
        File f = new File(filename);
        if (f.exists()) {
            InputStream is;
            try {
                is = new FileInputStream(f);
                String jsonTxt = IOUtils.toString(is, StandardCharsets.UTF_8);
                obj = new JSONObject(jsonTxt);
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    public JSONObject getObj() {
        return obj;
    }

}