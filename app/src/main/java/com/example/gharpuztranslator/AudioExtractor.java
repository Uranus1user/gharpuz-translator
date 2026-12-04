package com.example.gharpuztranslator;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.ReturnCode;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Extracts the audio track of a media file and writes it as a 16 kHz mono
 * 16-bit PCM WAV file (the input format whisper.cpp expects), using
 * MediaExtractor + MediaCodec.
 *
 * Decoding is streamed: PCM is downmixed to mono, resampled to 16 kHz with
 * linear interpolation and written to disk as it arrives, so memory stays
 * small even for long videos.
 *
 * v1.2: containers the framework extractor cannot open (avi, flv, wmv,
 * some ts/mkv variants, ...) fall back to an FFmpeg extraction producing
 * the same WAV format, so the speech path accepts every video format.
 */
public class AudioExtractor {

    public static final int TARGET_SAMPLE_RATE = 16000;

    public interface ProgressListener {
        /** decodedUs may exceed durationUs slightly; durationUs is -1 when unknown. */
        void onProgress(long decodedUs, long durationUs);
    }

    public interface CancelCheck {
        boolean isCancelled();
    }

    public static class NoAudioTrackException extends Exception {
        public NoAudioTrackException(String message) {
            super(message);
        }
    }

    public static class CancelledException extends Exception {
        public CancelledException() {
            super("Cancelled");
        }
    }

    /**
     * Decodes the first audio track of {@code uri} into {@code wavOut}.
     * Falls back to FFmpeg when the framework extractor cannot open
     * the container or find/decode its audio track.
     *
     * @return the total decoded duration in microseconds (from output samples)
     */
    public static long extract(Context context, Uri uri, File wavOut,
                               ProgressListener progress, CancelCheck cancelCheck)
            throws Exception {
        try {
            return extractWithMediaExtractor(context, uri, wavOut,
                    progress, cancelCheck);
        } catch (CancelledException e) {
            throw e;
        } catch (Exception mediaError) {
            if (cancelCheck != null && cancelCheck.isCancelled()) {
                throw new CancelledException();
            }
            // Framework path failed (unsupported container/codec):
            // try FFmpeg, which reads every container.
            try {
                return extractWithFfmpeg(context, uri, wavOut,
                        progress, cancelCheck);
            } catch (CancelledException e) {
                throw e;
            } catch (Exception ffmpegError) {
                // Both failed: report "no audio" when that is the
                // likely cause, else the framework error.
                if (mediaError instanceof NoAudioTrackException) {
                    throw mediaError;
                }
                throw ffmpegError instanceof NoAudioTrackException
                        ? ffmpegError : mediaError;
            }
        }
    }

    private static long extractWithMediaExtractor(Context context, Uri uri,
                                                  File wavOut,
                                                  ProgressListener progress,
                                                  CancelCheck cancelCheck)
            throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        RandomAccessFile raf = null;
        try {
            extractor.setDataSource(context, uri, null);

            int audioTrack = -1;
            MediaFormat trackFormat = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i;
                    trackFormat = format;
                    break;
                }
            }
            if (audioTrack < 0 || trackFormat == null) {
                throw new NoAudioTrackException("No audio track");
            }
            extractor.selectTrack(audioTrack);

            long durationUs = -1;
            if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                durationUs = trackFormat.getLong(MediaFormat.KEY_DURATION);
            }

            String mime = trackFormat.getString(MediaFormat.KEY_MIME);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(trackFormat, null, null, 0);
            codec.start();

            int inputRate = trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int inputChannels = trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            int pcmEncoding = AudioFormat.ENCODING_PCM_16BIT;

            raf = new RandomAccessFile(wavOut, "rw");
            raf.setLength(0);
            writeWavHeader(raf, 0); // placeholder, patched at the end

            Resampler resampler = new Resampler(inputRate, TARGET_SAMPLE_RATE);
            PcmWriter writer = new PcmWriter(raf);

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            long lastProgressAt = 0;
            long decodedUs = 0;

            while (!outputDone) {
                if (cancelCheck != null && cancelCheck.isCancelled()) {
                    throw new CancelledException();
                }

                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10000);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        int sampleSize = extractor.readSampleData(inBuf, 0);
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIndex, 0, sampleSize,
                                    extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }

                int outIndex = codec.dequeueOutputBuffer(info, 10000);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFormat = codec.getOutputFormat();
                    if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        inputRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        inputChannels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                    if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    }
                    resampler.setInputRate(inputRate);
                } else if (outIndex >= 0) {
                    if (info.size > 0) {
                        ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        float[] mono = toMonoFloat(outBuf, inputChannels, pcmEncoding);
                        float[] resampled = resampler.process(mono);
                        writer.write(resampled);
                        decodedUs = info.presentationTimeUs;
                        long now = System.currentTimeMillis();
                        if (progress != null && now - lastProgressAt > 250) {
                            lastProgressAt = now;
                            progress.onProgress(decodedUs, durationUs);
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }

            // Flush the resampler tail.
            writer.write(resampler.finish());
            writer.flush();

            long dataBytes = writer.bytesWritten();
            raf.seek(0);
            writeWavHeader(raf, dataBytes);
            raf.close();
            raf = null;

            if (progress != null) {
                progress.onProgress(decodedUs, durationUs);
            }
            long samples = dataBytes / 2;
            return samples * 1000000L / TARGET_SAMPLE_RATE;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                    // Already stopped.
                }
                codec.release();
            }
            extractor.release();
            if (raf != null) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                    // Nothing sensible to do.
                }
            }
        }
    }

    /**
     * FFmpeg fallback: decode the first audio stream straight to a
     * 16 kHz mono PCM16 WAV. Used for containers/codecs the framework
     * extractor rejects.
     */
    private static long extractWithFfmpeg(Context context, Uri uri, File wavOut,
                                          ProgressListener progress,
                                          CancelCheck cancelCheck) throws Exception {
        String saf = FFmpegKitConfig.getSafParameterForRead(context, uri);
        if (saf == null || saf.isEmpty()) {
            throw new IOException("saf read");
        }
        long durationUs = -1;
        HardsubOcr.VideoInfo info = HardsubOcr.probe(context, uri);
        if (info != null && info.durationSec > 0) {
            durationUs = Math.round(info.durationSec * 1000000.0);
        }
        final long totalUs = durationUs;
        final long[] lastProgressAt = {0};
        final com.arthenica.ffmpegkit.StatisticsCallback v10Stats = (statistics -> {
            if (cancelCheck != null && cancelCheck.isCancelled()) {
                // v1.0: cancel only this extraction session.
                if (statistics != null) {
                    FFmpegKit.cancel(statistics.getSessionId());
                }
                return;
            }
            if (progress != null && statistics != null) {
                long now = System.currentTimeMillis();
                if (now - lastProgressAt[0] > 250) {
                    lastProgressAt[0] = now;
                    progress.onProgress(
                            Math.round(statistics.getTime() * 1000.0), totalUs);
                }
            }
        });
        List<String> args = new ArrayList<>();
        args.add("-y");
        args.add("-i");
        args.add(saf);
        args.add("-vn");
        args.add("-map");
        args.add("0:a:0");
        args.add("-ac");
        args.add("1");
        args.add("-ar");
        args.add(String.valueOf(TARGET_SAMPLE_RATE));
        args.add("-c:a");
        args.add("pcm_s16le");
        args.add(wavOut.getAbsolutePath());
        FFmpegSession session;
        try {
            session = FFmpegSession.create(args.toArray(new String[0]), null, null, v10Stats);
            FFmpegKitConfig.ffmpegExecute(session); // v1.0: per-session progress
        } finally {
        }
        if (cancelCheck != null && cancelCheck.isCancelled()) {
            //noinspection ResultOfMethodCallIgnored
            wavOut.delete();
            throw new CancelledException();
        }
        ReturnCode rc = session == null ? null : session.getReturnCode();
        if (rc != null && ReturnCode.isCancel(rc)) {
            //noinspection ResultOfMethodCallIgnored
            wavOut.delete();
            throw new CancelledException();
        }
        if (rc == null || !ReturnCode.isSuccess(rc) || !wavOut.exists()
                || wavOut.length() <= 44) {
            //noinspection ResultOfMethodCallIgnored
            wavOut.delete();
            throw new NoAudioTrackException("No audio track (ffmpeg)");
        }
        long samples = (wavOut.length() - 44) / 2;
        if (progress != null) {
            progress.onProgress(samples * 1000000L / TARGET_SAMPLE_RATE, totalUs);
        }
        return samples * 1000000L / TARGET_SAMPLE_RATE;
    }

    /** Writes a canonical 44-byte RIFF/WAVE header for 16 kHz mono PCM16. */
    public static void writeWavHeader(RandomAccessFile raf, long dataBytes) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.put("RIFF".getBytes("US-ASCII"));
        header.putInt((int) (36 + dataBytes));
        header.put("WAVE".getBytes("US-ASCII"));
        header.put("fmt ".getBytes("US-ASCII"));
        header.putInt(16); // fmt chunk size
        header.putShort((short) 1); // PCM
        header.putShort((short) 1); // mono
        header.putInt(TARGET_SAMPLE_RATE);
        header.putInt(TARGET_SAMPLE_RATE * 2); // byte rate
        header.putShort((short) 2); // block align
        header.putShort((short) 16); // bits per sample
        header.put("data".getBytes("US-ASCII"));
        header.putInt((int) dataBytes);
        raf.write(header.array());
    }

    /** Converts an interleaved PCM buffer to mono float samples in [-1, 1]. */
    private static float[] toMonoFloat(ByteBuffer buf, int channels, int pcmEncoding) {
        buf.order(ByteOrder.LITTLE_ENDIAN);
        int ch = Math.max(1, channels);
        if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
            int frames = buf.remaining() / 4 / ch;
            float[] out = new float[frames];
            for (int f = 0; f < frames; f++) {
                float sum = 0;
                for (int c = 0; c < ch; c++) {
                    sum += buf.getFloat();
                }
                out[f] = sum / ch;
            }
            return out;
        } else if (pcmEncoding == AudioFormat.ENCODING_PCM_8BIT) {
            int frames = buf.remaining() / ch;
            float[] out = new float[frames];
            for (int f = 0; f < frames; f++) {
                float sum = 0;
                for (int c = 0; c < ch; c++) {
                    sum += ((buf.get() & 0xFF) - 128) / 128f;
                }
                out[f] = sum / ch;
            }
            return out;
        } else {
            // Default: 16-bit PCM.
            int frames = buf.remaining() / 2 / ch;
            float[] out = new float[frames];
            for (int f = 0; f < frames; f++) {
                float sum = 0;
                for (int c = 0; c < ch; c++) {
                    sum += buf.getShort() / 32768f;
                }
                out[f] = sum / ch;
            }
            return out;
        }
    }

    /**
     * Streaming linear-interpolation resampler. Keeps the fractional read
     * position and the last input sample between calls so chunk boundaries
     * stay seamless.
     */
    private static class Resampler {
        private int inputRate;
        private final int outputRate;
        private float lastSample = 0;
        private boolean haveLast = false;
        private long totalInput = 0; // samples consumed before current chunk
        private long totalOutput = 0;

        Resampler(int inputRate, int outputRate) {
            this.inputRate = inputRate;
            this.outputRate = outputRate;
        }

        void setInputRate(int rate) {
            if (rate > 0) {
                this.inputRate = rate;
            }
        }

        float[] process(float[] input) {
            if (input.length == 0) {
                return new float[0];
            }
            if (inputRate == outputRate) {
                totalInput += input.length;
                totalOutput += input.length;
                return input;
            }
            double step = (double) inputRate / outputRate;
            // Output samples whose source position lies within this chunk.
            long maxOut = (long) Math.floor((totalInput + input.length - 1) / step) + 1;
            int count = (int) Math.max(0, maxOut - totalOutput);
            float[] out = new float[count];
            for (int i = 0; i < count; i++) {
                double srcPos = (totalOutput + i) * step;
                long idx = (long) Math.floor(srcPos);
                double frac = srcPos - idx;
                float a = sampleAt(input, idx);
                float b = sampleAt(input, idx + 1);
                out[i] = (float) (a + (b - a) * frac);
            }
            totalOutput += count;
            lastSample = input[input.length - 1];
            haveLast = true;
            totalInput += input.length;
            return out;
        }

        float[] finish() {
            // Nothing held back: process() already emitted every output whose
            // source position is inside the input. The final partial sample
            // is negligible for speech recognition.
            return new float[0];
        }

        private float sampleAt(float[] input, long globalIndex) {
            long local = globalIndex - totalInput;
            if (local < 0) {
                return haveLast ? lastSample : input[0];
            }
            if (local >= input.length) {
                return input[input.length - 1];
            }
            return input[(int) local];
        }
    }

    /** Buffered PCM16 writer over a RandomAccessFile. */
    private static class PcmWriter {
        private final RandomAccessFile raf;
        private final byte[] buffer = new byte[65536];
        private int pos = 0;
        private long written = 0;

        PcmWriter(RandomAccessFile raf) {
            this.raf = raf;
        }

        void write(float[] samples) throws IOException {
            for (float s : samples) {
                float clamped = Math.max(-1f, Math.min(1f, s));
                short v = (short) Math.round(clamped * 32767f);
                buffer[pos++] = (byte) (v & 0xFF);
                buffer[pos++] = (byte) ((v >> 8) & 0xFF);
                if (pos == buffer.length) {
                    flush();
                }
            }
        }

        void flush() throws IOException {
            if (pos > 0) {
                raf.write(buffer, 0, pos);
                written += pos;
                pos = 0;
            }
        }

        long bytesWritten() {
            return written + pos;
        }
    }
}
