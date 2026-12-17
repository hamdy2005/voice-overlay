# Token server (LiveKit)

Small server that mints short-lived LiveKit join tokens. Holds the LiveKit API key/secret
server-side only; never in the app.

The exact contract the Android client expects is in ../TOKEN-ENDPOINT.md:
POST {room, name} returns {token, url}.

Not deployed from here: deployment and keys are Hamdy's step.
