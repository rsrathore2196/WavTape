# Lyrics sources

Choose a source in the lyrics settings or use **Auto**. Auto favors verified syllable and word timing over line timing or plain text. WavTape matches providers’ results to the current recording and preserves the timing supplied by the source.

| Source | Supported lyrics |
| --- | --- |
| PaxSenix | Apple Music syllable timing |
| BetterLyrics | Word and syllable timing |
| BetterLyrics Portato | Karaoke timing |
| BiniLyrics | Karaoke and TTML |
| LyricsPlus | Syllable timing |
| PaxSenix Spotify | Spotify lyrics through PaxSenix |
| PaxSenix Musixmatch | Musixmatch lyrics through PaxSenix |
| Lrc.Red | TTML or line timing |
| Musixmatch | Word or line timing and plain text where available |
| KuGou | Timed karaoke lyrics |
| LrcLib | Line timing and plain text |
| Unison | Community timed lyrics and plain text |
| Genius | Plain text |

Builders can supply the optional `PAXSENIX_API_KEY` and `MUSIXMATCH_API_KEY` as Gradle properties or environment variables for the authenticated routes. These are compiled into the Android client. Use keys intended for client distribution.
