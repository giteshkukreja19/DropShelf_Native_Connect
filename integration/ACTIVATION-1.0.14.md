# Engine readiness protocol — development candidate

Ownership: Sharing defines the engine protocol. Main owns production updater,
activation coordinator, renderer and shelf adapter. No production activation is
approved. Both installed clients continue to attach only to 0.42.0. The 0.43.0
candidate has never been released; its maintenance API now advertises version 2.
The signed package format, UI schema, admin API, peer protocol and state format
remain unchanged. Do not publish candidate bytes under a previously released
engine version.

## Candidate handshake

All routes require localhost admin bearer. After `/maintenance/begin` returns a
reservation, POST `/maintenance/prepare` with `{reservation}` to snapshot the
current lease roster. POST `/maintenance/ack` with `{reservation,client,pid}` only
after that client has stopped initiating work, completed local file/clipboard
operations and finished any host Wi-Fi transition. POST `/maintenance/readiness`
with `{reservation}` to inspect the result. The response contains `clients`
(array of client and pid), `acknowledged` (array of IDs), `allClientsReady`,
`unregisteredParent`, `expiresIn` and `activationAllowed` (always false).
A changed roster (including a lease expiry/rejoin), missing launcher lease,
wrong reservation or unrecognized client blocks readiness. Renewing an unchanged
lease does not invalidate readiness. Cancel with `/maintenance/cancel`; a
reservation also expires after 20 seconds, returning ordinary service to normal.
The shared admin bearer is not distinct authentication for each client; clients
must cooperate. An unregistered non-parent process cannot be enumerated. This
handshake is advisory, not a shutdown authorization or a durable lock.

## Before any real activation

Both clients must implement the agreed pause/ack lifecycle and use a common
verified engine selector. Main must prevent both legacy launchers from starting
an engine during handover. A production drain/stop mechanism that cannot expire
mid-handover is still required, together with a durable coordinator transaction,
verified package identity and authenticated health probe. The installed 0.42.0
engine does not support maintenance; its initial migration requires an explicit
fully offline transition with both clients and peers stopped, or another agreed
safe mechanism. Never stop it merely because a UI reports idle. No automatic
activation enabled. The local test stops only isolated test subprocesses, not a
real installed engine. It verifies 0.42 -> candidate -> 0.42 retains a trusted
pairing, certificate and received file/history. It does not prove safe live
activation, state rollback after arbitrary candidate writes, or production key
verification of a running process.

Tests: `python3 -m unittest discover -s tests -p test_activation_readiness.py -v`.
