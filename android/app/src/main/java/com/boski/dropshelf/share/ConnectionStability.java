package com.boski.dropshelf.share;
/** Pairing-scoped observation fence. Call under ConnectionPolicy's monitor.
 * Elapsed realtime is process-local ordering evidence, not a wall-clock or server nonce.
 * A newly bound session never inherits a remote pause or an earlier response. */
final class ConnectionStability {
    private String owner = "";
    private long floor = -1, last = -1;
    boolean bind(String key, long now) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("Missing pairing identity");
        if (owner.equals(key)) return false;
        owner = key; floor = now; last = -1; return true;
    }
    void reset(long now) { owner = ""; floor = now; last = -1; }
    boolean accepts(String key, long started, long now) {
        if (key == null || key.isEmpty() || !owner.equals(key) || started < floor || started <= last || started > now) return false;
        last = started; return true;
    }
    boolean owns(String key) { return key != null && !key.isEmpty() && owner.equals(key); }
}
