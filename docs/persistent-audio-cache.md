# Persistent streamed-audio cache

WavTape stores recently streamed audio in `noBackupFilesDir/xtreme_streamed_audio_cache`, outside Android’s disposable cache and Auto Backup. Explicit downloads use separate storage. Local file and content sources play directly. Audio is selected from a valid download first, then a complete compatible cached stream, then an online source.

For upgrades from the old cache location, the app migrates the directory before opening it. A migration failure preserves the original files for a retry. A cached stream qualifies for offline playback only when its spans cover the verified length of the same compatible audio representation.

**Settings → Other Settings** shows storage use and lets you set the quota, optimize the cache or clear it. The shared audio and artwork quota defaults to 512 MiB, with 60 MiB allocated to artwork. You can raise it to 8 GiB. Eviction uses recency with a bounded preference for the openings of tracks. Clearing streamed audio preserves explicit downloads and library data.

When optional prefetch is enabled and conditions permit, WavTape reads ahead for the immediate next song. Prefetch follows network, storage and battery constraints and yields to active playback.
