# Token endpoint contract (client side)

The Android app does not hold any LiveKit secret. It asks our endpoint for a short-lived
join token for a room code, then connects to LiveKit Cloud with it.

- LiveKit URL the app connects to: `wss://hamdy-voice-app-f2x1o730.livekit.cloud`
  (also `BuildConfig.LIVEKIT_URL` in `android/app/build.gradle.kts`).
- Token endpoint URL: `BuildConfig.TOKEN_ENDPOINT`, currently a placeholder
  (`https://voice-room-token.example.workers.dev/token`). One line to change when it is deployed.

## Request

```
POST <TOKEN_ENDPOINT>
Content-Type: application/json

{"room":"ABCD","name":"لاعب"}
```

- `room`: 4 to 6 characters, `A-Z0-9`, uppercase. It is the LiveKit room name.
- `name`: display name, free text, max 40 characters.

## Response

```
200 OK
Content-Type: application/json

{"token":"<livekit jwt>","url":"wss://hamdy-voice-app-f2x1o730.livekit.cloud"}
```

- `token` is required.
- `url` is optional. The app falls back to the built-in LiveKit URL when it is missing.

Errors: any non-2xx is shown to the user as a join failure; the body text is included in
the message. Suggested codes: `400` bad body or bad room code, `409` room full,
`429` rate limited, `500` server error.

## What the token must contain

- `identity`: unique per participant. The server picks it (random per join is fine).
- `room`: the room code from the request.
- `ttl`: short, around 10 minutes. LiveKit keeps an established connection alive after
  the token expires; the token only gates the join.
- audio publish allowed, video not needed.

## Client behaviour

1. `POST` the room code and name.
2. `Room.connect(url, token)` with the LiveKit Android SDK.
3. Publish the microphone (`localParticipant.setMicrophoneEnabled(true)`).
4. `disconnect()` on leave.

No retries are made by the client on a failed token call: the user sees the error and can
tap join again.
