package net.sourceforge.jaad.aac.tools;

import java.util.Arrays;

import net.sourceforge.jaad.aac.AACException;
import net.sourceforge.jaad.aac.SampleFrequency;
import net.sourceforge.jaad.aac.syntax.BitStream;
import net.sourceforge.jaad.aac.syntax.ICSInfo;
import net.sourceforge.jaad.aac.syntax.ICStream;


/**
 * Temporal Noise Shaping
 *
 * @author in-somnia
 */
public class TNS implements TNSTables {

    private static final int TNS_MAX_ORDER = 20;
    private static final int[] SHORT_BITS = {1, 4, 3}, LONG_BITS = {2, 6, 5};
    // bitstream
    private final int[] nFilt;
    private final int[][] length;
    private final int[][] order;
    private final boolean[][] direction;
    private final float[][][] coef;

    public TNS() {
        nFilt = new int[8];
        length = new int[8][4];
        direction = new boolean[8][4];
        order = new int[8][4];
        coef = new float[8][4][TNS_MAX_ORDER];
    }

    public void decode(BitStream in, ICSInfo info) throws AACException {
        int windowCount = info.getWindowCount();
        int[] bits = info.isEightShortFrame() ? SHORT_BITS : LONG_BITS;

        int w, i, filt, coefLen, coefRes, coefCompress, tmp;
        for (w = 0; w < windowCount; w++) {
            if ((nFilt[w] = in.readBits(bits[0])) != 0) {
                coefRes = in.readBit();

                for (filt = 0; filt < nFilt[w]; filt++) {
                    length[w][filt] = in.readBits(bits[1]);

                    if ((order[w][filt] = in.readBits(bits[2])) > 20)
                        throw new AACException("TNS filter out of range: " + order[w][filt]);
                    else if (order[w][filt] != 0) {
                        direction[w][filt] = in.readBool();
                        coefCompress = in.readBit();
                        coefLen = coefRes + 3 - coefCompress;
                        tmp = 2 * coefCompress + coefRes;

                        for (i = 0; i < order[w][filt]; i++) {
                            coef[w][filt][i] = TNS_TABLES[tmp][in.readBits(coefLen)];
                        }
                    }
                }
            }
        }
    }

    /** the highest band TNS is applied to, by sampling frequency index */
    private static final int[] MAX_BANDS_LONG = {31, 31, 34, 40, 42, 51, 46, 46, 42, 42, 42, 39, 39};
    private static final int[] MAX_BANDS_SHORT = {9, 9, 10, 14, 14, 14, 14, 14, 14, 14, 14, 14, 14};

    /**
     * @param decode false: the all-pole filter which decodes a spectrum,
     *               true: the inverse of it, for the spectrum predicted by LTP
     */
    public void process(ICStream ics, float[] spec, SampleFrequency sf, boolean decode) {
        ICSInfo info = ics.getInfo();
        int[] maxBands = info.isEightShortFrame() ? MAX_BANDS_SHORT : MAX_BANDS_LONG;
        int maxBand = Math.min(maxBands[Math.min(sf.getIndex(), maxBands.length - 1)], info.getMaxSFB());
        int[] offsets = info.getSWBOffsets();
        float[] lpc = new float[TNS_MAX_ORDER];
        float[] state = new float[TNS_MAX_ORDER];

        for (int w = 0; w < info.getWindowCount(); w++) {
            int bottom = info.getSWBCount();
            for (int filt = 0; filt < nFilt[w]; filt++) {
                int top = bottom;
                bottom = Math.max(top - length[w][filt], 0);
                int n = order[w][filt];
                int start = offsets[Math.min(bottom, maxBand)];
                int size = offsets[Math.min(top, maxBand)] - start;
                if (n == 0 || size <= 0) continue;

                // reflection coefficients to linear prediction coefficients
                for (int i = 0; i < n; i++) {
                    float r = -coef[w][filt][i];
                    for (int j = 0; j < (i + 1) / 2; j++) {
                        float front = lpc[j];
                        float back = lpc[i - 1 - j];
                        lpc[j] = front + r * back;
                        lpc[i - 1 - j] = back + r * front;
                    }
                    lpc[i] = r;
                }

                int inc = direction[w][filt] ? -1 : 1;
                int pos = w * 128 + (direction[w][filt] ? start + size - 1 : start);
                Arrays.fill(state, 0, n, 0);
                for (int m = 0; m < size; m++, pos += inc) {
                    float in = spec[pos];
                    float sum = 0;
                    for (int i = n - 1; i >= 0; i--) {
                        sum += lpc[i] * state[i];
                        if (i > 0) state[i] = state[i - 1];
                    }
                    spec[pos] = decode ? in + sum : in - sum;
                    state[0] = decode ? in : spec[pos];
                }
            }
        }
    }
}
