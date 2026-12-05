package androidx.media3.transformer;

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** Lets the download muxer preserve the source pixel aspect ratio without decoding frames. */
@UnstableApi
public final class CompressedVideoAssetLoader {
    private CompressedVideoAssetLoader() {}

    public static AssetLoader.Factory wrap(
            AssetLoader.Factory upstream, Consumer<Format> videoFormat, LongConsumer sourceDuration) {
        return (item, looper, listener, settings) -> upstream.createAssetLoader(
                item, looper, new AssetLoader.Listener() {
                    @Override
                    public void onDurationUs(long durationUs) {
                        sourceDuration.accept(durationUs);
                        listener.onDurationUs(durationUs);
                    }

                    @Override
                    public void onTrackCount(int trackCount) {
                        listener.onTrackCount(trackCount);
                    }

                    @Override
                    public boolean onTrackAdded(Format format, int supportedOutputTypes) {
                        float ratio = format.pixelWidthHeightRatio;
                        if (MimeTypes.isVideo(format.sampleMimeType)
                                && ratio > 0 && ratio < Float.POSITIVE_INFINITY && ratio != 1f
                                && (supportedOutputTypes & AssetLoader.SUPPORTED_OUTPUT_TYPE_ENCODED) != 0) {
                            videoFormat.accept(format);
                            // Transformer normally rescales non-square pixels as a video effect.
                            // The output muxer records the original aspect ratio in the track header.
                            format = format.buildUpon().setPixelWidthHeightRatio(1f).build();
                        }
                        return listener.onTrackAdded(format, supportedOutputTypes);
                    }

                    @Override
                    public SampleConsumer onOutputFormat(Format format) throws ExportException {
                        return listener.onOutputFormat(format);
                    }

                    @Override
                    public void onError(ExportException error) {
                        listener.onError(error);
                    }
                }, settings);
    }
}
