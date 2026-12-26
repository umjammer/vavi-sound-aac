package net.sourceforge.jaad.mp4.api;

import java.io.EOFException;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.lang.System.Logger.Level;
import java.lang.System.Logger;

import net.sourceforge.jaad.mp4.MP4Input;
import net.sourceforge.jaad.mp4.boxes.Box;
import net.sourceforge.jaad.mp4.boxes.BoxTypes;
import net.sourceforge.jaad.mp4.boxes.impl.ChunkOffsetBox;
import net.sourceforge.jaad.mp4.boxes.impl.DataEntryUrlBox;
import net.sourceforge.jaad.mp4.boxes.impl.DataReferenceBox;
import net.sourceforge.jaad.mp4.boxes.impl.DecodingTimeToSampleBox;
import net.sourceforge.jaad.mp4.boxes.impl.ESDBox;
import net.sourceforge.jaad.mp4.boxes.impl.MediaHeaderBox;
import net.sourceforge.jaad.mp4.boxes.impl.SampleSizeBox;
import net.sourceforge.jaad.mp4.boxes.impl.SampleToChunkBox;
import net.sourceforge.jaad.mp4.boxes.impl.TrackHeaderBox;
import net.sourceforge.jaad.mp4.od.DecoderSpecificInfo;
import net.sourceforge.jaad.mp4.od.Descriptor;

import static java.lang.System.getLogger;


/**
 * This class represents a track in a movie.
 * <p>
 * Each track contains either a decoder specific info as a byte array or a
 * <code>DecoderInfo</code> object that contains necessary information for the
 * decoder.
 *
 * TODO: expand javadoc; use generics for subclasses?
 *
 * @author in-somnia
 */
public abstract class Track {

    private static final Logger logger = getLogger(Track.class.getName());

    public interface Codec {
        // TODO: currently only marker interface
    }

    private final MP4Input in;
    protected final TrackHeaderBox tkhd;
    private final MediaHeaderBox mdhd;
    private final boolean inFile;
    private final List<Frame> frames;
    private URL location;
    private int currentFrame;
    /** set when frames might be added later by movie fragments */
    private Movie movie;
    /** end of the last frame, in time scale */
    private long duration;
    // info structures
    protected DecoderSpecificInfo decoderSpecificInfo;
    protected DecoderInfo decoderInfo;
    protected Protection protection;

    Track(Box trak, MP4Input in) {
        this.in = in;

        tkhd = (TrackHeaderBox) trak.getChild(BoxTypes.TRACK_HEADER_BOX);

        Box mdia = trak.getChild(BoxTypes.MEDIA_BOX);
        mdhd = (MediaHeaderBox) mdia.getChild(BoxTypes.MEDIA_HEADER_BOX);
        Box minf = mdia.getChild(BoxTypes.MEDIA_INFORMATION_BOX);

        Box dinf = minf.getChild(BoxTypes.DATA_INFORMATION_BOX);
        DataReferenceBox dref = (DataReferenceBox) dinf.getChild(BoxTypes.DATA_REFERENCE_BOX);
        // TODO support URNs
        if (dref.hasChild(BoxTypes.DATA_ENTRY_URL_BOX)) {
            DataEntryUrlBox url = (DataEntryUrlBox) dref.getChild(BoxTypes.DATA_ENTRY_URL_BOX);
            inFile = url.isInFile();
            if (!inFile) {
                try {
                    location = new URL(url.getLocation());
                } catch (MalformedURLException e) {
                    logger.log(Level.WARNING, "Parsing URL-Box failed: {0}, url: {1}", e.toString(), url.getLocation());
                    location = null;
                }
            }
//        } else if (dref.containsChild(BoxTypes.DATA_ENTRY_URN_BOX)) {
//            DataEntryUrnBox urn = (DataEntryUrnBox) dref.getChild(BoxTypes.DATA_ENTRY_URN_BOX);
//            inFile = urn.isInFile();
//            location = urn.getLocation();
        }
        else {
            inFile = true;
            location = null;
        }

        // sample table
        frames = new ArrayList<>();
        Box stbl = minf.getChild(BoxTypes.SAMPLE_TABLE_BOX);
        if (stbl.hasChildren()) {
            parseSampleTable(stbl);
        }
        currentFrame = 0;
    }

    private void parseSampleTable(Box stbl) {
        double timeScale = mdhd.getTimeScale();
        Type type = getType();

        // sample sizes
        long[] sampleSizes = ((SampleSizeBox) stbl.getChild(BoxTypes.SAMPLE_SIZE_BOX)).getSampleSizes();

        // chunk offsets
        ChunkOffsetBox stco;
        if (stbl.hasChild(BoxTypes.CHUNK_OFFSET_BOX)) stco = (ChunkOffsetBox) stbl.getChild(BoxTypes.CHUNK_OFFSET_BOX);
        else stco = (ChunkOffsetBox) stbl.getChild(BoxTypes.CHUNK_LARGE_OFFSET_BOX);
        long[] chunkOffsets = stco.getChunks();

        // samples to chunks
        SampleToChunkBox stsc = ((SampleToChunkBox) stbl.getChild(BoxTypes.SAMPLE_TO_CHUNK_BOX));
        long[] firstChunks = stsc.getFirstChunks();
        long[] samplesPerChunk = stsc.getSamplesPerChunk();

        // sample durations/timestamps
        DecodingTimeToSampleBox stts = (DecodingTimeToSampleBox) stbl.getChild(BoxTypes.DECODING_TIME_TO_SAMPLE_BOX);
        long[] sampleCounts = stts.getSampleCounts();
        long[] sampleDeltas = stts.getSampleDeltas();
        long[] timeOffsets = new long[sampleSizes.length];
        long tmp = 0;
        int off = 0;
        for (int i = 0; i < sampleCounts.length; i++) {
            for (int j = 0; j < sampleCounts[i]; j++) {
                timeOffsets[off + j] = tmp;
                tmp += sampleDeltas[i];
            }
            off = (int) (off + sampleCounts[i]);
        }

        duration = tmp;

        // create samples
        int current = 0;
        int lastChunk;
        double timeStamp;
        long offset = 0;
        // iterate over all chunk groups
        for (int i = 0; i < firstChunks.length; i++) {
            if (i < firstChunks.length - 1) lastChunk = (int) firstChunks[i + 1] - 1;
            else lastChunk = chunkOffsets.length;

            // iterate over all chunks in current group
            for (int j = (int) firstChunks[i] - 1; j < lastChunk; j++) {
                offset = chunkOffsets[j];

                // iterate over all samples in current chunk
                for (int k = 0; k < samplesPerChunk[i]; k++) {
                    // create samples
                    timeStamp = ((double) timeOffsets[current]) / timeScale;
                    frames.add(new Frame(type, offset, sampleSizes[current], timeStamp));
                    offset += sampleSizes[current];
                    current++;
                }
            }
        }

        // frames need not to be time-ordered: sort by timestamp
        // TODO: is it possible to add them to the specific position?
        Collections.sort(frames);
    }

    void setMovie(Movie movie) {
        this.movie = movie;
    }

    int getTrackID() {
        return tkhd.getTrackID();
    }

    /** adds a frame of a movie fragment */
    void addFrame(long offset, long size, long duration) {
        frames.add(new Frame(getType(), offset, size, (double) this.duration / mdhd.getTimeScale()));
        this.duration += duration;
    }

    // TODO: implement other entry descriptors
    protected void findDecoderSpecificInfo(ESDBox esds) {
        Descriptor ed = esds.getEntryDescriptor();
        List<Descriptor> children = ed.getChildren();
        List<Descriptor> children2;

        for (Descriptor e : children) {
            children2 = e.getChildren();
            for (Descriptor e2 : children2) {
                switch (e2.getType()) {
                case Descriptor.TYPE_DECODER_SPECIFIC_INFO:
                    decoderSpecificInfo = (DecoderSpecificInfo) e2;
                    break;
                }
            }
        }
    }

    protected static <T> void parseSampleEntry(Box sampleEntry, Class<T> clazz) {
        T type;
        try {
            type = clazz.getDeclaredConstructor().newInstance();
            if (sampleEntry.getClass().isInstance(type)) {
                System.out.println("true");
            }
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException | NoSuchMethodException ex) {
            logger.log(Level.ERROR, ex.getMessage(), ex);
        }
    }

    public abstract Type getType();

    public abstract Codec getCodec();

    // tkhd

    /**
     * Returns true if the track is enabled. A disabled track is treated as if
     * it were not present.
     *
     * @return true if the track is enabled
     */
    public boolean isEnabled() {
        return tkhd.isTrackEnabled();
    }

    /**
     * Returns true if the track is used in the presentation.
     *
     * @return true if the track is used
     */
    public boolean isUsed() {
        return tkhd.isTrackInMovie();
    }

    /**
     * Returns true if the track is used in previews.
     *
     * @return true if the track is used in previews
     */
    public boolean isUsedForPreview() {
        return tkhd.isTrackInPreview();
    }

    /**
     * Returns the time this track was created.
     *
     * @return the creation time
     */
    public Date getCreationTime() {
        return Utils.getDate(tkhd.getCreationTime());
    }

    /**
     * Returns the last time this track was modified.
     *
     * @return the modification time
     */
    public Date getModificationTime() {
        return Utils.getDate(tkhd.getModificationTime());
    }

    // mdhd

    /**
     * Returns the language for this media.
     *
     * @return the language
     */
    public Locale getLanguage() {
        return new Locale(mdhd.getLanguage());
    }

    /**
     * Returns true if the data for this track is present in this file (stream).
     * If not, <code>getLocation()</code> returns the URL where the data can be
     * found.
     *
     * @return true if the data is in this file (stream), false otherwise
     */
    public boolean isInFile() {
        return inFile;
    }

    /**
     * If the data for this track is not present in this file (if
     * <code>isInFile</code> returns false), this method returns the data's
     * location. Else null is returned.
     *
     * @return the data's location or null if the data is in this file
     */
    public URL getLocation() {
        return location;
    }

    // info structures

    /**
     * Returns the decoder specific info, if present. It contains configuration
     * data for the decoder. If the decoder specific info is not present, the
     * track contains a <code>DecoderInfo</code>.
     *
     * @return the decoder specific info
     * @see #getDecoderInfo()
     */
    public DecoderSpecificInfo getDecoderSpecificInfo() {
        return decoderSpecificInfo;
    }

    /**
     * Returns the <code>DecoderInfo</code>, if present. It contains
     * configuration information for the decoder. If the structure is not
     * present, the track contains a decoder specific info.
     *
     * @return the codec specific structure
     * @see #getDecoderSpecificInfo()
     */
    public DecoderInfo getDecoderInfo() {
        return decoderInfo;
    }

    /**
     * Returns the <code>ProtectionInformation</code> object that contains
     * details about the DRM system used. If no protection is present this
     * method returns null.
     *
     * @return a <code>ProtectionInformation</code> object or null if no
     * protection is used
     */
    public Protection getProtection() {
        return protection;
    }

    // reading

    /**
     * Indicates if there are more frames to be read in this track.
     *
     * @return true if there is at least one more frame to read.
     */
    public boolean hasMoreFrames() {
        try {
            while (currentFrame >= frames.size()) {
                if (movie == null || !movie.readNextFragment()) return false;
            }
            return true;
        } catch (IOException e) {
            logger.log(Level.WARNING, "reading the next movie fragment failed: " + e, e);
            return false;
        }
    }

    /**
     * Reads the next frame from this track. If it contains no more frames to
     * read, null is returned.
     *
     * @return the next frame or null if there are no more frames to read
     * @throws IOException if reading fails
     */
    public Frame readNextFrame() throws IOException {
        Frame frame = null;
        if (hasMoreFrames()) {
            frame = frames.get(currentFrame);

            long diff = frame.getOffset() - in.getOffset();
            if (diff > 0) in.skipBytes(diff);
            else if (diff < 0) {
                if (in.hasRandomAccess()) in.seek(frame.getOffset());
                else {
                    logger.log(Level.WARNING, "readNextFrame failed: frame {0} already skipped, offset:{1}, stream:{2}", currentFrame, frame.getOffset(), in.getOffset());
                    throw new IOException("frame already skipped and no random access");
                }
            }

            byte[] b = new byte[(int) frame.getSize()];
            try {
                in.readBytes(b);
            } catch (EOFException e) {
                logger.log(Level.WARNING, "readNextFrame failed: tried to read {0} bytes at {1}", frame.getSize(), in.getOffset());
                throw e;
            }
            frame.setData(b);
            currentFrame++;
        }
        return frame;
    }

    /**
     * This method tries to seek to the frame that is nearest to the given
     * timestamp. It returns the timestamp of the frame it seeked to or -1 if
     * none was found.
     *
     * @param timestamp a timestamp to seek to
     * @return the frame's timestamp that the method seeked to
     */
    public double seek(double timestamp) {
        // find first frame > timestamp
        Frame frame = null;
        for (int i = 0; i < frames.size(); i++) {
            frame = frames.get(i++);
            if (frame.getTime() > timestamp) {
                currentFrame = i;
                break;
            }
        }
        return (frame == null) ? -1 : frame.getTime();
    }

    /**
     * Returns the timestamp of the next frame to be read. This is needed to
     * read frames from a movie that contains multiple tracks.
     *
     * @return the next frame's timestamp
     */
    double getNextTimeStamp() {
        return frames.get(currentFrame).getTime();
    }
}
