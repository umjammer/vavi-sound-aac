package net.sourceforge.jaad;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import net.sourceforge.jaad.aac.Decoder;
import net.sourceforge.jaad.aac.DecoderConfig;
import net.sourceforge.jaad.aac.Profile;
import net.sourceforge.jaad.aac.syntax.BitStream;
import net.sourceforge.jaad.aac.syntax.ICSInfo;
import net.sourceforge.jaad.aac.syntax.PCE;
import net.sourceforge.jaad.aac.tools.ICPrediction;
import net.sourceforge.jaad.aac.tools.LTPrediction;
import net.sourceforge.jaad.mp4.MP4Input;
import net.sourceforge.jaad.mp4.api.MetaData;
import net.sourceforge.jaad.mp4.boxes.Box;
import net.sourceforge.jaad.mp4.boxes.BoxFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;


/**
 * Unit tests for bugfixes cherry-picked from upstream JAADec forks.
 */
class ForkFixesTest {

    @Test
    @DisplayName("ICPrediction.even rounds half-way ties to even on bit 16")
    void icPredictionEvenRounding() throws Exception {
        Method even = ICPrediction.class.getDeclaredMethod("even", float.class);
        even.setAccessible(true);

        // tie with even bit 16 (0): should round down to 0x3F800000
        float evenTie = Float.intBitsToFloat(0x3F808000);
        assertEquals(0x3F800000, Float.floatToIntBits((float) even.invoke(null, evenTie)));

        // tie with odd bit 16 (1): should round up to 0x3F820000
        float oddTie = Float.intBitsToFloat(0x3F818000);
        assertEquals(0x3F820000, Float.floatToIntBits((float) even.invoke(null, oddTie)));

        // above tie with even bit 16 (0): should round up to 0x3F810000
        float aboveTie = Float.intBitsToFloat(0x3F808001);
        assertEquals(0x3F810000, Float.floatToIntBits((float) even.invoke(null, aboveTie)));
    }

    @Test
    @DisplayName("PCE decodes 2-bit object_type with +1 offset per ISO 14496-3")
    void pceProfileOffset() {
        Profile[] expected = {
            Profile.AAC_MAIN,
            Profile.AAC_LC,
            Profile.AAC_SSR,
            Profile.AAC_LTP
        };
        for (int objType = 0; objType < 4; objType++) {
            // 4 bits tag (0) | 2 bits object_type | 4 bits sf index (4 = 44100Hz) | zeros for counts, flags & comment
            int byte0 = (objType << 2) | (4 >> 2);
            int byte1 = (4 & 0x3) << 6;
            BitStream bs = BitStream.open(new byte[] {(byte) byte0, (byte) byte1, 0, 0, 0, 0, 0, 0});
            PCE pce = PCE.read(bs);
            assertEquals(expected[objType], pce.getProfile());
        }
    }

    @Test
    @DisplayName("LTPrediction reads isPresent bit and resets on updateState")
    void ltpPredictionIsPresent() {
        assertTrue(Profile.AAC_LTP.isDecodingSupported());
        assertTrue(Profile.ER_AAC_LTP.isDecodingSupported());

        // AudioSpecificConfig: objectType=4 (AAC_LTP), sfIndex=4 (44100Hz), channelConfig=1
        DecoderConfig config = Decoder.create(new byte[] {0x22, 0x08}).getConfig();
        ICSInfo info = new ICSInfo(config);
        LTPrediction ltp = new LTPrediction(config.getFrameLength());

        // ltp_data_present = 0 -> consumes 1 bit, isPresent stays false
        BitStream absent = BitStream.open(new byte[] {0x00});
        ltp.decode(absent, info, Profile.AAC_LTP);
        assertFalse(ltp.isPresent());
        assertEquals(1, absent.getPosition());

        // ltp_data_present = 1, lag = 0 (11 bits), coef = 0 (3 bits), longUsed (0 bits since maxSFB=0)
        BitStream present = BitStream.open(new byte[] {(byte) 0x80, 0x00, 0x00});
        ltp.decode(present, info, Profile.AAC_LTP);
        assertTrue(ltp.isPresent());

        // updateState clears isPresent
        float[] zeros = new float[config.getFrameLength()];
        ltp.updateState(zeros, zeros, Profile.AAC_LTP);
        assertFalse(ltp.isPresent());
    }

    @Test
    @DisplayName("MetaData parses iTunes trkn box without signed-byte overflow (>127)")
    void metaDataTrackNumberUnsigned() throws Exception {
        // meta (FullBox: 8 header + 4 version/flags = 12)
        //   ilst (8 header)
        //     trkn (8 header)
        //       data (8 header + 4 version/flags + 4 reserved + 8 payload = 24)
        //         payload: 0x00, 0x00, 0x00, 0x96 (150), 0x01, 0x2C (300), 0x00, 0x00
        byte[] boxBytes = {
            0, 0, 0, 52, 'm', 'e', 't', 'a', 0, 0, 0, 0,
            0, 0, 0, 40, 'i', 'l', 's', 't',
            0, 0, 0, 32, 't', 'r', 'k', 'n',
            0, 0, 0, 24, 'd', 'a', 't', 'a', 0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 0, (byte) 150, 1, 44, 0, 0
        };
        Box meta = BoxFactory.parseBox(null, MP4Input.open(new ByteArrayInputStream(boxBytes)));

        Constructor<MetaData> ctor = MetaData.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        MetaData md = ctor.newInstance();

        Method parse = MetaData.class.getDeclaredMethod("parse", Box.class, Box.class);
        parse.setAccessible(true);
        parse.invoke(md, null, meta);

        assertEquals(150, md.get(MetaData.Field.TRACK_NUMBER));
        assertEquals(300, md.get(MetaData.Field.TOTAL_TRACKS));
    }
}
