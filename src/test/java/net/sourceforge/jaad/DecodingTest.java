package net.sourceforge.jaad;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import net.sourceforge.jaad.aac.Decoder;
import net.sourceforge.jaad.mp4.MP4Container;
import net.sourceforge.jaad.mp4.MP4Input;
import net.sourceforge.jaad.mp4.api.Track;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;


/**
 * Checks decoded samples, nothing is played.
 */
class DecodingTest {

    static final Path dir = Path.of("src/test/resources");

    static byte[] decode(MP4Input in) throws IOException {
        Track track = new MP4Container(in).getMovie().getTracks().get(0);
        Decoder decoder = Decoder.create(track.getDecoderSpecificInfo().getData());
        SampleBuffer buffer = new SampleBuffer();
        buffer.setBigEndian(false);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (track.hasMoreFrames()) {
            decoder.decodeFrame(track.readNextFrame().getData(), buffer);
            out.write(buffer.getData());
        }
        return out.toByteArray();
    }

    /** @return all undecoded frames, those are always same unlike the decoded which have random noise */
    static byte[][] frames(MP4Input in) throws IOException {
        Track track = new MP4Container(in).getMovie().getTracks().get(0);
        List<byte[]> frames = new ArrayList<>();
        while (track.hasMoreFrames()) {
            frames.add(track.readNextFrame().getData());
        }
        return frames.toArray(byte[][]::new);
    }

    static byte[][] frames(byte[] data) throws IOException {
        return frames(MP4Input.open(new ByteArrayInputStream(data)));
    }

    static byte[] decode(String name) throws IOException {
        return decode(MP4Input.open(new ByteArrayInputStream(Files.readAllBytes(dir.resolve(name)))));
    }

    /** @param channel 0: left, 1: right */
    static double[] channel(byte[] pcm, int channel) {
        ShortBuffer samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        double[] result = new double[samples.remaining() / 2];
        Arrays.setAll(result, i -> samples.get(i * 2 + channel));
        return result;
    }

    // fragmented.m4a is test.m4a remuxed by "ffmpeg -c copy -movflags frag_keyframe+empty_moov+default_base_moof"

    @Test
    @DisplayName("fragmented mp4, input stream")
    void fragmented() throws Exception {
        byte[][] expected = frames(Files.readAllBytes(dir.resolve("test.m4a")));
        assertTrue(expected.length > 0);
        assertArrayEquals(expected, frames(Files.readAllBytes(dir.resolve("fragmented.m4a"))));
    }

    @Test
    @DisplayName("fragmented mp4, random access")
    void fragmentedRandomAccess() throws Exception {
        try (RandomAccessFile file = new RandomAccessFile(dir.resolve("fragmented.m4a").toFile(), "r")) {
            assertArrayEquals(frames(Files.readAllBytes(dir.resolve("test.m4a"))), frames(MP4Input.open(file)));
        }
    }

    @Test
    @DisplayName("fragmented mp4 cut between fragments ends normally")
    void fragmentedTruncated() throws Exception {
        byte[] data = Files.readAllBytes(dir.resolve("fragmented.m4a"));
        int moof = 0;
        for (int i = 4, n = 0; n < 3; i++) {
            if (data[i] == 'm' && data[i + 1] == 'o' && data[i + 2] == 'o' && data[i + 3] == 'f') {
                moof = i - 4;
                n++;
            }
        }
        byte[][] frames = frames(Arrays.copyOf(data, moof));
        assertTrue(frames.length > 0);
        byte[][] all = frames(Files.readAllBytes(dir.resolve("test.m4a")));
        assertArrayEquals(Arrays.copyOf(all, frames.length), frames);
    }

    /** tns.m4a is this signal encoded by "afconvert -d aac -b 96000" */
    static double original(int i) {
        int t = i % 11025;
        return (int) (14000 * Math.exp(-t / 200.) * Math.sin(2 * Math.PI * 3000 * t / 44100) +
                2000 * Math.sin(2 * Math.PI * 440 * i / 44100));
    }

    @Test
    @DisplayName("temporal noise shaping")
    void tns() throws Exception {
        double[] decoded = channel(decode("tns.m4a"), 0);
        double signal = 0;
        double noise = 0;
        for (int i = 0; i < 44100 * 2; i++) {
            double x = original(i);
            double d = decoded[i + 2112] - x; // encoder delay
            signal += x * x;
            noise += d * d;
        }
        // afconvert and ffmpeg are 23.44 dB, without tns 18.95 dB
        double snr = 10 * Math.log10(signal / noise);
        assertTrue(snr > 23, "SNR: " + snr + " dB");
    }

    /** test.m4a uses noise bands, a frame became silent when the noise generator got stuck */
    @Test
    @DisplayName("perceptual noise substitution doesn't make gaps")
    void pns() throws Exception {
        byte[] pcm = decode("test.m4a");
        for (int channel = 0; channel < 2; channel++) {
            int silent = 0;
            double[] samples = channel(pcm, channel);
            for (int i = 0; i < samples.length; i++) {
                silent = samples[i] == 0 ? silent + 1 : 0;
                assertTrue(silent < 256, "silence in channel " + channel + " at " + i);
            }
        }
    }
}
