package cn.makerbot.remote;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

// Decodes the first MAX_SECONDS of an audio file chosen through the system picker
// into 16-bit mono PCM. Uses only framework APIs present since Android 6 (API 23).
final class AudioPcm {
    static final int MAX_SECONDS = 30;

    static final class Pcm {
        final int sampleRate;
        final short[] samples;

        Pcm(int sampleRate, short[] samples) {
            this.sampleRate = sampleRate;
            this.samples = samples;
        }
    }

    private static final int ENCODING_PCM_FLOAT = 4;

    private static final class MonoBuffer {
        short[] data = new short[1 << 16];
        int size;

        void add(double sum, int channels) {
            if (size == data.length) data = Arrays.copyOf(data, data.length * 2);
            long value = Math.round(sum / channels);
            if (value > 32767) value = 32767;
            else if (value < -32768) value = -32768;
            data[size++] = (short) value;
        }
    }

    private AudioPcm() {}

    static Pcm decodeMono(Context context, Uri uri) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(context, uri, null);
            int track = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat candidate = extractor.getTrackFormat(i);
                String mime = candidate.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    format = candidate;
                    break;
                }
            }
            if (track < 0 || format == null) throw new IOException("文件中没有音频轨道");
            extractor.selectTrack(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime == null) throw new IOException("无法识别音频格式");
            int sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            MonoBuffer mono = new MonoBuffer();
            int outputRate = sampleRate;
            if (mime.startsWith("audio/raw") || mime.startsWith("audio/pcm")) {
                readRaw(extractor, format, sampleRate, channels, mono);
            } else {
                codec = MediaCodec.createDecoderByType(mime);
                codec.configure(format, null, null, 0);
                codec.start();
                outputRate = decode(codec, extractor, format, sampleRate, channels, mono);
            }
            if (mono.size == 0) throw new IOException("没有解码到声音");
            return new Pcm(outputRate, Arrays.copyOf(mono.data, mono.size));
        } catch (MediaCodec.CodecException | IllegalArgumentException e) {
            throw new IOException("不支持的音频格式", e);
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (RuntimeException ignored) {}
                codec.release();
            }
            extractor.release();
        }
    }

    private static void readRaw(MediaExtractor extractor, MediaFormat format, int sampleRate,
                                int channels, MonoBuffer mono) {
        ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
        long limit = (long) sampleRate * MAX_SECONDS;
        while (mono.size < limit) {
            buffer.clear();
            int size = extractor.readSampleData(buffer, 0);
            if (size < 0) break;
            buffer.position(0).limit(size);
            buffer.order(ByteOrder.LITTLE_ENDIAN);
            append(buffer, format, channels, mono, sampleRate);
            if (!extractor.advance()) break;
        }
    }

    private static int decode(MediaCodec codec, MediaExtractor extractor, MediaFormat inputFormat,
                              int sampleRate, int channels, MonoBuffer mono) throws IOException {
        int outputRate = sampleRate;
        int outputChannels = channels;
        MediaFormat outputFormat = inputFormat;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputDone = false;
        boolean outputDone = false;
        while (!outputDone) {
            if (!inputDone) {
                int inIndex = codec.dequeueInputBuffer(10000);
                if (inIndex >= 0) {
                    ByteBuffer input = codec.getInputBuffer(inIndex);
                    if (input == null) throw new IOException("解码器输入缓冲不可用");
                    int size = extractor.readSampleData(input, 0);
                    if (size < 0) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    } else {
                        codec.queueInputBuffer(inIndex, 0, size, extractor.getSampleTime(), 0);
                        extractor.advance();
                    }
                }
            }
            int outIndex = codec.dequeueOutputBuffer(info, 10000);
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                outputFormat = codec.getOutputFormat();
                outputRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                outputChannels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            } else if (outIndex >= 0) {
                if (info.size > 0) {
                    ByteBuffer out = codec.getOutputBuffer(outIndex);
                    if (out != null) {
                        out.position(info.offset).limit(info.offset + info.size);
                        out.order(ByteOrder.LITTLE_ENDIAN);
                        append(out, outputFormat, outputChannels, mono, outputRate);
                    }
                }
                codec.releaseOutputBuffer(outIndex, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
            }
            if ((long) mono.size >= (long) outputRate * MAX_SECONDS) break;
        }
        return outputRate;
    }

    private static void append(ByteBuffer buffer, MediaFormat format, int channels,
                               MonoBuffer mono, int sampleRate) {
        if (channels <= 0) channels = 1;
        int encoding = 2;  // AudioFormat.ENCODING_PCM_16BIT
        try {
            if (format.containsKey("pcm-encoding")) encoding = format.getInteger("pcm-encoding");
        } catch (RuntimeException ignored) {}
        long limit = (long) sampleRate * MAX_SECONDS;
        if (encoding == ENCODING_PCM_FLOAT) {
            int frameBytes = 4 * channels;
            int frames = buffer.remaining() / frameBytes;
            for (int f = 0; f < frames && mono.size < limit; f++) {
                double sum = 0;
                for (int c = 0; c < channels; c++) sum += buffer.getFloat() * 32767.0;
                mono.add(sum, channels);
            }
        } else {
            int frameBytes = 2 * channels;
            int frames = buffer.remaining() / frameBytes;
            for (int f = 0; f < frames && mono.size < limit; f++) {
                double sum = 0;
                for (int c = 0; c < channels; c++) sum += buffer.getShort();
                mono.add(sum, channels);
            }
        }
    }
}
