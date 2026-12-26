package net.sourceforge.jaad.mp4.api;

import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.sourceforge.jaad.mp4.MP4Input;
import net.sourceforge.jaad.mp4.boxes.Box;
import net.sourceforge.jaad.mp4.boxes.BoxFactory;
import net.sourceforge.jaad.mp4.boxes.BoxTypes;
import net.sourceforge.jaad.mp4.boxes.impl.HandlerBox;
import net.sourceforge.jaad.mp4.boxes.impl.MovieHeaderBox;
import net.sourceforge.jaad.mp4.boxes.impl.TrackExtendsBox;
import net.sourceforge.jaad.mp4.boxes.impl.TrackFragmentHeaderBox;
import net.sourceforge.jaad.mp4.boxes.impl.TrackFragmentRunBox;


public class Movie {

    private final MP4Input in;
    private final MovieHeaderBox mvhd;
    private final List<Track> tracks;
    private final MetaData metaData;
    private final List<Protection> protections;

    /** true when frames are in "moof" boxes following "moov", e.g. dash */
    private final boolean fragmented;
    /** default values of fragments by track id */
    private final Map<Long, TrackExtendsBox> trackExtends = new HashMap<>();
    /** where the box after the last read one is */
    private long nextBox;

    public Movie(Box moov, MP4Input in) {
        this(moov, in, List.of());
    }

    /** @param boxes top level boxes which have been already read, the input is in or after the last one */
    public Movie(Box moov, MP4Input in, List<Box> boxes) {
        this.in = in;

        // create tracks
        mvhd = (MovieHeaderBox) moov.getChild(BoxTypes.MOVIE_HEADER_BOX);
        List<Box> trackBoxes = moov.getChildren(BoxTypes.TRACK_BOX);
        tracks = new ArrayList<>(trackBoxes.size());
        Track track;
        for (Box trackBox : trackBoxes) {
            track = createTrack(trackBox);
            if (track != null) tracks.add(track);
        }

        // movie fragments
        fragmented = moov.hasChild(BoxTypes.MOVIE_EXTENDS_BOX);
        if (fragmented) {
            for (Box trex : moov.getChild(BoxTypes.MOVIE_EXTENDS_BOX).getChildren(BoxTypes.TRACK_EXTENDS_BOX)) {
                trackExtends.put(((TrackExtendsBox) trex).getTrackID(), (TrackExtendsBox) trex);
            }
            for (Box box : boxes) {
                if (box.getType() == BoxTypes.MOVIE_FRAGMENT_BOX) addFragment(box);
                nextBox = endOf(box);
            }
        }

        // read metadata: moov.meta/moov.udta.meta
        metaData = new MetaData();
        if (moov.hasChild(BoxTypes.META_BOX)) metaData.parse(null, moov.getChild(BoxTypes.META_BOX));
        else if (moov.hasChild(BoxTypes.USER_DATA_BOX)) {
            Box udta = moov.getChild(BoxTypes.USER_DATA_BOX);
            if (udta.hasChild(BoxTypes.META_BOX)) metaData.parse(udta, udta.getChild(BoxTypes.META_BOX));
        }

        // detect DRM
        protections = new ArrayList<>();
        if (moov.hasChild(BoxTypes.ITEM_PROTECTION_BOX)) {
            Box ipro = moov.getChild(BoxTypes.ITEM_PROTECTION_BOX);
            for (Box sinf : ipro.getChildren(BoxTypes.PROTECTION_SCHEME_INFORMATION_BOX)) {
                protections.add(Protection.parse(sinf));
            }
        }
    }

    // TODO: support hint and meta
    private Track createTrack(Box trak) {
        HandlerBox hdlr = (HandlerBox) trak.getChild(BoxTypes.MEDIA_BOX).getChild(BoxTypes.HANDLER_BOX);
        Track track = switch ((int) hdlr.getHandlerType()) {
            case HandlerBox.TYPE_VIDEO -> new VideoTrack(trak, in);
            case HandlerBox.TYPE_SOUND -> new AudioTrack(trak, in);
            default -> null;
        };
        if (track != null) track.setMovie(this);
        return track;
    }

    /** @return exclusive, size 0 means "until the end of the file" */
    private static long endOf(Box box) {
        return box.getSize() == 0 ? Long.MAX_VALUE : box.getOffset() + box.getSize();
    }

    /**
     * Reads the next movie fragment, and adds its frames to the tracks.
     *
     * @return false when there are no more fragments
     */
    boolean readNextFragment() throws IOException {
        boolean found = false;
        while (fragmented && nextBox != Long.MAX_VALUE) {
            long diff = nextBox - in.getOffset();
            Box box;
            try {
                if (diff > 0) in.skipBytes(diff);
                else if (diff < 0) in.seek(nextBox);
                box = BoxFactory.parseBox(null, in);
            } catch (EOFException e) {
                nextBox = Long.MAX_VALUE;
                break;
            }
            nextBox = endOf(box);
            if (box.getType() == BoxTypes.MOVIE_FRAGMENT_BOX) {
                addFragment(box);
                found = true;
            } else if (found && box.getType() == BoxTypes.MEDIA_DATA_BOX) {
                // now the input is ready for reading the frames, a stream can't go back
                break;
            }
        }
        return found;
    }

    private void addFragment(Box moof) {
        long offset = moof.getOffset();
        for (Box traf : moof.getChildren(BoxTypes.TRACK_FRAGMENT_BOX)) {
            TrackFragmentHeaderBox tfhd = (TrackFragmentHeaderBox) traf.getChild(BoxTypes.TRACK_FRAGMENT_HEADER_BOX);
            TrackExtendsBox trex = trackExtends.get(tfhd.getTrackID());

            // without an explicit offset, data follows the one of the previous track
            long base = tfhd.isBaseDataOffsetPresent() ? tfhd.getBaseDataOffset()
                    : tfhd.isDefaultBaseMoof() ? moof.getOffset() : offset;
            long duration = tfhd.isDefaultSampleDurationPresent() ? tfhd.getDefaultSampleDuration()
                    : trex != null ? trex.getDefaultSampleDuration() : 0;
            long size = tfhd.isDefaultSampleSizePresent() ? tfhd.getDefaultSampleSize()
                    : trex != null ? trex.getDefaultSampleSize() : 0;

            Track track = null;
            for (Track t : tracks) {
                if (t.getTrackID() == tfhd.getTrackID()) track = t;
            }

            offset = base;
            for (Box box : traf.getChildren(BoxTypes.TRACK_FRAGMENT_RUN_BOX)) {
                TrackFragmentRunBox trun = (TrackFragmentRunBox) box;
                // the offset is signed
                if (trun.isDataOffsetPresent()) offset = base + (int) trun.getDataOffset();
                for (int i = 0; i < trun.getSampleCount(); i++) {
                    long sampleSize = trun.isSampleSizePresent() ? trun.getSampleSize()[i] : size;
                    long sampleDuration = trun.isSampleDurationPresent() ? trun.getSampleDuration()[i] : duration;
                    if (track != null) track.addFrame(offset, sampleSize, sampleDuration);
                    offset += sampleSize;
                }
            }
        }
    }

    /**
     * Returns an unmodifiable list of all tracks in this movie. The tracks are
     * ordered as they appeare in the file/stream.
     *
     * @return the tracks contained by this movie
     */
    public List<Track> getTracks() {
        return Collections.unmodifiableList(tracks);
    }

    /**
     * Returns an unmodifiable list of all tracks in this movie with the
     * specified type. The tracks are ordered as they appeare in the
     * file/stream.
     *
     * @return the tracks contained by this movie with the passed type
     */
    public List<Track> getTracks(Type type) {
        List<Track> l = new ArrayList<>();
        for (Track t : tracks) {
            if (t.getType().equals(type)) l.add(t);
        }
        return Collections.unmodifiableList(l);
    }

    /**
     * Returns an unmodifiable list of all tracks in this movie whose samples
     * are encoded with the specified codec. The tracks are ordered as they
     * appeare in the file/stream.
     *
     * @return the tracks contained by this movie with the passed type
     */
    public List<Track> getTracks(Track.Codec codec) {
        List<Track> l = new ArrayList<>();
        for (Track t : tracks) {
            if (t.getCodec().equals(codec)) l.add(t);
        }
        return Collections.unmodifiableList(l);
    }

    /**
     * Indicates if this movie contains metadata. If false the <code>MetaData</code>
     * object returned by <code>getMetaData()</code> will not contain any field.
     *
     * @return true if this movie contains any metadata
     */
    public boolean containsMetaData() {
        return metaData.containsMetaData();
    }

    /**
     * Returns the MetaData object for this movie.
     *
     * @return the MetaData for this movie
     */
    public MetaData getMetaData() {
        return metaData;
    }

    /**
     * Returns the <code>ProtectionInformation</code> objects that contains
     * details about the DRM systems used. If no protection is present the
     * returned list will be empty.
     *
     * @return a list of protection information
     */
    public List<Protection> getProtections() {
        return Collections.unmodifiableList(protections);
    }

    // mvhd

    /**
     * Returns the time this movie was created.
     *
     * @return the creation time
     */
    public Date getCreationTime() {
        return Utils.getDate(mvhd.getCreationTime());
    }

    /**
     * Returns the last time this movie was modified.
     *
     * @return the modification time
     */
    public Date getModificationTime() {
        return Utils.getDate(mvhd.getModificationTime());
    }

    /**
     * Returns the duration in seconds.
     *
     * @return the duration
     */
    public double getDuration() {
        return (double) mvhd.getDuration() / (double) mvhd.getTimeScale();
    }

    /**
     * Indicates if there are more frames to be read in this movie.
     *
     * @return true if there is at least one track in this movie that has at least one more frame to read.
     */
    public boolean hasMoreFrames() {
        for (Track track : tracks) {
            if (track.hasMoreFrames()) return true;
        }
        return false;
    }

    /**
     * Reads the next frame from this movie (from one of the contained tracks).
     * The frame is the next in time-order, thus the next for playback. If none
     * of the tracks contains any more frames, null is returned.
     *
     * @return the next frame or null if there are no more frames to read from this movie.
     * @throws IOException if reading fails
     */
    public Frame readNextFrame() throws IOException {
        Track track = null;
        for (Track t : tracks) {
            if (t.hasMoreFrames() && (track == null || t.getNextTimeStamp() < track.getNextTimeStamp())) track = t;
        }

        return (track == null) ? null : track.readNextFrame();
    }
}
