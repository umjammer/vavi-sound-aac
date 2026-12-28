package net.sourceforge.jaad.aac.tools;

import java.util.Arrays;

import net.sourceforge.jaad.aac.AACException;
import net.sourceforge.jaad.aac.Profile;
import net.sourceforge.jaad.aac.filterbank.FilterBank;
import net.sourceforge.jaad.aac.syntax.BitStream;
import net.sourceforge.jaad.aac.syntax.ICSInfo;
import net.sourceforge.jaad.aac.syntax.ICStream;


/**
 * Long-term prediction
 *
 * @author in-somnia
 */
public class LTPrediction {

    public static final int MAX_LTP_SFB = 40;

    private static final float[] CODEBOOK = {0.570829f, 0.696616f, 0.813004f, 0.911304f, 0.984900f, 1.067894f, 1.194601f, 1.369533f};

    private boolean isPresent = false;

    private final int frameLength;
    private final int[] states;
    private int coef, lag, lastBand;
    private boolean lagUpdate;
    private boolean[] shortUsed, shortLagPresent, longUsed;
    private int[] shortLag;

    public LTPrediction(int frameLength) {
        this.frameLength = frameLength;
        states = new int[4 * frameLength];
    }

    public boolean isPresent() {
        return isPresent;
    }

    public void decode(BitStream in, ICSInfo info, Profile profile) throws AACException {
        lag = 0;

        isPresent = in.readBool();
        if (!isPresent) {
            return;
        }

        if (profile.equals(Profile.AAC_LD)) {
            lagUpdate = in.readBool();
            if (lagUpdate) lag = in.readBits(10);
        } else lag = in.readBits(11);
        if (lag > (frameLength << 1)) throw new AACException("LTP lag too large: " + lag);
        coef = in.readBits(3);

        int windowCount = info.getWindowCount();

        if (info.isEightShortFrame()) {
            shortUsed = new boolean[windowCount];
            shortLagPresent = new boolean[windowCount];
            shortLag = new int[windowCount];
            for (int w = 0; w < windowCount; w++) {
                if ((shortUsed[w] = in.readBool())) {
                    shortLagPresent[w] = in.readBool();
                    if (shortLagPresent[w]) shortLag[w] = in.readBits(4);
                }
            }
        } else {
            lastBand = Math.min(info.getMaxSFB(), MAX_LTP_SFB);
            longUsed = new boolean[lastBand];
            for (int i = 0; i < lastBand; i++) {
                longUsed[i] = in.readBool();
            }
        }
    }

    public void process(ICStream ics, FilterBank filterBank) {
        if (!isPresent) return;

        float[] data = ics.getInvQuantData();

        ICSInfo info = ics.getInfo();

        if (!info.isEightShortFrame()) {
            int samples = frameLength << 1;
            float[] in = new float[2048];
            float[] out = new float[2048];

            for (int i = 0; i < samples; i++) {
                in[i] = states[samples + i - lag] * CODEBOOK[coef];
            }

            filterBank.processLTP(info.getWindowSequence(), info.getWindowShape(ICSInfo.CURRENT), info.getWindowShape(ICSInfo.PREVIOUS), in, out);

            ics.processTNS(out);

            int[] swbOffsets = info.getSWBOffsets();
            int swbOffsetMax = info.getSWBOffsetMax();
            int low, high, bin;
            for (int sfb = 0; sfb < lastBand; sfb++) {
                if (longUsed[sfb]) {
                    low = swbOffsets[sfb];
                    high = Math.min(swbOffsets[sfb + 1], swbOffsetMax);

                    for (bin = low; bin < high; bin++) {
                        data[bin] += out[bin];
                    }
                }
            }
        }
    }

    public void updateState(float[] time, float[] overlap, Profile profile) {
        int i;
        if (profile.equals(Profile.AAC_LD)) {
            for (i = 0; i < frameLength; i++) {
                states[i] = states[i + frameLength];
                states[frameLength + i] = states[i + (frameLength * 2)];
                states[(frameLength * 2) + i] = Math.round(time[i]);
                states[(frameLength * 3) + i] = Math.round(overlap[i]);
            }
        } else {
            for (i = 0; i < frameLength; i++) {
                states[i] = states[i + frameLength];
                states[frameLength + i] = Math.round(time[i]);
                states[(frameLength * 2) + i] = Math.round(overlap[i]);
            }
        }
        isPresent = false;
    }

    public static boolean isLTPProfile(Profile profile) {
        return profile.equals(Profile.AAC_LTP) || profile.equals(Profile.ER_AAC_LTP) || profile.equals(Profile.AAC_LD);
    }

    public void copy(LTPrediction ltp) {
        System.arraycopy(ltp.states, 0, states, 0, states.length);
        coef = ltp.coef;
        lag = ltp.lag;
        lastBand = ltp.lastBand;
        lagUpdate = ltp.lagUpdate;
        shortUsed = Arrays.copyOf(ltp.shortUsed, ltp.shortUsed.length);
        shortLagPresent = Arrays.copyOf(ltp.shortLagPresent, ltp.shortLagPresent.length);
        shortLag = Arrays.copyOf(ltp.shortLag, ltp.shortLag.length);
        longUsed = Arrays.copyOf(ltp.longUsed, ltp.longUsed.length);
    }
}
