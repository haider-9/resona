import dev.haider.resona.CoverTag;
import java.io.*;
import java.nio.file.Files;
import java.util.Arrays;

class TagCheck {
    public static void main(String[] args) throws Exception {
        File src = new File(args[0]), dst = new File(args[1]);
        byte[] before = Files.readAllBytes(src.toPath());
        try {
            CoverTag.replace(src, dst, Files.readAllBytes(new File(args[2]).toPath()));
            if (args.length == 4) throw new AssertionError("Accepted unsafe input");
        } catch (IOException e) {
            if (args.length < 4) throw e;
        }
        if (!Arrays.equals(before, Files.readAllBytes(src.toPath())))
            throw new AssertionError("Original changed");
    }
}
