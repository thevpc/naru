package net.thevpc.naru.ext.budget;

import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruAgentExtension;
import net.thevpc.naru.ext.budget.store.NaruFileBudgetStore;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.io.NPathOption;

/**
 * The project-level half of budget: one transaction store and one price table, shared by
 * every session the agent hosts.
 *
 * <p>Spend is persisted here and only here. A session owns no transactions — it adds
 * labels to them — so a reloaded session sees the project's spend rather than starting
 * from zero, which is the point: the number in {@code /budget} is what the project has
 * cost, not what this JVM run cost.
 *
 * <p>Owned by the {@link NaruWorkspace} and created lazily once per agent (see
 * {@link NaruAgentExtension}). Both the store and the price table are created against the
 * agent's project directory; if that directory changes, {@link #store()} and
 * {@link #pricesFile()} re-resolve against the new one.
 */
public class NaruBudgetAgentExtension implements NaruAgentExtension {

    public static final String NAME = "budget";

    /** Prices live with the project config: shareable, one per project. */
    static final String PRICES_PATH = ".naru/config/budget-prices.tson";
    /** Transactions live under local: private, gitignorable, machine-local. */
    static final String STORE_PATH = ".naru/local/budget";
    /** Caps are project policy, next to prices. */
    static final String CAPS_PATH = ".naru/config/budget-caps.tson";

    private NaruWorkspace agent;
    private NPath openedProjectDir;
    private NaruFileBudgetStore store;
    private final NaruBudgetPriceTable priceTable = new NaruBudgetPriceTable();
    private boolean pricesLoaded;
    private boolean loadingPrices;
    private final java.util.Map<String, NaruBudgetCap> caps = new java.util.LinkedHashMap<>();
    private boolean capsLoaded;

    public NaruBudgetAgentExtension() {
        // every mutation of the shared table is persisted, so `price set` survives a
        // restart without the directive having to remember to save
        priceTable.onChange(this::savePrices);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void open(NaruWorkspace agent) {
        this.agent = agent;
    }

    /** The shared, project-level price table. */
    public NaruBudgetPriceTable priceTable() {
        ensurePricesLoaded();
        return priceTable;
    }

    /** The shared, project-level transaction store. */
    public synchronized NaruFileBudgetStore store() {
        NPath dir = projectDir();
        if (store == null || !dir.equals(openedProjectDir)) {
            openedProjectDir = dir;
            store = new NaruFileBudgetStore(dir.resolve(STORE_PATH));
        }
        return store;
    }

    // ── price persistence ────────────────────────────────────────────────────

    private synchronized void ensurePricesLoaded() {
        if (pricesLoaded) {
            return;
        }
        pricesLoaded = true;
        NPath file = pricesFile();
        if (!file.exists()) {
            return;
        }
        loadingPrices = true;
        try {
            NElement e = NElementReader.ofTson().read(file.readString());
            NaruBudgetPriceTable loaded = NaruBudgetPriceTable.ofElement(e);
            for (var entry : loaded.entries().entrySet()) {
                priceTable.set(entry.getKey(), entry.getValue());
            }
        } catch (Exception ex) {
            // a corrupt price file must not take the agent down; it simply prices nothing
            // until the user sets a price again
        } finally {
            loadingPrices = false;
        }
    }

    synchronized void savePrices() {
        if (agent == null || loadingPrices) {
            // no project to write to yet, or the write would echo a load back to disk
            return;
        }
        NPath file = pricesFile();
        try {
            file.mkParentDirs().writeString(
                    NElementWriter.ofTson().formatPlain(priceTable.toElement()) + "\n",
                    NPathOption.CREATE);
        } catch (Exception ex) {
            // a failed save leaves the in-memory table correct for this run
        }
    }

    // ── cap persistence ─────────────────────────────────────────────────────

    public synchronized java.util.Map<String, NaruBudgetCap> caps() {
        ensureCapsLoaded();
        return java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(caps));
    }

    public synchronized void setCap(NaruBudgetCap cap) {
        if (cap == null) return;
        ensureCapsLoaded();
        caps.put(cap.id(), cap);
        saveCaps();
    }

    public synchronized NaruBudgetCap removeCap(String id) {
        ensureCapsLoaded();
        NaruBudgetCap removed = caps.remove(id);
        if (removed != null) saveCaps();
        return removed;
    }

    private synchronized void ensureCapsLoaded() {
        if (capsLoaded) return;
        capsLoaded = true;
        NPath file = capsFile();
        if (!file.isRegularFile()) return;
        try {
            NElement root = NElementReader.ofTson().read(file.readString());
            NElement arr = root != null && root.isAnyArray() ? root
                    : (root != null && root.isAnyObject() ? root.asObject().get().get("caps").orNull() : null);
            if (arr != null && arr.isArray()) {
                for (NElement e : arr.asArray().get()) {
                    NaruBudgetCap c = NaruBudgetCap.ofElement(e);
                    if (c != null) caps.put(c.id(), c);
                }
            }
        } catch (Exception ex) {
            // a corrupt cap file must not take the agent down
        }
    }

    synchronized void saveCaps() {
        if (agent == null) return;
        NArrayElementBuilder arr = NElement.ofArrayBuilder();
        for (NaruBudgetCap c : caps.values()) arr.add(c.toElement());
        NElement root = NObjectElementBuilder.of().set("caps", arr.build()).build();
        try {
            capsFile().mkParentDirs().writeString(
                    NElementWriter.ofTson().formatPlain(root) + "\n", NPathOption.CREATE);
        } catch (Exception ex) {
            // keep in-memory caps for this run
        }
    }

    // ── paths ────────────────────────────────────────────────────────────────

    private NPath projectDir() {
        NPath pd = agent == null ? null : agent.projectDirectory();
        return pd == null ? NPath.ofTempFolder("naru-budget-agent") : pd;
    }

    NPath pricesFile() {
        return projectDir().resolve(PRICES_PATH);
    }

    NPath capsFile() {
        return projectDir().resolve(CAPS_PATH);
    }

    /**
     * Resolves the agent's budget extension, or null when {@code naru-budget} is not
     * installed. Usable before any session exists, so prices can be configured and the
     * store reached for a non-interactive run.
     */
    public static NaruBudgetAgentExtension of(NaruWorkspace agent) {
        if (agent == null) {
            return null;
        }
        return agent.extension(NAME, NaruBudgetAgentExtension.class).orNull();
    }
}
