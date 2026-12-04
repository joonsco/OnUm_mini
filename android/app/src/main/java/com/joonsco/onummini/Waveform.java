package com.joonsco.onummini;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class Waveform {
    private static final int BARS = 48;
    private static final int TIMEOUT_US = 10_000;

    private Waveform() {}

    // 디코딩한 PCM 피크를 곡 길이에 따라 48개 구간으로 나눈다.
    static float[] read(File file) {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        boolean started = false;
        try {
            extractor.setDataSource(file.getAbsolutePath());
            MediaFormat format = selectAudio(extractor);
            if (format == null || !format.containsKey(MediaFormat.KEY_DURATION)) return new float[0];
            long duration = format.getLong(MediaFormat.KEY_DURATION);
            if (duration <= 0) return new float[0];
            if ("audio/raw".equals(format.getString(MediaFormat.KEY_MIME))) {
                return readPcm(extractor, format, duration);
            }
            decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            decoder.configure(format, null, null, 0);
            decoder.start();
            started = true;

            float[] peaks = new float[BARS];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            long deadline = android.os.SystemClock.elapsedRealtime() + 20_000;
            while (!Thread.currentThread().isInterrupted() && android.os.SystemClock.elapsedRealtime() < deadline) {
                if (!inputDone) {
                    int index = decoder.dequeueInputBuffer(TIMEOUT_US);
                    if (index >= 0) {
                        ByteBuffer input = decoder.getInputBuffer(index);
                        if (input == null) return new float[0];
                        input.clear();
                        int size = extractor.readSampleData(input, 0);
                        inputDone = size < 0;
                        decoder.queueInputBuffer(index, 0, Math.max(0, size),
                                inputDone ? 0 : extractor.getSampleTime(),
                                inputDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!inputDone) extractor.advance();
                    }
                }

                int index = decoder.dequeueOutputBuffer(info, TIMEOUT_US);
                if (index < 0) continue;
                try {
                    ByteBuffer output = decoder.getOutputBuffer(index);
                    if (output != null && info.size > 0) {
                        accumulate(peaks, output, info, decoder.getOutputFormat(index), duration);
                    }
                } finally {
                    decoder.releaseOutputBuffer(index, false);
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return normalize(peaks);
            }
        } catch (Exception ignored) {
            // 지원하지 않는 디코더나 손상된 파일은 진행 막대만 표시한다.
        } finally {
            if (decoder != null) {
                if (started) try { decoder.stop(); } catch (IllegalStateException ignored) {}
                decoder.release();
            }
            extractor.release();
        }
        return new float[0];
    }

    // WAV처럼 이미 PCM인 음원은 디코더를 거치지 않고 추출한 샘플을 사용한다.
    private static float[] readPcm(MediaExtractor extractor, MediaFormat format, long duration) {
        ByteBuffer pcm = ByteBuffer.allocate(128 * 1024);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        float[] peaks = new float[BARS];
        long deadline = android.os.SystemClock.elapsedRealtime() + 20_000;
        while (!Thread.currentThread().isInterrupted() && android.os.SystemClock.elapsedRealtime() < deadline) {
            pcm.clear();
            int size = extractor.readSampleData(pcm, 0);
            if (size < 0) return normalize(peaks);
            info.set(0, size, extractor.getSampleTime(), 0);
            accumulate(peaks, pcm, info, format, duration);
            if (!extractor.advance()) return normalize(peaks);
        }
        return new float[0];
    }

    private static MediaFormat selectAudio(MediaExtractor extractor) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                extractor.selectTrack(i);
                return format;
            }
        }
        return null;
    }

    private static void accumulate(float[] peaks, ByteBuffer pcm, MediaCodec.BufferInfo info,
                                   MediaFormat format, long duration) {
        int encoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
        int bytesPerSample;
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) bytesPerSample = 4;
        else if (encoding == AudioFormat.ENCODING_PCM_16BIT) bytesPerSample = 2;
        else return;
        int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        int sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        if (channels <= 0 || sampleRate <= 0) return;
        int frameSize = channels * bytesPerSample;
        pcm.order(ByteOrder.nativeOrder());
        for (int frame = 0; frame < info.size / frameSize; frame++) {
            long time = Math.max(0, info.presentationTimeUs + frame * 1_000_000L / sampleRate);
            int bar = (int) Math.min(peaks.length - 1, time * peaks.length / duration);
            for (int channel = 0; channel < channels; channel++) {
                int offset = info.offset + frame * frameSize + channel * bytesPerSample;
                float value = bytesPerSample == 4 ? pcm.getFloat(offset) : pcm.getShort(offset) / 32768f;
                if (Float.isFinite(value)) peaks[bar] = Math.max(peaks[bar], Math.abs(value));
            }
        }
    }

    private static float[] normalize(float[] peaks) {
        float max = 0;
        for (float peak : peaks) max = Math.max(max, peak);
        if (max <= 0) return peaks;
        for (int i = 0; i < peaks.length; i++) peaks[i] /= max;
        return peaks;
    }
}
