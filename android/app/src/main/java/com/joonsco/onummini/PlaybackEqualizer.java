package com.joonsco.onummini;

import android.content.SharedPreferences;
import androidx.media3.common.C;
import androidx.media3.common.audio.BaseAudioProcessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class PlaybackEqualizer extends BaseAudioProcessor implements AutoCloseable {
    static final String PREFERENCES = "equalizer";
    static final String ENABLED = "enabled";
    static final int MAX_GAIN = 12;
    static final int[] FREQUENCIES = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};

    private final SharedPreferences settings;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> readSettings();
    private volatile int[] requestedGains;
    private int[] activeGains;
    private Band[] bands = new Band[0];
    private double headroom;

    PlaybackEqualizer(SharedPreferences settings) {
        this.settings = settings;
        readSettings();
        settings.registerOnSharedPreferenceChangeListener(listener);
    }

    static String gainKey(int hz) { return "gain_" + hz; }

    // 불변 스냅샷을 교체해 재생 스레드에서 환경설정을 읽거나 잠금을 기다리지 않게 한다.
    private void readSettings() {
        int[] gains = new int[FREQUENCIES.length];
        if (settings.getBoolean(ENABLED, false)) {
            for (int i = 0; i < gains.length; i++) {
                int gain = settings.getInt(gainKey(FREQUENCIES[i]), 0);
                gains[i] = Math.max(-MAX_GAIN, Math.min(MAX_GAIN, gain));
            }
        }
        requestedGains = gains;
    }

    @Override protected AudioFormat onConfigure(AudioFormat input) {
        return input.encoding == C.ENCODING_PCM_16BIT ? input : AudioFormat.NOT_SET;
    }

    @Override protected void onFlush(StreamMetadata metadata) {
        // 곡 변경, 탐색 또는 포맷 변경 시 이전 PCM의 필터 상태를 버린다.
        activeGains = null;
        bands = new Band[0];
    }

    @Override public void queueInput(ByteBuffer input) {
        // Media3가 이미 소비한 출력 버퍼를 빈 입력으로 다시 전달할 수 있다.
        if (!input.hasRemaining()) return;
        int[] gains = requestedGains;
        if (gains != activeGains) configureBands(gains);
        ByteBuffer output = replaceOutputBuffer(input.remaining()).order(ByteOrder.LITTLE_ENDIAN);
        if (bands.length == 0) {
            output.put(input);
        } else {
            input.order(ByteOrder.LITTLE_ENDIAN);
            int channels = inputAudioFormat.channelCount;
            while (input.hasRemaining()) {
                for (int channel = 0; channel < channels; channel++) {
                    double sample = input.getShort() * headroom;
                    for (Band band : bands) sample = band.process(sample, channel);
                    int pcm = (int) Math.round(sample);
                    output.putShort((short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, pcm)));
                }
            }
        }
        output.flip();
    }

    private void configureBands(int[] gains) {
        activeGains = gains;
        int sampleRate = inputAudioFormat.sampleRate;
        int channels = inputAudioFormat.channelCount;
        Band[] next = new Band[FREQUENCIES.length];
        int count = 0;
        int peakBoost = 0;
        for (int i = 0; i < FREQUENCIES.length; i++) {
            int hz = FREQUENCIES[i];
            if (gains[i] == 0 || hz * 2 >= sampleRate) continue;
            next[count++] = new Band(hz, sampleRate, gains[i], channels);
            peakBoost = Math.max(peakBoost, gains[i]);
        }
        bands = java.util.Arrays.copyOf(next, count);
        headroom = Math.pow(10, -peakBoost / 20.0);
    }

    @Override public void close() {
        settings.unregisterOnSharedPreferenceChangeListener(listener);
    }

    // 데스크톱의 피킹 EQ와 동일하게 Q 1.4를 사용하고 채널별 필터 이력을 유지한다.
    private static final class Band {
        private final double b0, b1, b2, a1, a2;
        private final double[] z1, z2;

        Band(int hz, int sampleRate, int gain, int channels) {
            double amplitude = Math.pow(10, gain / 40.0);
            double omega = 2 * Math.PI * hz / sampleRate;
            double alpha = Math.sin(omega) / (2 * 1.4);
            double a0 = 1 + alpha / amplitude;
            b0 = (1 + alpha * amplitude) / a0;
            b1 = -2 * Math.cos(omega) / a0;
            b2 = (1 - alpha * amplitude) / a0;
            a1 = b1;
            a2 = (1 - alpha / amplitude) / a0;
            z1 = new double[channels];
            z2 = new double[channels];
        }

        double process(double sample, int channel) {
            double output = b0 * sample + z1[channel];
            z1[channel] = b1 * sample - a1 * output + z2[channel];
            z2[channel] = b2 * sample - a2 * output;
            return output;
        }
    }
}
