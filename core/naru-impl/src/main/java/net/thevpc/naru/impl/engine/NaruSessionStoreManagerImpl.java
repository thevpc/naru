package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruSessionNameSource;
import net.thevpc.naru.api.agent.NaruSessionNames;
import net.thevpc.naru.api.agent.NaruVisibility;
import net.thevpc.naru.api.agent.NaruResourceInfo;
import net.thevpc.naru.api.agent.NaruSessionStoreManager;
import net.thevpc.naru.api.store.NaruSessionData;
import net.thevpc.naru.api.store.NaruSessionStore;
import net.thevpc.naru.api.store.NaruSessionScope;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NLiteral;
import net.thevpc.nuts.util.NStringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public class NaruSessionStoreManagerImpl implements NaruSessionStoreManager {
    /**
     * The session this catalog is reached through.
     * <p>
     * A back-reference on purpose, and it is what keeps the store honest: a lookup falls
     * back to the current session's own uuid and name, and purging or deleting the current
     * session resets it rather than leaving stale state behind. Everything else here is
     * pure disk access.
     */
    private final NaruSessionImpl adapter;

    public NaruSessionStoreManagerImpl(NaruSessionImpl adapter) {
        this.adapter = adapter;
    }

    @Override
    public NaruSessionStore sessionStore() {
        return adapter.rawSessionStore();
    }

    @Override
    public List<NaruResourceInfo> list() {
        List<NaruResourceInfo> a = new ArrayList<>();
        for (NPath p : sessionDir(false).list().stream().filter(new NonSnapshotSessionFolder()).collect(Collectors.toList())) {
            NaruResourceInfo s = NElementReader.ofTson().read(p.resolve("session.tson"), NaruResourceInfo.class);
            s.setVisibility(NaruVisibility.PRIVATE);
            a.add(s);
        }
        for (NPath p : sessionDir(true).list().stream().filter(new NonSnapshotSessionFolder()).collect(Collectors.toList())) {
            NaruResourceInfo s = NElementReader.ofTson().read(p.resolve("session.tson"), NaruResourceInfo.class);
            s.setVisibility(NaruVisibility.PUBLIC);
            a.add(s);
        }
        // newest first. A session file with no recorded modification instant is treated as
        // the oldest rather than allowed to blow up the whole listing: one odd file on disk
        // should not make /sessions unusable.
        a.sort((o1, o2) -> {
            Instant t1 = o1.getModificationInstant();
            Instant t2 = o2.getModificationInstant();
            if (t1 == null && t2 == null) {
                return 0;
            }
            if (t1 == null) {
                return 1;
            }
            if (t2 == null) {
                return -1;
            }
            return t2.compareTo(t1);
        });
        return a;
    }


    @Override
    public int purge() {
        int count = 0;
        for (NPath p : sessionDir(false).list().stream().filter(new NonSnapshotSessionFolder()).collect(Collectors.toList())) {
            p.deleteTree();
            count++;
        }
        for (NPath p : sessionDir(true).list().stream().filter(new NonSnapshotSessionFolder()).collect(Collectors.toList())) {
            p.deleteTree();
            count++;
        }
        adapter.reset(false);
        return count;
    }

    /**
     * Session storage is rooted at the workspace's store anchor, not at the session's
     * own directory: the catalog is workspace state, and {@code sessionDir} is the
     * directory the session is anchored <em>to</em>, never a storage path ingredient.
     */
    private NPath sessionDir(boolean publicSession) {
        NPath storeDir = adapter.storeAnchor().resolve(".naru");
        if (publicSession) {
            return storeDir.resolve("sessions/");
        }
            return storeDir.resolve("local/sessions/");
    }

    public String findByUuidOrName(String uuidOrName) {
        List<NaruResourceInfo> list = list();
        for (NaruResourceInfo s : list) {
            if (Objects.equals(s.getUuid(), uuidOrName)) {
                return s.getUuid();
            }
        }
        if (Objects.equals(adapter.uuid(), uuidOrName)) {
            return adapter.uuid();
        }

        for (NaruResourceInfo s : list) {
            if (Objects.equals(NStringUtils.strip(s.getName()), NStringUtils.strip(uuidOrName))) {
                return s.getUuid();
            }
        }
        if (Objects.equals(adapter.name(), uuidOrName)) {
            return adapter.uuid();
        }
        Integer index = NLiteral.of(uuidOrName).asInt().orNull();
        if (index != null) {
            if (index - 1 >= 0 && index - 1 < list.size()) {
                return list.get(index - 1).getUuid();
            }
        }
        return null;
    }

    public boolean delete(String uuid) {
        NPath a = sessionFile(uuid, true);
        boolean b = false;
        if (a.parent().exists()) {
            a.parent().deleteTree();
            b = true;
        }
        a = sessionFile(uuid, false);
        if (a.parent().exists()) {
            a.parent().deleteTree();
            b = true;
        }
        if (adapter.uuid().equals(uuid)) {
            // A desktop may hibernate (stop) the session before deleting its saved catalog
            // entry. The durable directory is already gone above; resetting a stopped adapter
            // would call ensureNotStopped() and turn a successful delete into an exception.
            if (adapter.isRunning()) {
                adapter.reset(false);
            }
            b = true;
        }
        return b;
    }

    @Override
    public boolean rename(String uuid, String name) {
        if (NBlankable.isBlank(uuid)) {
            return false;
        }
        if (adapter.uuid().equals(uuid)) {
            // the live session owns its own name; persist comes with it
            adapter.rename(name, NaruSessionNameSource.USER);
            return true;
        }
        NaruSessionScope scope = adapter.rawSessionStore().scopeOf(uuid).orNull();
        if (scope == null) {
            return false;
        }
        NaruSessionData data = adapter.rawSessionStore().loadData(uuid, scope).orNull();
        if (data == null) {
            return false;
        }
        // A catalog rename is a rename: the label is chosen by a person, so the source is
        // USER and not left at whatever the record carried. Setting one without the other
        // is how a manual name ends up eligible for automatic overwrite.
        data.name(NaruSessionNames.normalize(name));
        data.nameSource(NaruSessionNameSource.USER);
        data.modificationInstant(Instant.now());
        adapter.rawSessionStore().compareAndSetData(data, scope, data.version());
        return true;
    }

    @Override
    public boolean setVisibility(String uuid, NaruVisibility visibility) {
        if (NBlankable.isBlank(uuid) || visibility == null) {
            return false;
        }
        NaruSessionScope target = visibility == NaruVisibility.PUBLIC
                ? NaruSessionScope.PUBLIC : NaruSessionScope.PRIVATE;
        if (adapter.uuid().equals(uuid)) {
            adapter.setVisibility(visibility);
            adapter.save();
            return true;
        }
        NaruSessionScope scope = adapter.rawSessionStore().scopeOf(uuid).orNull();
        if (scope == null) {
            return false;
        }
        if (scope != target) {
            adapter.rawSessionStore().move(uuid, scope, target);
        }
        // bump the modification time so the catalog re-sorts around the change
        NaruSessionData data = adapter.rawSessionStore().loadData(uuid, target).orNull();
        if (data != null) {
            data.modificationInstant(Instant.now());
            adapter.rawSessionStore().saveData(data, target);
        }
        return true;
    }

    private NPath sessionFile(String uuid, boolean publicSession) {
        return sessionDir(publicSession).resolve(uuid).resolve("session.tson");
    }

    /**
     * A directory is a saved session only if it holds a {@code session.tson}.
     * <p>
     * The snapshot exclusion is for directories written by older layouts, which kept the
     * working snapshot at {@code .naru/local/sessions/snapshot} as a sibling of the real
     * session folders. It is harmless to keep now that scratch state lives outside
     * this folder.
     */
    private static class NonSnapshotSessionFolder implements Predicate<NPath> {
        @Override
        public boolean test(NPath x) {
            return !x.name().equalsIgnoreCase("snapshot")
                    && x.resolve("session.tson").exists();
        }
    }
}
