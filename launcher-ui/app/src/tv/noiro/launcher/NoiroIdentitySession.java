package tv.noiro.launcher;

/** Serializes native account changes; late network results cannot replace a newer login. */
final class NoiroIdentitySession {
    interface Persistence {
        NoiroIdentityState load();
        void save(NoiroIdentityState state) throws Exception;
        void clear() throws Exception;
    }

    static final class Ticket {
        final long generation;
        final NoiroIdentityState owner;
        private Ticket(long generation, NoiroIdentityState owner) {
            this.generation = generation; this.owner = owner;
        }
    }

    private final Persistence persistence;
    private NoiroIdentityState state;
    private long generation;

    NoiroIdentitySession(Persistence persistence) {
        this.persistence = persistence;
        NoiroIdentityState restored = persistence.load();
        state = restored == null ? NoiroIdentityState.EMPTY : restored;
    }

    synchronized NoiroIdentityState current() { return state; }
    synchronized Ticket snapshot() { return new Ticket(generation, state); }

    synchronized Ticket beginLogin() {
        generation++;
        return snapshot();
    }

    synchronized boolean current(Ticket ticket) {
        return ticket != null && ticket.generation == generation
                && (ticket.owner == state || ticket.owner.sameSession(state));
    }

    synchronized void cancel(Ticket ticket) {
        if (current(ticket)) generation++;
    }

    synchronized boolean install(Ticket ticket, NoiroIdentityState next, long nowSeconds) throws Exception {
        if (!current(ticket)) return false;
        if (next == null || !next.valid(nowSeconds)) throw new IllegalArgumentException("invalid_session");
        persistence.save(next);
        state = next;
        generation++;
        return true;
    }

    synchronized boolean refresh(Ticket ticket, NoiroIdentityState next, long nowSeconds) throws Exception {
        if (!current(ticket)) return false;
        if (next == null || !next.valid(nowSeconds) || !ticket.owner.sameSession(next)
                || ticket.owner.expiresAt != next.expiresAt) throw new IllegalArgumentException("identity_mismatch");
        persistence.save(next);
        state = next;
        return true;
    }

    synchronized boolean clear(Ticket ticket) throws Exception {
        if (!current(ticket)) return false;
        // Memory is revoked even if storage is temporarily unavailable. The caller reports storage failure.
        state = NoiroIdentityState.EMPTY;
        generation++;
        persistence.clear();
        return true;
    }
}
