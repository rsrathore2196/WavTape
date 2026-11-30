# YouTube streaming

WavTape uses InnerTubeX `v0.8.6` for YouTube stream resolution and cipher handling. The Gradle dependency is `com.github.MetrolistGroup.innertubex:innertubex:v0.8.6` from JitPack. [InnerTubeX source](https://github.com/MetrolistGroup/InnerTubeX/tree/v0.8.6)

The player supports direct audio, HLS and SABR. It selects formats within the active quality ceiling and refreshes expired transport URLs. Playback preserves the recording and byte representation across compatible retries. An incompatible replacement starts from the saved playback position. The displayed codec and bitrate reflect the active stream.
