# Build notes

## What changed in this pass

1. Real audio on the mesh path: `PeerConnectionFactory` is now built with a
   `JavaAudioDeviceModule` using `USAGE_MEDIA` + `CONTENT_TYPE_SPEECH`, the microphone track is
   added to every peer connection, and the remote audio track is kept enabled so the audio device
   plays it.
2. Rooms of four: `MeshTransport` holds `Map<peerId, PeerConnection>` (plus `Map<peerId, AudioTrack>`)
   instead of a single connection, so three peers stay live in a room of four.
3. `MainActivity` starts `VoiceService` with `startForegroundService` before the first join and
   stops it on leave.
4. Worker keeps the room roster in Durable Object storage (SQLite-backed), rebuilds it after
   hibernation, routes messages to a specific peer, and caps a room at four.
5. Build files: `gradlew`, `gradle/wrapper/gradle-wrapper.jar`, `gradle.properties`, app icon
   (adaptive, vector), `strings.xml`, `colors.xml`.
6. LiveKit is now the primary voice path (`TransportKind.LIVEKIT`), mesh stays as the fallback.

## Verified against the published artifacts

- `org.webrtc:google-webrtc:1.0.32006` is **not resolvable** on Maven Central (the POM returns 404).
  Replaced with `io.github.webrtc-sdk:android:150.7871.10` (exists on Maven Central, minSdk 21).
- Every WebRTC call used here was checked against that AAR's class files:
  `JavaAudioDeviceModule.Builder.setAudioAttributes(AudioAttributes)`,
  `PeerConnectionFactory.Builder.setAudioDeviceModule(AudioDeviceModule)`,
  `PeerConnection.addTrack(MediaStreamTrack, List<String>)`, `restartIce()`,
  `createPeerConnection(RTCConfiguration, Observer)`, and the exact `PeerConnection.Observer`
  signatures (the abstract ones are all implemented, `onTrack` is the default method used for
  remote audio).
- `io.livekit:livekit-android:2.32.0` exists on Maven Central; `LiveKit.create(Context)`,
  `Room.connect(url, token)` (suspend), `Room.disconnect()`,
  `LocalParticipant.setMicrophoneEnabled(Boolean)` (suspend), `Room.events.events` (SharedFlow),
  and `RoomEvent.ParticipantConnected / ParticipantDisconnected / Disconnected` were checked in
  that AAR.
- `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1` exists on Maven Central.
- `gradlew` and `gradle-wrapper.jar` are the Gradle 8.7 wrapper files from the gradle/gradle
  repository at tag v8.7.0.

## Not verified (no JDK, Android SDK or Gradle in this environment)

- Nothing was compiled or run. The first real compile happens in the build pipeline.
- AGP 8.5.2 + Gradle 8.7 + JDK 17 is the assumed toolchain; the pipeline needs JDK 17.
- `io.livekit:livekit-android:2.32.0` pulls its own WebRTC artifact. Having both LiveKit's WebRTC
  and `io.github.webrtc-sdk:android` on the classpath can collide on duplicate `org.webrtc`
  classes. If the build reports duplicate classes, drop the `io.github.webrtc-sdk` line and the
  mesh fallback, or exclude the duplicate module. This is the most likely build failure.
- LiveKit events were only checked for the three event classes used; speaking-level UI is not wired.
- Runtime audio behaviour (echo cancellation, noise suppression, USAGE_MEDIA playout mixing with
  game audio, EMUI battery killing the service) can only be tested on the phone.
- The token endpoint is a placeholder URL; joins fail until the real one is deployed.
- The overlay button, EMUI setup screens, chat, canned messages and invites are still to do; this
  pass only covers the proof screen plus the fixes above.
