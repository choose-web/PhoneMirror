# PhoneMirror signaling protocol (starter)

All messages are JSON over WSS.

## Client -> server
- `{ "type": "create-room" }`
- `{ "type": "join-room", "roomId": "<short-lived-room-id>" }`
- `{ "type": "offer", "sdp": "..." }`
- `{ "type": "answer", "sdp": "..." }`
- `{ "type": "ice-candidate", "candidate": { ... } }`
- `{ "type": "session-request" }`
- `{ "type": "session-accepted" }`
- `{ "type": "session-rejected" }`
- `{ "type": "hangup" }`

## Server -> client
- `room-created`, `room-joined`
- `peer-joined`, `peer-left`
- relayed offer/answer/ice-candidate/session events
- `error`

Production requirements: authenticate every socket, authorize room membership, use expiring pairing tokens, validate payload schemas, rate-limit messages, restrict origins, and never treat possession of a room ID alone as sufficient authorization.
