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
    static final int MIN_HZ = 20;
    static final int MAX_HZ = 20000;
    static final int DEFAULT_Q_TENTHS = 14;
    static final int MIN_Q_TENTHS = 1;
    static final int MAX_Q_TENTHS = 100;
    static final int[] FREQUENCIES = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};

    private final SharedPreferences settings;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> readSettings();
    private record BandSetting(int hz, int gain, int qTenths) {}
    private volatile BandSetting[] requestedBands;
    private BandSetting[] activeSettings;
    private Band[] bands = new Band[0];
    private double headroom;

    PlaybackEqualizer(SharedPreferences settings) {
        this.settings = settings;
        readSettings();
        settings.registerOnSharedPreferenceChangeListener(listener);
    }

    static String gainKey(int hz) { return "gain_" + hz; }
    static String frequencyKey(int hz) { return "frequency_" + hz; }
    static String qKey(int hz) { return "q_" + hz; }

    static int frequency(SharedPreferences prefs, int band) {
        return Math.max(MIN_HZ, Math.min(MAX_HZ, prefs.getInt(frequencyKey(band), band)));
    }

    static int qTenths(SharedPreferences prefs, int band) {
        return Math.max(MIN_Q_TENTHS, Math.min(MAX_Q_TENTHS, prefs.getInt(qKey(band), DEFAULT_Q_TENTHS)));
    }

    // 불변 스냅샷을 교체해 재생 스레드에서 환경설정을 읽거나 잠금을 기다리지 않게 한다.
    private void readSettings() {
        boolean enabled = settings.getBoolean(ENABLED, false);
        BandSetting[] next = new BandSetting[FREQUENCIES.length];
        for (int i = 0; i < next.length; i++) {
            int band = FREQUENCIES[i];
            int gain = enabled ? settings.getInt(gainKey(band), 0) : 0;
            next[i] = new BandSetting(frequency(settings, band),
                    Math.max(-MAX_GAIN, Math.min(MAX_GAIN, gain)), qTenths(settings, band));
        }
        requestedBands = next;
    }

    @Override protected AudioFormat onConfigure(AudioFormat input) {
        return input.encoding == C.ENCODING_PCM_16BIT ? input : AudioFormat.NOT_SET;
    }

    @Override protected void onFlush(StreamMetadata metadata) {
        // 곡 변경, 탐색 또는 포맷 변경 시 이전 PCM의 필터 상태를 버린다.
        activeSettings = null;
        bands = new Band[0];
    }

    @Override public void queueInput(ByteBuffer input) {
        // Media3가 이미 소비한 출력 버퍼를 빈 입력으로 다시 전달할 수 있다.
        if (!input.hasRemaining()) return;
        BandSetting[] settings = requestedBands;
        if (settings != activeSettings) configureBands(settings);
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

    private void configureBands(BandSetting[] settings) {
        activeSettings = settings;
        int sampleRate = inputAudioFormat.sampleRate;
        int channels = inputAudioFormat.channelCount;
        Band[] next = new Band[FREQUENCIES.length];
        int count = 0;
        int peakBoost = 0;
        for (BandSetting band : settings) {
            if (band.gain() == 0 || band.hz() * 2 >= sampleRate) continue;
            next[count++] = new Band(band, sampleRate, channels);
            peakBoost = Math.max(peakBoost, band.gain());
        }
        bands = java.util.Arrays.copyOf(next, count);
        headroom = Math.pow(10, -peakBoost / 20.0);
    }

    @Override public void close() {
        settings.unregisterOnSharedPreferenceChangeListener(listener);
    }

    // Equalizer314의 피킹 계수로 채널마다 독립적인 필터 이력을 유지한다.
    private static final class Band {
        private final double b0, b1, b2, a1, a2;
        private final double[] z1, z2;

        Band(BandSetting setting, int sampleRate, int channels) {
            Equalizer314Bell.Coefficients coefficients = Equalizer314Bell.calculate(
                    setting.hz(), sampleRate, setting.gain(), setting.qTenths() / 10.0);
            b0 = coefficients.b0();
            b1 = coefficients.b1();
            b2 = coefficients.b2();
            a1 = coefficients.a1();
            a2 = coefficients.a2();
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
