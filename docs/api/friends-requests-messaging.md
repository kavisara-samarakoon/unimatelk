# Friends, Match Requests & Messaging API Contract

Use the routes below for the React client. Each route requires a valid Spring Security session for an active account. Use same-origin requests with the session cookie. For POST, PUT and DELETE, call `GET /api/csrf` and send its `headerName` and `token` as a request header. On authentication or logout, fetch a new CSRF token. Google and local sessions use the same API authorization.

## Friends

**`GET /api/friends`** returns a list of `{ id, name, picture, role, status }`. The `picture` field can be null. Account email is private. Peers can see a separately configured contact email through Public Profile when the owner has granted access. A friend is the other participant in an accepted request. Each friend appears once. Accounts hidden by a block in either direction or an inactive status are omitted. There is no separate friend creation or removal endpoint. Blocking via `POST /api/safety/block/{userId}` suppresses the relationship without deleting the accepted request or its messages. `DELETE /api/safety/block/{userId}` removes the caller’s block.

## Roommate and friend requests

| Route | Behavior |
| --- | --- |
| `POST /api/requests/{toUserId}` | Requires JSON `{"purpose":"ROOMMATE"}` or `{"purpose":"SOCIAL"}`. Sends a request or returns an existing pending or accepted request of the same purpose. A reciprocal send leaves the existing request pending for its recipient to accept. |
| `GET /api/requests/incoming` | Returns the caller’s pending received requests with available peers. |
| `GET /api/requests/outgoing` | Returns the caller’s pending sent requests with available peers. |
| `POST /api/requests/{requestId}/accept` | Only the recipient can accept a typed pending request. Omit the body. Only the persisted purpose governs acceptance. Acceptance and creation or reuse of the pair’s conversation commit together. |
| `POST /api/requests/{requestId}/reject` | Only the recipient can reject a pending request. |
| `DELETE /api/requests/{requestId}` | Only the sender can cancel a pending request. |

Request responses use `{ id, fromUserId, fromName, fromPicture, toUserId, toName, purpose, status, createdAt }`. Status values are `PENDING`, `ACCEPTED`, `REJECTED`, and `CANCELLED`.

- Both participants must declare the same supported gender to create or accept a `ROOMMATE` request. The server checks current profile data at both transitions. `SOCIAL` requests have no gender restriction and use the existing availability, blocking, session and CSRF checks. A friend connection does not confer roommate eligibility.
- Both participants must be seeking to create, reopen or accept a `ROOMMATE` request. A pause conflict returns `409`. Pausing leaves pending rows in place and preserves decline and cancellation. An incoming roommate card sets `roommateAcceptancePaused` when acceptance is unavailable due to a pause. The flag gives no participant-specific availability value. Accepted connections and `SOCIAL` requests remain independent of roommate availability.
- A pair has at most one active connection workflow. Starting another purpose while a request is pending or a connection is accepted returns `400`. A subsequent send in the same direction can reopen a rejected or cancelled request of that same purpose. After a pending request is closed, sending a different purpose creates a separate record and preserves the earlier one.
- A null purpose means the request predates typed connections. Accepted historical relationships keep existing friendship, messaging and privacy behavior. A historical pending request may be rejected by its recipient or cancelled by its sender. Its acceptance returns `400`. Submit a new explicitly typed request after closing it.
- Missing or invalid purpose, self-requests, unavailable peers, ineligible roommate requests, and invalid transitions return `400`. Actions owned by another participant return `403`. If a repeated accept gets `400` after another device accepted it, refresh friends and rooms.
- A request write that remains blocked by database deadlocks after bounded retries returns `503` with a message inviting the caller to try again.

## Rooms & message history

- **`GET /api/chat/rooms`** returns `{ roomId, otherUserId, otherName, otherPicture, lastMessage, lastAt, unreadCount }[]`. The count includes only incoming messages the requesting member has yet to acknowledge. An empty conversation has count zero and null `lastMessage` and `lastAt`. An image preview is `"[Image]"`.
- **`GET /api/chat/rooms/{roomId}/messages?page=0&size=30`** returns `{ items, page, size, total }`. The server returns newest first, ordered by `createdAt` then `id`, both descending. Reverse a page for chronological display. Page starts at zero. Size outside 1–100 defaults to 30. Use message IDs to deduplicate when combining history with live events.
- A message is `{ id, roomId, senderUserId, senderName, type, content, attachmentUrl, createdAt }`. Text messages use `type: "TEXT"` and have no attachment. Image messages use `type: "IMAGE"` and carry a protected attachment URL.
- **`POST /api/chat/rooms/{roomId}/messages`** accepts `{ "content": "Hello" }` from an authenticated room member with a valid CSRF token. After the transaction commits, it returns `201` with the saved canonical message. The same record is published to the existing room topic for live clients. Match the notification and response by canonical message ID when rendering. A lost HTTP response leaves the submission uncertain, even if history contains identical text. Do not automatically repeat the POST. Two intentional posts of the same text create separate records.
- The caller must be a conversation member. Both accounts must be active and neither may block the other. Inaccessible rooms are omitted from the inbox. Their history and attachments return `403`.
- **`POST /api/chat/rooms/{roomId}/read`** requires a session and CSRF. Send `{ "messageIds": [123, 124] }` with 1–100 positive IDs of incoming messages from the specified room. It returns `204` once all listed messages are acknowledged for the acting member. Repeated and overlapping batches are idempotent. Invalid IDs, outgoing IDs and cross-room IDs return `400` without changing any read state. Room access denials return `403`. No room or history GET changes read state.
- The modern thread acknowledges incoming bubbles intersecting its scroll viewport after successful history load while the document is visible and focused. Hidden threads and unseen pages retain their unread messages. The modern inbox reconciles with the server after STOMP events, reconnect, focus and a periodic visible-page refresh. The legacy chat can continue loading and sending messages using its existing contracts and does not acknowledge unread state.

## Real-time text & images

1. Open same-origin SockJS at `/ws` with the authenticated session cookie and send STOMP CONNECT. A native WebSocket transport is also available at `/ws/websocket`.
2. Subscribe to `/topic/rooms/{roomId}`. Send JSON `{ "content": "Hello" }` to `/app/chat.send/{roomId}`. The server uses the session for sender identity, trims text, and accepts at most 2,000 characters. Direct SEND to broker topics is rejected.
3. The topic delivers persisted message DTOs. Concurrent sends can reach the client in a different order from history. Use `createdAt` and `id` to reconcile them. On reconnect, resubscribe and refresh history. A block, account suspension, or credential change invalidates room operations. Logout or servlet session expiry revokes the session and its socket association. Treat a STOMP rejection or closed socket as a signal to refresh authentication and available rooms.
4. To send an image, POST multipart `file` to `/api/chat/rooms/{roomId}/image` with the CSRF header. PNG, JPEG and WebP are supported, up to 5 MiB, a maximum of 16,384 pixels per dimension, and up to 40 million decoded pixels. The reply is a message DTO. The topic event is sent after commit, so deduplicate the reply and event by ID.
5. Use same-origin credentials for GET or HEAD of `attachmentUrl`. The server requires an accessible conversation and a matching stored image-message reference. Files are private and returned with `Cache-Control: no-store`.

Unauthenticated API requests return `401`. Inactive sessions, failed CSRF checks, and inaccessible conversation reads return `403`. Malformed input and unsupported or excessive images can return `400` or `413`. Existing request cancellation and block endpoints remain supported. There is no alternate room creation endpoint or REST text-send endpoint.
