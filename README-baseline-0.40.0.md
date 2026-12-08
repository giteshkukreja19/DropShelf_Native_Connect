# DropShelf Connect 0.40.0 — modular UI integration kit

Based on 0.39.0, with Android unchanged. The existing main application integration has not been edited here. This package adds an authenticated versioned engine/UI API, native SwiftUI reference renderer, validation, and a release-side signed component packaging utility. See `integration/HOST-INTEGRATION.md` for the one-time host implementation and update/rollback contract.

**Do not run update.py on the integrated setup.** It builds the legacy standalone companion only, not the main app. Do not run two engines sharing the same state or peer port. Pass this ZIP to the DropShelf Main development chat for host wiring. Keep the existing working integrated 0.39.0 and Android 0.39.0 installed until the main host is updated and verified.

Production signed distribution, trusted public key provisioning, feed, atomic activation, health checks and rollback are not deployed by this kit. The signing tool uses an independently provided Ed25519 key; no private key is bundled. No Gboard or transfer changes.

## Local validation
Swift Foundation manifest decoder compiled and ran on Linux, rejecting incompatible versions, unknown host actions, missing engine-action confirmation and duplicate IDs. SwiftUI renderer syntax parsed (not macOS typechecked). Signed package tests used temporary Ed25519 keys and rejected a changed payload, wrong key, extra ZIP member and downgrade. Six focused live core tests passed (manifest authorization/action boundary, pause/queue, unpairing, interrupted resume, direct join, outgoing integrity). Android source byte-identical to 0.39.0; no Android build required. Full regression suite and integrated native host testing were not run.
