import dev.haider.resona.CoverTag;
import java.io.*;
import java.nio.file.*;
import java.util.Arrays;

// Exercise unknown frames, non-front pictures, padding and a trailing ID3v1 tag.
class FrameCheck {
    private static void assertTrue(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static int tagEnd(byte[] mp3) {
        int size = 0;
        for (int i=6; i<10; i++) size = size*128 + mp3[i];
        return size+10;
    }

    public static void main(String[] args) throws IOException {
        File input = new File("tagged.mp3");
        File output = new File("changed.mp3");
        byte[] cover = Files.readAllBytes(Path.of("blue.jpg"));
        byte[] mp3 = Files.readAllBytes(Path.of("first.mp3"));
        int end = tagEnd(mp3);
        mp3[32] = 4; // The previous front cover is now a back cover.
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.write(mp3, 0, end);
        data.write(new byte[]{'X','T','S','T',0,0,0,3,0,0,1,2,3});
        data.write(new byte[48]);
        int newEnd = data.size();
        data.write(mp3, end, mp3.length-end);
        data.write(new byte[]{'T','A','G'});
        data.write(new byte[125]);
        byte[] original = data.toByteArray();
        for (int i=0; i<4; i++) original[9-i] = (byte)(((newEnd-10) >> (7*i)) & 127);
        Files.write(input.toPath(), original);
        byte[] red = Files.readAllBytes(Path.of("red.jpg"));
        CoverTag.replace(input, output, red);
        byte[] changed = Files.readAllBytes(output.toPath());
        assertTrue(changed[32] == 3);
        assertTrue(Arrays.equals(Arrays.copyOfRange(original, 10, newEnd-48),
            Arrays.copyOfRange(changed, 10+24+red.length, tagEnd(changed))));
        assertTrue(Arrays.equals(Arrays.copyOfRange(original, newEnd, original.length),
            Arrays.copyOfRange(changed, tagEnd(changed), changed.length)));
        for (int offset : new int[]{3, 5, 14, 19, newEnd-1}) {
            byte[] bad = original.clone();
            bad[offset] = (byte)0xff;
            Files.write(input.toPath(), bad);
            try {
                CoverTag.replace(input, output, cover);
                throw new AssertionError("Accepted bad byte at " + offset);
            } catch (IOException expected) {
                assertTrue(Arrays.equals(Files.readAllBytes(input.toPath()), bad));
            }
        }
        System.out.println("Passed back cover, unknown frame, padding, trailing tag and corruption tests");
    }
}
