# Shared selection and rollback reference (1.0.13 development)

The journal reference is intentionally an isolated simulation, not an activation implementation. It does not touch real pairing, app, engine or shared state directories. The current signed format and maintenance candidate are unchanged. Both clients still use 0.42.0; activation remains disabled.

The future Main-owned coordinator must hold a cross-process lock through each transition, persist the journal atomically, preserve the last known-good active identity, and maintain an independent highest-accepted version floor. A verified identity consists of engine version and signed metadata SHA-256. Staging cannot switch the active pointer. A transaction must require authenticated client readiness and an engine-side drain gate, not a UI idle flag. A candidate is committed only after verified startup and authenticated health checks match the expected signed identity. On interruption before commit, recover the previous identity; never overwrite current pairing/history data. A failed candidate's version remains consumed in this model: a subsequent attempt requires a newer version. This conservative policy avoids reusing different bytes under an accepted version. A production retry policy may be separately specified for identical verified payloads.

The simulation exercises those metadata transitions only. It deliberately does not implement production package verification (use the existing pinned verifier), real client readiness, stop/start, state migration, live health probes or process recovery. Those are prerequisites before a coordinated activation handoff is ready. No changes required in Main for this development milestone.

Test: `python3 -m unittest discover -s tests -p test_selection_journal.py -v`.
