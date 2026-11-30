# Equalizer tuning

The PCM equalizer has 15 bands from 25 Hz to 16 kHz and supports ±8 dB per band. It offers 12 factory presets, custom presets, bass boost, stereo widening, loudness gain and the separate Crystal Clarity processor. The current band frequencies and factory curves are defined in [EqualizerPresets.kt](../app/src/main/java/com/example/playback/EqualizerPresets.kt).

The processor uses biquad filters and reserves headroom for the combined response. Bit-perfect playback bypasses app DSP. EQ runs on PCM, including decoded multichannel audio, and preserves channel order.

- Filter equations and gain definitions. [W3C Audio EQ Cookbook](https://www.w3.org/TR/audio-eq-cookbook/)
- Android spatialization capabilities. [Android Spatializer](https://developer.android.com/reference/android/media/Spatializer)
