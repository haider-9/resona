package android.content;
import android.net.Uri;
public record ClipData(Uri[] items) {
    public record Item(Uri getUri) {}
    public int getItemCount() { return items.length; }
    public Item getItemAt(int i) { return new Item(items[i]); }
}
