import android.net.Uri;
import android.content.*;
import dev.haider.resona.MusicPicker;
import java.util.List;

public class PickerCheck {
    public static void main(String[] args) {
        MusicPicker picker = new MusicPicker();
        Intent request = picker.createIntent(new Context(), kotlin.Unit.INSTANCE);
        assert request.multiple && request.action.equals("android.intent.action.OPEN_DOCUMENT");
        Intent result = new Intent("");
        Uri a = new Uri("a"), b = new Uri("b"), c = new Uri("c");
        result.data = a;
        assert picker.parseResult(-1, result).getUris().equals(List.of(a));
        result.clips = new ClipData(new Uri[]{a,b,b,c});
        var batch = picker.parseResult(-1, result);
        assert batch.getUris().equals(List.of(a,b,c)) && batch.getCount() == 4 && batch.getFlags() == 1;
        result.data = null;
        assert picker.parseResult(-1, result).getUris().equals(List.of(a,b,c));
        assert picker.parseResult(0, result).getUris().isEmpty();
        assert picker.parseResult(-1, null).getUris().isEmpty();
        System.out.println("Passed AndroidX single, ClipData, mixed, duplicate and cancelled picker results");
    }
}
