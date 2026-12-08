# Connect 0.43.0 — development candidate, not an activation contract

Ownership: Connect project owns the engine, peer protocol, UI schema/manifest,
actions, pairing, Android and standalone client. Main implements only a generic
native host renderer, verified component loader, activation coordinator and shelf
adapter. Other hosts can implement the same authenticated contract; no automatic
embedding in arbitrary apps is implied. No host-specific feature fork.

0.43.0 adds maintenanceAPI=1 to authenticated `/component/info`. Existing admin,
peer, state and UI schema versions remain 1. The exact 0.42.0 engine and manifest
are retained in core/compat for the current installed Mac build; 0.43.0 is run
only against isolated test state until both hosts have agreed on version selection
and activation. The normal Mac installer still bundles 0.42.0; publication is
blocked. Do not install or activate this candidate in Main.

All maintenance routes are localhost admin-only, with the current engine bearer.

- GET /maintenance/status: {reserved:bool,inFlight:int,expiresIn:int,activationAllowed:false}.
- POST /maintenance/begin, body {}: when idle, returns {reservation:string,expiresIn:20,activationAllowed:false}; otherwise 409. Do not log reservation.
- POST /maintenance/cancel, body {reservation:string}: cancels only the current matching reservation, returns {ok:true}; invalid or expired reservation returns 409.

Reservation atomically excludes ordinary requests from admission through response,
and refuses when uploads, outgoing offers, temporary pairing sessions, pairing
requests/invites, volatile clipboard deliveries or known Direct Wi-Fi transition
requests are pending. Existing hidden/stalled partial uploads remain on disk.
All ordinary requests (including heartbeat) receive 503 while reserved; clients
should retry after the reservation ends, without replaying non-idempotent actions.
Authenticated status, manifest, component info and client lease endpoints remain
available. Reservation expires automatically after 20 seconds (checked on next
request); no renewal, stop, restart or activate endpoint exists. This is a test
primitive only, not a complete drain/commit protocol. A 503 is not unpairing.

Host integration remains unchanged for 0.42.0. No Main changes required for this
milestone. Future work must add a shared version selector and cross-process
activation lock/journal, explicit client readiness (including in-progress host
Wi-Fi switches), durable state and rollback, verified payload selection, and
bounded handover. The 20-second gate cannot be used as proof of safe shutdown;
activationAllowed is deliberately always false. Do not terminate the engine based
on this status. Temporary sessions must finish or expire before maintenance.

Local candidate test: `python3 -m unittest discover -s tests -p test_maintenance.py -v`.
The existing peer transport tests can run against the candidate using isolated
state. No production signing or remote release is needed for these tests.
