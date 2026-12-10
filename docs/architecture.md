# Architecture

## Components

1. Fabric client mod — receives a short-lived voice invitation through a private server action-bar directive. If local voice is enabled, it immediately opens a QUIC room session; if voice is disabled, it keeps the token pending for a later manual join. It captures microphone audio while push-to-talk is held, encodes Opus, and mixes incoming participants locally.
2. Minecraft world/module — owns player UUIDs and maps them to opaque, player-specific tokens. It creates and removes voice rooms through the management API and sends each token only to its intended player.
3. Just Voice Server — one standalone process exposing the authenticated HTTP management API and encrypted QUIC voice transport. It stores room and token state in RAM and relays compressed Opus packets only between peers in the same room.

No Minecraft server-side mod is required when the world integration can call the backend HTTP API and send private system action-bar messages.

## Trust boundaries and lifecycle

- World-to-backend management requests use HTTPS. Ordinary room and invitation operations use the `World-API-Key` header; owner registration and key-management operations use the private Bootstrap Key and `Owner-UUID`. Neither key is ever sent to player clients.
- The world API key remains in server-side world/module configuration and is never included in the Fabric client.
- Backend `POST /v1/tokens` issues a short-lived participant invitation token and peer metadata in server memory. Issuing that token does not create a QUIC connection, register a live peer, or add anyone to the room roster.
- The world module sends the opaque token only to its intended player in a private action-bar message. Receiving `@VOICE INVITE <token>` stores/replaces that invitation in client memory and immediately starts a QUIC join when local voice is enabled. If voice is disabled, the token remains pending.
- The client sends protocol opcode `0x01 JOIN` automatically after an invitation arrives while voice is enabled, or after the player explicitly runs `/justvoice join` or `/justvoice reconnect`. The participant becomes a room member only after the backend validates the token and replies with `0x02 JOINED`.
- `/justvoice leave` sends a QUIC LEAVE and closes the transport while retaining the invitation in memory. `@VOICE CLOSE` and leaving the Minecraft world also clear the invitation.
- The backend stores a SHA-256 digest of issued tokens in memory. A room deletion, token revocation, heartbeat expiry, or client leave closes an associated active voice session.
- The QUIC connection validates the server TLS certificate and hostname and negotiates ALPN `just-voice/2`.
- The client does not send Minecraft UUIDs. The voice roster contains only short-lived peer IDs and presentation metadata (nickname and color).
- `/justvoice off` is a local mute control: it stops capture and silences incoming playback but keeps existing QUIC room membership alive. `/justvoice on` resumes local audio and never joins a room by itself.

Leading spaces may be added before @VOICE; the client strips them before parsing. Recognized directives are canceled before display. This is visual concealment only: a modified client or packet/debug tool can still inspect the token. Use short-lived, player-specific tokens and revoke them promptly.

## Client commands

- `/justvoice join` — manually join the room using the pending invitation token, for example after receiving an invitation while voice was disabled or after `/justvoice leave`.
- `/justvoice leave` — leave the room but keep the pending token for a later join.
- `/justvoice on` and `/justvoice off` — enable or mute local capture/playback without changing existing room membership.
- `/justvoice reconnect` — force a new QUIC connection using the current in-memory invitation token.
- `/justvoice settings` — open audio device, gain, volume, and microphone icon settings.
- `/justvoice players` — open participant-specific volume and mute controls.
- `/justvoice list` — print the currently known room roster.

Temporary QUIC/network failures trigger automatic reconnect attempts after 1, 2, 4, 8, 15, and then 30 seconds, but only after an automatic or explicit join attempt has started a session. Retries continue while the Minecraft world connection remains active and local voice is enabled. An expired or revoked invitation stops retries because the world integration must issue a fresh token. Leaving the Minecraft world clears the in-memory token and cancels reconnect.

## World directives

The client mixin intercepts Minecraft's dedicated ClientboundSetActionBarTextPacket before vanilla renders it. Overlay-flagged system messages are accepted as a fallback. Player-authored chat messages are never accepted as voice directives:

- `@VOICE INVITE <token>` — save/replace the pending invitation and immediately start QUIC JOIN if local voice is enabled; otherwise keep the invitation pending without connecting.
- `/justvoice join` — open QUIC and authenticate using the pending invitation.
- `/justvoice leave` — close QUIC while retaining the invitation in memory.
- `@VOICE CLOSE` — stop audio, clear local credentials, and close the client session.

A marker delivered outside the action bar is discarded and never executed.

## QUIC transport

- QUIC ALPN: just-voice/2; QUIC DATAGRAM is required.
- 0x01 JOIN — ASCII invitation token.
- 0x02 JOINED — assigned 8-byte peer ID.
- 0x03 LEAVE — leave the current room.
- 0x04 ROSTER_REQUEST — request a roster snapshot.
- 0x05 PEER_PROFILE and 0x06 PEER_LEFT — live participant metadata and departure.
- 0x08 ROSTER_BEGIN, 0x09 ROSTER_ENTRY, 0x0A ROSTER_END — bracket a complete roster snapshot, keeping snapshot entries separate from live join events.
- 0x10 VOICE — uint32 sequence, uint32 timestamp, then an Opus frame.
- 0x11 VOICE_RELAY — 8-byte sender peer ID, sequence, timestamp, then the original Opus frame.
- 0x7F ERROR — server-side protocol or authorization error.

Integer fields use network byte order. The server relays Opus payloads unchanged; it does not decode or re-encode voice packets. QUIC PING keepalives are used while idle rather than sending synthetic audio.

## Audio and presentation

- Audio is mono, 48 kHz, with 20 ms Opus frames.
- The client uses OpenAL for microphone capture and speaker playback, and Concentus for Opus encoding/decoding.
- Capture is opened only while push-to-talk is held and local voice is enabled.
- Incoming audio has an independent Opus decoder per peer. Decoded PCM is mixed locally and passed through per-player mute/volume and master-volume controls.
- The HUD displays the selected microphone icon beside the hotbar and a compact list of recent speakers. A colored MIC marker is rendered above active speakers in third person.
- Audio preferences and per-player volume/mute choices are stored locally under config/just-voice/. Custom microphone PNGs are stored under config/just-voice/mic-icons/.

## Build and verification

The client targets Minecraft Java Edition 1.21.11, Fabric Loader 0.18.1, Fabric API 0.141.7+1.21.11, and Java 21. The build uses Fabric Loom 1.14.10 with Gradle 9.2.1. CI runs gradle --no-daemon build on pushes and pull requests. A live audio check requires a matching Just Voice Server using protocol v2.
