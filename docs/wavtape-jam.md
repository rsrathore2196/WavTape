# WavTape Jam — Listen Together

WavTape Jam lets people listen in a shared room with synchronized playback, a shared queue, and room chat.

## Before joining

- Install a compatible WavTape version on each device.
- Make sure each device has an active internet connection.
- Each participant resolves shared tracks through their own configured WavTape playback sources. The same recording must be available to each listener for everyone to hear it.

## Create a room

1. Open WavTape Jam from the Home screen shortcut or the Jam entry in Settings.
2. Choose the option to create a room.
3. Share the room's six-character code or invitation link with the people you want to invite.
4. Keep the room open while the group listens.

Rooms support up to **5 participants in total, including the host**.

## Join a room

1. Open WavTape Jam.
2. Enter the six-character room code, or open a valid invitation link.
3. Join the room and wait for its current session state to synchronize.

If a shared track is unavailable through your configured sources or in your region, it may not play on your device even when it is available to the host.

## Roles and control modes

WavTape Jam supports three room roles:

| Role | Typical permissions |
| --- | --- |
| **Host** | Owns the room and manages room settings, roles, invitations, and room closure. |
| **Co-host** | Helps manage playback, the shared queue, and participants. |
| **Guest / Participant** | Participates in the session and can use the controls allowed by the selected room mode. |

The host can choose between:

- **Host Only:** Playback and queue management are limited to the host and co-hosts.
- **Collaborative:** All participants can use the shared playback and queue controls.

Permission checks also apply to supported Android MediaSession controls, such as notification and lock-screen actions.

## Shared queue and chat

- The shared queue supports up to **100 tracks**.
- Room chat keeps up to **50 messages** of history.
- A chat message can contain up to **500 characters**.
- Available queue actions include adding tracks, playing next, removing, reordering, and clearing items, subject to the participant's role and room mode.

## Playback synchronization

Jam coordinates track changes, play/pause, seeking, and other supported playback actions using scheduled session updates, drift detection, and correction. Each device continues to use its own WavTape playback pipeline and its own resolved stream.

This means Jam synchronizes the listening session, not a shared audio stream. It does not relay one participant's audio URL or credentials to everyone else.

## Leaving a room and restoring playback

WavTape saves the normal playback context before a Jam session takes over. When you leave, are removed, or the room closes or expires, WavTape attempts to restore your previous queue and playback state, including the current track and position and relevant repeat/shuffle settings.

## Important limitations

- **Local-only tracks cannot be shared.** A track that exists only as a local file on one device cannot be resolved by the other participants. Jam blocks local-only tracks rather than sharing private file paths or URIs.
- **Availability can differ.** Participants may use different providers, accounts, subscriptions, or regions. A track available to one person may be unavailable to another.
- **Internet connectivity is required.** Brief network interruptions can pause or desynchronize a participant while the app reconnects and reconciles the room state.
- **Device output differs.** Each participant hears audio through their own device and output route. Differences in device, DAC, Bluetooth, and audio configuration can affect the listening experience.

## Privacy and shared data

Jam exchanges the session information needed to identify tracks and coordinate the room. It does not need to transmit a participant's local file path, private audio URI, provider cookies, or provider credentials for another participant to resolve a track.

See the [Privacy Policy](privacy-policy.md) for the app's broader data-handling details.

## Troubleshooting

**The room code or invitation does not work**

Check that the room is still active, that the code or link is current, and that the room has not reached its participant limit. Ask the host to share a current invitation.

**A track plays for the host but not for me**

Each participant resolves the track independently. Check your own playback sources, account access, network, and regional availability.

**Playback briefly pauses or falls out of sync**

Check the network connection on the affected device and allow the app to reconnect and reconcile the room state. If the issue continues, leave and rejoin the room.

**I cannot control playback**

The host may have selected Host Only mode, or your room role may not have permission for that action. Ask the host to review the room mode and participant roles.

For general help, use the [WavTape discussion group](https://t.me/WavTapeDiscussion).
