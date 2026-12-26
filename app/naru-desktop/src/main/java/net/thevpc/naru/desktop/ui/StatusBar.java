package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.scheduler.NaruTaskStatus;
import net.thevpc.naru.desktop.model.NaruSessionModel;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.Font;

/**
 * The status strip: session state, model, task work, context usage and save state for the selected
 * session. Unknown metrics stay hidden instead of printing an em dash placeholder.
 */
public final class StatusBar extends JPanel implements NaruSessionModel.Listener {

    private final NaruSessionModel session;
    private final StatusDot sessionDot = new StatusDot();
    private final JLabel sessionName = new JLabel("No session");
    private final JLabel status = new JLabel("not started");
    private final JLabel model = new JLabel();
    private final JLabel tasks = new JLabel();
    private final JLabel tokens = new JLabel();
    private final JLabel save = new JLabel();
    private final JLabel contextLabel = new JLabel();
    private final ContextRing contextRing = new ContextRing();
    private final JLabel quota = new JLabel();
    private net.thevpc.naru.api.model.NaruModelKey lookedUpModel;
    private long lookedUpContextWindow = -1;
    private boolean contextLookupRunning;

    public StatusBar(NaruSessionModel session) {
        super();
        this.session = session;
        setLayout(new BoxLayout(this, BoxLayout.X_AXIS));
        setBackground(UiTheme.surface());
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, UiTheme.border()),
                BorderFactory.createEmptyBorder(UiTheme.SPACE_1, UiTheme.SPACE_3,
                        UiTheme.SPACE_1, UiTheme.SPACE_3)));
        for (JLabel l : new JLabel[]{status, model, tasks, tokens, save, contextLabel, quota}) {
            UiFonts.apply(l, UiFonts.CAPTION, Font.PLAIN);
            l.setForeground(UiTheme.textMuted());
        }
        UiFonts.apply(contextRing, UiFonts.CAPTION, Font.PLAIN);
        UiFonts.apply(sessionName, UiFonts.CAPTION, Font.BOLD);
        sessionName.setForeground(UiTheme.text());
        sessionDot.setFont(UiFonts.font(UiFonts.CAPTION, Font.PLAIN));
        sessionDot.setMaximumSize(sessionDot.getPreferredSize());
        add(sessionDot);
        add(Box.createHorizontalStrut(UiTheme.SPACE_1));
        add(sessionName);
        add(Box.createHorizontalStrut(UiTheme.SPACE_2));
        add(status);
        add(Box.createHorizontalStrut(UiTheme.SPACE_3));
        add(model);
        add(Box.createHorizontalGlue());
        add(tasks);
        add(Box.createHorizontalStrut(UiTheme.SPACE_3));
        add(contextRing);
        add(Box.createHorizontalStrut(UiTheme.SPACE_1));
        add(contextLabel);
        add(Box.createHorizontalStrut(UiTheme.SPACE_3));
        add(quota);
        add(Box.createHorizontalStrut(UiTheme.SPACE_3));
        add(tokens);
        add(Box.createHorizontalStrut(UiTheme.SPACE_3));
        add(save);
        session.addListener(this);
        contextRing.setToolTipText("Most recent request compared with the model context window");
        contextRing.getAccessibleContext().setAccessibleName("Context usage");
        refreshThemePalette();
        sessionModelChanged();
    }

    /** Report a state the session model never reaches, such as a project that failed to open. */
    public void setStatusText(String text) {
        status.setText(text);
    }

    /** Name the session this window is reading, and mark its state. */
    public void setSessionIdentity(String name, java.awt.Color state, boolean pulsing) {
        sessionName.setText(name);
        sessionDot.setColor(state == null ? UiTheme.textMuted() : state);
        sessionDot.setShape(pulsing ? StatusDot.Shape.RING
                : state == UiTheme.danger() ? StatusDot.Shape.TRIANGLE : StatusDot.Shape.DOT);
        sessionDot.setPulsing(pulsing);
    }

    public void refreshThemePalette() {
        setBackground(UiTheme.surface());
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, UiTheme.border()),
                BorderFactory.createEmptyBorder(UiTheme.SPACE_1, UiTheme.SPACE_3,
                        UiTheme.SPACE_1, UiTheme.SPACE_3)));
        sessionName.setForeground(UiTheme.text());
        for (JLabel l : new JLabel[]{model, tokens, save}) {
            l.setForeground(UiTheme.textMuted());
        }
        repaint();
    }

    public void dispose() {
        contextRing.dispose();
        session.removeListener(this);
    }

    @Override
    public void sessionModelChanged() {
        String state = session.isReadyForPrompt() ? "ready" : session.statusText();
        status.setText(state);
        model.setText(session.model() == null || session.model().isBlank()
                ? "" : session.model());
        model.setVisible(!model.getText().isBlank());
        sessionDot.setMaximumSize(sessionDot.getPreferredSize());
        int blocked = 0;
        int active = 0;
        boolean ready = session.isReadyForPrompt();
        for (NaruSessionModel.TaskRow t : session.tasks()) {
            if (t.status() == NaruTaskStatus.BLOCKED_ON_INPUT
                    && !(ready && (t.foreground() || t.conversation()))) {
                blocked++;
            }
            if (!t.status().isCompleted()) {
                active++;
            }
        }
        tasks.setText(active == 0 ? "" : active + " task" + (active == 1 ? "" : "s")
                + (blocked > 0 ? " · " + blocked + " waiting" : ""));
        tasks.setVisible(!tasks.getText().isBlank());
        boolean failed = state != null && state.toLowerCase(java.util.Locale.ROOT).contains("fail");
        status.setForeground(failed ? UiTheme.danger() : UiTheme.textMuted());
        tasks.setForeground(blocked > 0 ? UiTheme.warning() : UiTheme.textMuted());
        contextRing.setLive(active > 0);
        tokens.setText(session.tokensLabel());
        tokens.setVisible(tokens.getText() != null && !tokens.getText().isBlank());
        refreshContextUsage();
        refreshQuota();
        String clock = clock(session.saveState());
        save.setText(clock == null ? "Not saved" : "Saved " + clock);
        save.setForeground(clock == null ? UiTheme.textMuted() : UiTheme.success());
    }

    private static String clock(String localDateTime) {
        if (localDateTime == null || localDateTime.isBlank() || "—".equals(localDateTime)) {
            return null;
        }
        try {
            java.time.LocalDateTime at = java.time.LocalDateTime.parse(localDateTime);
            java.time.format.DateTimeFormatter today = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss");
            java.time.format.DateTimeFormatter older = java.time.format.DateTimeFormatter.ofPattern("MMM d, HH:mm");
            return at.toLocalDate().equals(java.time.LocalDate.now())
                    ? today.format(at) : older.format(at);
        } catch (RuntimeException notATime) {
            return localDateTime;
        }
    }

    private void refreshContextUsage() {
        long used = session.latestPromptTokens();
        long limit = session.latestContextWindow() > 0 ? session.latestContextWindow() : lookedUpContextWindow;
        if (limit <= 0 && session.latestUsageModel() != null && !session.latestUsageModel().equals(lookedUpModel)
                && !contextLookupRunning && session.session() != null) {
            lookedUpModel = session.latestUsageModel();
            contextLookupRunning = true;
            var owner = session.session();
            var key = lookedUpModel;
            new javax.swing.SwingWorker<Long, Void>() {
                protected Long doInBackground() {
                    return owner.registry().modelsInfos(owner).stream().filter(i -> i.key().equals(key))
                            .map(i -> i.capabilities() == null ? -1L : i.capabilities().contextLength())
                            .findFirst().orElse(-1L);
                }

                protected void done() {
                    contextLookupRunning = false;
                    try {
                        lookedUpContextWindow = get();
                    } catch (Exception ignored) {
                        lookedUpContextWindow = -1;
                    }
                    sessionModelChanged();
                }
            }.execute();
        }
        if (used < 0) {
            contextLabel.setVisible(false);
            contextRing.setVisible(false);
            contextRing.setFraction(ContextRing.UNKNOWN);
            return;
        }
        if (limit > 0) {
            int percent = (int) Math.min(100, Math.round(100d * used / limit));
            contextLabel.setText(percent + "% context");
            contextLabel.setToolTipText(String.format(java.util.Locale.ROOT,
                    "Most recent request: %,d of %,d context tokens — %d%% of the window",
                    used, limit, percent));
            contextLabel.setVisible(true);
            contextRing.setVisible(true);
            contextRing.setFraction(percent / 100d);
            contextRing.setToolTipText(contextLabel.getToolTipText());
        } else {
            contextLabel.setText(String.format(java.util.Locale.ROOT, "%,d tokens", used));
            contextLabel.setVisible(true);
            contextLabel.setToolTipText("Model context window size is unavailable");
            contextRing.setVisible(false);
            contextRing.setFraction(ContextRing.UNKNOWN);
            contextRing.setToolTipText("Model context window size is unavailable");
        }
    }

    private void refreshQuota() {
        var infos = session.providerRateLimits();
        for (int i = infos.size() - 1; i >= 0; i--) {
            var info = infos.get(i);
            for (var bucket : info.tokenBuckets()) {
                Integer total = bucket.getLimit().orNull();
                Integer remaining = bucket.getRemaining().orNull();
                if (total != null && remaining != null && total > 0) {
                    int used = Math.max(0, Math.min(100,
                            100 - (int) Math.round(100d * remaining / total)));
                    String window = bucket.getWindow() == null ? ""
                            : bucket.getWindow().name().toLowerCase(java.util.Locale.ROOT);
                    quota.setText("Quota " + used + "%" + (window.isBlank() ? "" : " " + window));
                    quota.setToolTipText(info.providerName() + " reported " + remaining + " of " + total
                            + " tokens remaining in its " + window + " window");
                    quota.setForeground(used >= 90 ? UiTheme.danger()
                            : used >= 75 ? UiTheme.warning() : UiTheme.textMuted());
                    quota.setVisible(true);
                    return;
                }
            }
        }
        quota.setVisible(false);
        quota.setText("");
        quota.setToolTipText(null);
    }
}
