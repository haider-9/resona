package android.content;
import android.net.Uri;
public class Intent {
    public final String action;
    public boolean multiple;
    public Uri data;
    public ClipData clips;
    public Intent(String action) { this.action = action; }
    public Intent putExtra(String key, String[] types) { return this; }
    public Intent putExtra(String key, boolean enabled) {
        if (key.equals("android.intent.extra.ALLOW_MULTIPLE")) multiple = enabled;
        return this;
    }
    public Intent setType(String type) { return this; }
    public Uri getData() { return data; }
    public ClipData getClipData() { return clips; }
    public int getFlags() { return 1; }
}
