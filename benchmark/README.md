# Android baseline profiles and benchmarks

Use a dedicated portrait Android 13+ device with USB debugging enabled. The benchmark app uses the isolated package `com.aistudio.xtremeplayer.vkmz.benchmark`. Finish onboarding, play and pause a track in that installation before measuring player journeys or collecting profiles.

## Startup and interaction benchmarks

```sh
./gradlew :app:installBenchmark
./gradlew :benchmark:connectedBenchmarkBenchmarkAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.benchmark.StartupResponsivenessBenchmark
```

The benchmark covers cold and warm launches, first interactions, scrolling, tab changes, and player and lyrics transitions. Compare the same journey on the same device and compilation mode. Use frame-overrun percentiles alongside Perfetto scheduling and the app’s `Xtreme/` trace sections. The initial-idle journeys keep Home in the foreground.

## Collect baseline profiles

```sh
./gradlew :app:installNonMinifiedBenchmark
./gradlew :app:generateBenchmarkBaselineProfile
```

Prepare the isolated installation before generation. Review the generated `baseline-prof.txt` and `startup-prof.txt` in `app/src/main/baselineProfiles/`. Normal release builds package the checked-in profiles. The runtime uses AndroidX ProfileInstaller to install them after the first foreground draw. [Android baseline profiles](https://developer.android.com/topic/performance/baselineprofiles/overview)
