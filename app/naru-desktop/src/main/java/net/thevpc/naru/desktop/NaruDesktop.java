package net.thevpc.naru.desktop;

import net.thevpc.nuts.Nuts;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.agent.NaruWorkspaceBuilder;
import net.thevpc.naru.desktop.ui.Typefaces;
import net.thevpc.naru.impl.cmdline.NaruCmdLineProcessor;
import net.thevpc.nuts.app.NApp;
import net.thevpc.nuts.app.NAppInstall;
import net.thevpc.nuts.app.NAppRun;
import net.thevpc.nuts.app.NAppUninstall;
import net.thevpc.nuts.app.NAppUpdate;
import net.thevpc.nuts.app.NApplication;
import net.thevpc.nuts.cmdline.NCmdLine;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.swing.NSwingUtils;
import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Insets;
import java.io.IOException;
import java.util.prefs.Preferences;

/**
 * Launches the desktop cockpit.
 * <p>
 * Two rules from the plan govern this entry point. {@code prepareUI(args)} comes first, before any
 * frame exists, because HiDPI and font scaling cannot be retrofitted onto a built component tree.
 * The desktop owns one shared workspace for its lifetime. Each session still selects its own
 * project directory when it is created, while sharing the one extension registry and runtime.
 * <p>
 * Full packaging — {@code @NAppInstall} launchers, {@code -c/--console} escape, splash,
 * single-instance guard — is now implemented here: launcher hooks, the {@code -c/--console}
 * escape, single-instance guard, startup splash, and persisted window geometry/maximized state.
 */
@NApp
public final class NaruDesktop {
    /** Theme preferences: Follow system (default), or an explicit Graphite/Paper side. */
    public static final String THEME_FOLLOW_SYSTEM = "system";
    public static final String THEME_DARK = "dark";
    public static final String THEME_LIGHT = "light";
    private static final String DEFAULT_THEME = THEME_FOLLOW_SYSTEM;
    private static final String THEME_KEY = "lookAndFeelClass";
    private static final String REDUCE_MOTION_KEY = "desktop.reduceMotion";
    private static final String FONT_SCALE_KEY = "desktop.fontScale";
    private static final String LAST_PROJECT_KEY = "desktop.lastProjectDirectory";
    private static final String WINDOW_STATE_KEY = "desktop.windowState";
    private static java.awt.Font themeBaseFont;
    private static volatile NaruWorkspace workspace;
    private static volatile SingleInstanceGuard instanceGuard;

    public NaruDesktop() {
    }

    /**
     * Return the single engine workspace owned by this desktop process.
     */
    public static NaruWorkspace workspace(NPath initialProjectDirectory) {
        NaruWorkspace current = workspace;
        if (current != null) return current;
        synchronized (NaruDesktop.class) {
            current = workspace;
            if (current == null) {
                workspace = current = NaruWorkspaceBuilder.of()
                        .projectDirectory(initialProjectDirectory)
                        .build();
            }
        }
        return current;
    }

    public static void main(String[] args) {
        // A console escape must work without a display: do not initialize Swing/AWT for it.
        if (!DesktopArgs.isConsole(args)) {
            NSwingUtils.prepareUI(args);
        }
        NApplication.builder(args).run();
    }

    @NAppRun
    public void run() {
        NApplication app = NApplication.of();
        String[] rawArgs = app.cmdLine().toStringArray();
        if (DesktopArgs.isConsole(rawArgs)) {
            new NaruCmdLineProcessor(NCmdLine.of(DesktopArgs.consoleArgs(rawArgs))).run();
            return;
        }
        SingleInstanceGuard guard;
        try {
            guard = SingleInstanceGuard.tryAcquire(SingleInstanceGuard.defaultLockFile());
        } catch (IOException ex) {
            System.err.println("NARU Desktop could not acquire its single-instance lock: " + ex.getMessage());
            return;
        }
        if (guard == null) {
            System.err.println("NARU Desktop is already running.");
            return;
        }
        holdInstanceGuard(guard);
        NSwingUtils.setSharedWorkspaceInstance();
        // the workspace must exist before prepareUI resolves anything through Nuts
        applyTheme(preferences().get(THEME_KEY, DEFAULT_THEME), false);
        NPath project = DesktopArgs.project(rawArgs) == null ? null : NPath.of(DesktopArgs.project(rawArgs));
        String openSession = DesktopArgs.session(rawArgs);
        SwingUtilities.invokeLater(() -> {
            StartupSplash splash = StartupSplash.show();
            // yield one event turn so the splash paints before the first frame is built
            SwingUtilities.invokeLater(() -> {
                try {
                    MainWindow w = new MainWindow();
                    w.applyWindowState(loadWindowState());
                    w.setVisible(true);
                    if (splash != null) {
                        splash.close();
                    }
                    initializeFontScale(w);
                    String rememberedProject = preferences().get(LAST_PROJECT_KEY, null);
                    NPath startupProject = project != null ? project
                            : rememberedProject == null || rememberedProject.isBlank()
                            ? NPath.of(System.getProperty("user.dir", ".")).toAbsolute()
                            : NPath.of(rememberedProject).toAbsolute();
                    // set before the catalog is listed: the reopen is a request about the listing that
                    // has not finished yet, not an action the window can take afterwards
                    w.openSessionWhenCatalogLoads(openSession);
                    w.loadProjectCatalog(startupProject);
                } finally {
                    if (splash != null) {
                        splash.close();
                    }
                }
            });
        });
    }

    private static void holdInstanceGuard(SingleInstanceGuard guard) {
        instanceGuard = guard;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            SingleInstanceGuard current = instanceGuard;
            if (current != null) {
                current.close();
            }
        }, "naru-desktop-instance-guard"));
    }

    /** Release the single-instance lock early (used by lifecycle tests/shutdown paths). */
    public static void releaseInstanceGuard() {
        SingleInstanceGuard current = instanceGuard;
        if (current != null) {
            current.close();
        }
    }

    /**
     * Nuts application install hook: writes the desktop launcher and freedesktop entry.
     * Public and no-argument because the Nuts application runtime invokes annotated methods
     * reflectively and requires that shape.
     */
    @NAppInstall
    public void install() {
        try {
            DesktopLauncher.installCurrent();
        } catch (IOException ex) {
            System.err.println("NARU Desktop launcher install failed: " + ex.getMessage());
        }
    }

    @NAppUpdate
    public void update() {
        install();
    }

    @NAppUninstall
    public void uninstall() {
        DesktopLauncher.uninstallCurrent();
    }

    public static WindowState loadWindowState() {
        return WindowState.decode(preferences().get(WINDOW_STATE_KEY, ""));
    }

    public static void saveWindowState(WindowState state) {
        if (state != null) {
            preferences().put(WINDOW_STATE_KEY, state.encode());
        }
    }

    public static void rememberProject(NPath project) {
        if (project != null) preferences().put(LAST_PROJECT_KEY, project.toAbsolute().toString());
    }

    private static Preferences preferences() {
        return Preferences.userNodeForPackage(NaruDesktop.class);
    }

    public static String selectedTheme() {
        return preferences().get(THEME_KEY, DEFAULT_THEME);
    }

    /** Reduce-motion preference; false by default so the short 120–160 ms fades remain enabled. */
    public static boolean reduceMotion() {
        return preferences().getBoolean(REDUCE_MOTION_KEY, false);
    }

    public static void setReduceMotion(boolean on) {
        if (reduceMotion() == on) {
            return;
        }
        preferences().putBoolean(REDUCE_MOTION_KEY, on);
        for (java.awt.Window window : java.awt.Window.getWindows()) {
            window.repaint();
        }
        net.thevpc.naru.desktop.ui.UiTheme.fireChanged();
    }

    /**
     * Smallest / largest interface size the shortcut and the settings slider both allow.
     */
    public static final int MIN_FONT_SCALE = 50;
    public static final int MAX_FONT_SCALE = 300;

    public static int fontScale() {
        return clampFontScale(preferences().getInt(FONT_SCALE_KEY, 100));
    }

    public static int clampFontScale(int percent) {
        return Math.max(MIN_FONT_SCALE, Math.min(MAX_FONT_SCALE, percent));
    }

    /**
     * Ask for a new interface size. The pass that applies one is the most expensive thing this app
     * does — every HTML body in the conversation is measured again — so presses and slider drags are
     * collected and run as one pass once the input goes quiet. The preference is written straight
     * away, which is what lets the shortcut keep stepping up and down while a pass is pending.
     */
    public static void setFontScale(int percent) {
        int value = clampFontScale(percent);
        if (value == fontScale()) return;
        preferences().putInt(FONT_SCALE_KEY, value);
        if (fontScaleBatch == null) {
            fontScaleBatch = new javax.swing.Timer(200, e -> applyFontScale());
            fontScaleBatch.setRepeats(false);
        }
        fontScaleBatch.restart();
    }

    /**
     * The size the windows on screen were last laid out for, or -1 before the first pass.
     */
    private static int appliedFontScale = -1;
    private static javax.swing.Timer fontScaleBatch;

    private static void applyFontScale() {
        int value = fontScale();
        if (value == appliedFontScale) return;
        appliedFontScale = value;
        if (themeBaseFont == null) themeBaseFont = UIManager.getFont("defaultFont");
        // One write to the defaults: every write makes the look-and-feel refresh the whole tree.
        applyScaledFontDefaults(value);
        for (java.awt.Window window : java.awt.Window.getWindows()) {
            SwingUtilities.updateComponentTreeUI(window);
            applyLadderFonts(window);
            syncFontScaleControl(window, value);
            if (window instanceof MainWindow main) main.refreshThemePalette();
            // No validate() here: laying out now would measure the bodies at the widths this pass is
            // halfway through. Invalidating lets the paint that follows do it once, at the final size.
            window.invalidate();
            window.repaint();
        }
    }

    public static void applyTheme(String className) {
        applyTheme(className, true);
    }

    /**
     * Resolve the preference ({@code system}, {@code dark}, {@code light}, or a legacy FlatLaf
     * class name) into a look-and-feel and the matching Graphite or Paper palette, push the tokens
     * into the UIManager, then repaint every open window.
     */
    private static void applyTheme(String preference, boolean persist) {
        String requested = preference == null || preference.isBlank() ? DEFAULT_THEME : preference.trim();
        try {
            // The app owns its typefaces: both are bundled, and FlatLaf must know the families
            // *before* the look-and-feel is installed, because that is the pass that resolves the
            // default UI font. This also covers a theme switch at runtime, not just startup.
            Typefaces.install();
            FlatLaf.setPreferredFontFamily(Typefaces.UI);
            FlatLaf.setPreferredMonospacedFontFamily(Typefaces.MONO);
            String lower = requested.toLowerCase(java.util.Locale.ROOT);
            String laf;
            net.thevpc.naru.desktop.ui.UiTheme.Mode mode;
            if (lower.equals(THEME_FOLLOW_SYSTEM) || lower.equals("follow system") || lower.equals("follow")) {
                boolean dark = net.thevpc.naru.desktop.ui.UiTheme.systemPrefersDark();
                laf = dark ? FlatDarkLaf.class.getName() : FlatLightLaf.class.getName();
                mode = dark ? net.thevpc.naru.desktop.ui.UiTheme.Mode.DARK
                        : net.thevpc.naru.desktop.ui.UiTheme.Mode.LIGHT;
            } else if (lower.equals(THEME_DARK) || lower.equals("graphite")
                    || lower.contains("dark") || lower.contains("darcula")) {
                laf = lower.contains("darcula") ? "com.formdev.flatlaf.FlatDarculaLaf" : FlatDarkLaf.class.getName();
                mode = net.thevpc.naru.desktop.ui.UiTheme.Mode.DARK;
            } else if (lower.equals(THEME_LIGHT) || lower.equals("paper") || lower.contains("light")) {
                laf = lower.contains("mac") ? "com.formdev.flatlaf.themes.FlatMacLightLaf" : FlatLightLaf.class.getName();
                mode = net.thevpc.naru.desktop.ui.UiTheme.Mode.LIGHT;
            } else {
                // legacy class-name preference from an earlier build: honour it, derive the side
                // from the class name (or the installed palette below)
                laf = requested;
                mode = lower.contains("dark") || lower.contains("darcula")
                        ? net.thevpc.naru.desktop.ui.UiTheme.Mode.DARK
                        : net.thevpc.naru.desktop.ui.UiTheme.Mode.LIGHT;
            }
            UIManager.setLookAndFeel(laf);
            themeBaseFont = UIManager.getFont("defaultFont");
            if (themeBaseFont == null) themeBaseFont = UIManager.getFont("Label.font");
            // Tokens first: controls, custom panes and syntax colours all ask UiTheme for their hue.
            net.thevpc.naru.desktop.ui.UiTheme.installIntoUIManager(mode);
            // Keep the controls one shared shape language: compact button radius, card/panel arcs.
            UIManager.put("Button.margin", new Insets(4, 9, 4, 9));
            applyScaledFontDefaults(100);
            if (persist) preferences().put(THEME_KEY, requested);
            if (persist) for (java.awt.Window window : java.awt.Window.getWindows()) {
                SwingUtilities.updateComponentTreeUI(window);
                applyLadderFonts(window);
                if (window instanceof MainWindow main) main.refreshThemePalette();
                window.invalidate();
                window.validate();
                window.repaint();
            }
            applyScaledFontDefaults(fontScale());
            appliedFontScale = fontScale();
            net.thevpc.naru.desktop.ui.UiTheme.fireChanged();
        } catch (Exception ex) {
            throw new IllegalArgumentException("Could not apply theme " + requested + ": " + ex.getMessage(), ex);
        }
    }

    private static void applyScaledFontDefaults(int percent) {
        if (themeBaseFont != null) {
            // Rebuild from the bundled UI face rather than deriving the font the previous scale
            // pass left in UIManager: deriving would also carry a stale family if a theme ever
            // hands us one we do not ship.
            UIManager.put("defaultFont", Typefaces.ui(themeBaseFont.getStyle(),
                    themeBaseFont.getSize2D() * percent / 100f));
        }
    }

    /**
     * The theme's own font, before any interface size is applied to it.
     */
    public static java.awt.Font themeBaseFont() {
        return themeBaseFont;
    }

    public static void initializeFontScale(java.awt.Component c) {
        appliedFontScale = fontScale();
        applyLadderFonts(c);
    }

    /**
     * Re-resolve every component on the font ladder in this subtree.
     * <p>
     * Only ladder components are touched. Everything else takes its font from
     * {@code UIManager.defaultFont}, which {@link #applyScaledFontDefaults} has already rewritten,
     * so scaling it here as well would multiply the interface size into it a second time — which is
     * exactly how the conversation used to grow faster than the rest of the window on every press of
     * Ctrl+-.
     */
    public static void applyLadderFonts(java.awt.Component c) {
        if (c instanceof javax.swing.JComponent j
                && net.thevpc.naru.desktop.ui.UiFonts.isManaged(j)) {
            j.setFont(net.thevpc.naru.desktop.ui.UiFonts.resolved(j));
        }
        if (c instanceof java.awt.Container p)
            for (java.awt.Component child : p.getComponents()) applyLadderFonts(child);
    }

    private static void syncFontScaleControl(java.awt.Component c, int percent) {
        if (c instanceof javax.swing.JSlider s && "naru-font-scale".equals(s.getName()) && s.getValue() != percent)
            s.setValue(percent);
        if (c instanceof java.awt.Container p)
            for (java.awt.Component child : p.getComponents()) syncFontScaleControl(child, percent);
    }

}
