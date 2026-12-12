# Collaborative playlists

WavTape can keep a local playlist synchronized with an optional collaboration server. Ordinary and smart playlists work independently of the server. A collaborative playlist exchanges public YouTube Music and JioSaavn recording IDs, titles, artists, and member display names. The protocol excludes audio, artwork URLs, local file information, streaming URLs, and provider credentials. Playback resolves the recordings through the receiving device’s usual providers and permissions.

## Deploy a server

Run the source in `server/collaboration/service.py` with Python 3.10 or later. It uses SQLite and the Python standard library. No provider keys are needed.

```sh
python3 server/collaboration/service.py --database /var/lib/wavtape/collaboration.sqlite --port 8765
```

Run it as an unprivileged service account with a private persistent database directory. Put an HTTPS reverse proxy with a trusted certificate in front of `127.0.0.1:8765`. Route `/v1/` to the service, retain the Authorization header, turn off request-body logging, and allow request bodies up to 1.5 MiB. The app expects the HTTPS origin without a path and rejects redirects. Use one service instance for a given SQLite database and back up the database as private service data. The service applies bounded workers and basic request limits. The operator can restrict transport access to their group at the proxy.

## Start a collaboration

1. Open an ordinary playlist and tap **Collaborate**. Enter the server’s HTTPS origin and your display name, then enable collaboration. Use an ordinary empty playlist to start a new shared list. An existing playlist must contain supported public recordings.
2. Generate an editor or viewer invitation. Share the code and server origin with the intended participant. A new invitation revokes the prior code and expires after 24 hours.
3. The participant taps **Join collaborative playlist** in Library, enters the same server origin and their display name, then enters the invitation code.
4. Use the existing Add to Playlist action to add tracks. Editors and owners can remove tracks and move them up or down using the track menu. The owner can change member roles, revoke access, and disable collaboration from the playlist’s collaboration dialog.

The app stores a device credential in encrypted storage outside backups. Reinstalling or clearing app data loses that identity. The owner should protect the device that created the playlist. Portable backups carry the ordinary playlist snapshot and exclude credentials, membership, invitation codes, and pending edits. Joining again requires a valid invitation.

Room stores pending changes on-device. The server acknowledges edits by participant and sequence, applies each batch atomically, and serializes concurrent moves against the latest order. A move whose target was removed places the track at the end. Successful retries are idempotent. If access is revoked, the existing local snapshot stays available and queued edits stop synchronizing. Devices can keep a local copy through the collaboration dialog.
