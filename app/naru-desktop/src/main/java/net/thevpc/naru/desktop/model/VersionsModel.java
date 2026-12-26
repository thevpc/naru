package net.thevpc.naru.desktop.model;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.store.NaruRestoreResult;
import net.thevpc.naru.api.store.NaruSessionVersionStore;
import net.thevpc.naru.api.store.NaruVersionPolicy;
import net.thevpc.naru.api.store.NaruVersionRef;
import net.thevpc.naru.desktop.util.EDT;

import java.util.ArrayList;
import java.util.List;

/**
 * The committed-version history of the desktop's bound session (plan Phase 3, versions/diff).
 *
 * <p>{@link #attach}, {@link #detach} and {@link #refresh} are EDT-confined and project the
 * session's {@link NaruSessionVersionStore} list/HEAD into immutable snapshots. Commit, label,
 * restore, diff and gc are blocking engine/store operations meant to be called from a worker; they
 * return their outcome and leave model state untouched, so the pane calls {@link #refresh()} on the
 * EDT when the worker finishes.
 */
public final class VersionsModel {

    public interface Listener {
        void versionsChanged();
    }

    private final List<Listener> listeners = new ArrayList<>();
    private volatile NaruSession session;
    private List<NaruVersionRef> versions = List.of();
    private NaruVersionRef head;
    private boolean attached;

    /**
     * Bind to the live session whose version history this model projects, or null to detach.
     * Re-attaching the same session refreshes the list.
     */
    public void attach(NaruSession next) {
        EDT.check("VersionsModel.attach");
        if (this.session == next && attached) {
            refresh();
            return;
        }
        this.session = next;
        this.attached = next != null;
        reload(true);
    }

    /** Clear the projection when the window closes. */
    public void detach() {
        EDT.check("VersionsModel.detach");
        boolean changed = attached || !versions.isEmpty() || head != null;
        session = null;
        attached = false;
        versions = List.of();
        head = null;
        if (changed) {
            fire();
        }
    }

    /** Re-read the version list and HEAD from the bound session's store. */
    public void refresh() {
        EDT.check("VersionsModel.refresh");
        reload(true);
    }

    private void reload(boolean fire) {
        NaruSession s = session;
        List<NaruVersionRef> next = List.of();
        NaruVersionRef nextHead = null;
        if (s != null) {
            try {
                NaruSessionVersionStore store = s.versionStore();
                List<NaruVersionRef> list = store.list();
                next = list == null ? List.of() : List.copyOf(list);
                nextHead = store.head().orNull();
            } catch (RuntimeException ignored) {
                // a stopped or unavailable store reads as an empty history, never as a broken window
            }
        }
        versions = next;
        head = nextHead;
        if (fire) {
            fire();
        }
    }

    // ── reads ─────────────────────────────────────────────────────────────────

    public boolean isAttached() {
        return attached;
    }

    /** Newest first, as the bound store lists them. */
    public List<NaruVersionRef> versions() {
        return versions;
    }

    public NaruVersionRef head() {
        return head;
    }

    public NaruVersionRef find(long seq) {
        for (NaruVersionRef v : versions) {
            if (v.seq() == seq) {
                return v;
            }
        }
        return null;
    }

    // ── blocking actions (call from a worker; refresh on EDT afterwards) ──────

    /**
     * Save the session's current state (needed for a session that has never been saved) and commit
     * it as a version. An unchanged state returns the existing version per the store contract.
     */
    public NaruVersionRef commit(String reason, String label) {
        NaruSession s = requireSession();
        s.save();
        return s.versionStore().commit(reason, label);
    }

    public NaruVersionRef label(String seqOrLabel, String label) {
        return requireSession().versionStore().label(seqOrLabel, label);
    }

    public NaruRestoreResult restore(String seqOrLabel) {
        return requireSession().versionStore().restore(seqOrLabel);
    }

    public NaruRestoreResult.Diff diff(String from, String to) {
        return requireSession().versionStore().diff(from, to);
    }

    public NaruSessionVersionStore.NaruGcResult gc() {
        return requireSession().versionStore().gc(NaruVersionPolicy.defaults());
    }

    private NaruSession requireSession() {
        NaruSession s = session;
        if (s == null) {
            throw new IllegalStateException("no session is attached to the version history");
        }
        return s;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void fire() {
        for (Listener listener : new ArrayList<>(listeners)) {
            listener.versionsChanged();
        }
    }
}
