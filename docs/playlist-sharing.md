# Share and import playlists

Open a playlist and tap **Share Playlist**. Use **WavTape playlist file** to keep track order and duplicates. A smart playlist can include both its rules and the current list, or just its rules. **Readable track list** shares names and artists through the Android share sheet. **M3U8** exports compatible public Internet Archive audio links. Local media and private or signed streaming URLs are excluded from that format.

Open a `.wavtape` attachment directly if the file provider retains its WavTape content type. For generic attachments, use **Library → Import → Open file**. Check the name and tracks in the preview before importing. Importing a smart playlist as a smart playlist applies its rules to the recipient’s own library. Static import resolves public recordings or an unambiguous, compatible file already in the recipient’s authorized library. It reports unavailable entries.

Playlist files are limited to 2 MiB and 1,000 track entries. They contain public catalogue references and optional public artwork. They exclude device storage paths, audio URLs with credentials, and listening history. The recipient’s playlist is an independent local copy.

For generic file attachments, WavTape checks for a `.wavtape` filename supplied by the sending provider and validates the contents before showing a preview. Providers that hide the filename or do not grant document access can require the in-app file picker. Unavailable recordings remain at their original positions as pending entries. Use **Retry** on one row or **Retry pending tracks** to check them together. Pending entries are skipped by playlist playback until their catalogue matches are verified.
