// SPDX-License-Identifier: GPL-3.0-only
// Equalizer314의 BiquadFilter.kt 피킹 필터 계산을 Java로 옮긴 코드.
// 원본: https://github.com/bearinmindcat/Equalizer314/blob/4b47e67d5f89e660c5b13d6a11b428bcfd185bd9/app/src/main/java/com/bearinmind/equalizer314/dsp/BiquadFilter.kt
// OnUm mini 수정: 필터 계수 계산만 분리하고 채널별 상태는 재생 엔진에서 관리한다.
package com.joonsco.onummini;

final class Equalizer314Bell {
    record Coefficients(double b0, double b1, double b2, double a1, double a2) {}

    static Coefficients calculate(int frequency, int sampleRate, int gain, double q) {
        double omega = 2.0 * Math.PI * frequency / sampleRate;
        double alpha = Math.sin(omega) / (2.0 * q);
        double amplitude = Math.pow(10.0, gain / 40.0);
        double a0 = 1.0 + alpha / amplitude;
        double middle = -2.0 * Math.cos(omega) / a0;
        return new Coefficients((1.0 + alpha * amplitude) / a0, middle,
                (1.0 - alpha * amplitude) / a0, middle, (1.0 - alpha / amplitude) / a0);
    }

    private Equalizer314Bell() {}
}
