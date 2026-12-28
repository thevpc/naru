package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.agent.NaruInputMode;
import net.thevpc.naru.api.agent.NaruInputRequest;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.registry.NaruLineCompletion;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.desktop.model.InputPrompt;
import net.thevpc.naru.desktop.model.NaruSessionModel;
import net.thevpc.naru.desktop.util.MessageAttachments;
import net.thevpc.naru.desktop.util.MsgText;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.DefaultListModel;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JCheckBox;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.nio.file.Files;

/**
 * Task conversation composer with model/mode selectors, attachments, completion, and input history.
 * <p>
 * The field is disabled with the reason written next to it whenever a submission would be thrown
 * away. That is plan §3.4: the engine drops input silently unless the foreground task is
 * {@code BLOCKED_ON_INPUT}, so a field that looks enabled and does nothing is a bug the REPL has
 * already, and not something to reproduce.
 * <p>
 * When the agent asks a question, its prompt is shown above the field with a button per numbered
 * choice, so answering is a click for the common case and a typed line for everything else.
 */
public final class InputPane extends JPanel implements NaruSessionModel.Listener {

    private final NaruSessionModel session;
    /**
     * The composer itself: multiline, word-wrapped, undoable, and its Ctrl+Space list is built from
     * {@code session.complete(text, caret)} — the engine's own {@link NaruLineCompletion}, so the
     * candidate set and the span to replace are never re-derived here.
     */
    private final ComposerArea area;
    private final ComposerSyntax syntax;
    private final JLabel reason = new JLabel(" ");
    private final JButton send = new JButton(IconFactory.of(IconFactory.Kind.SEND));
    private final JButton queued = new JButton(IconFactory.of(IconFactory.Kind.QUEUE));
    private final JButton model = new JButton(IconFactory.of(IconFactory.Kind.MODEL));
    private final JComboBox<String> agentMode = new JComboBox<>();
    private final JLabel inputMode = new JLabel("LINE");
    private final ThinkingControl thinking = new ThinkingControl();
    /**
     * True while {@link #refreshModes()} is writing the combo, so its listener can tell that from a click.
     */
    private boolean modeSyncRunning;
    private final JButton attach = new JButton(IconFactory.of(IconFactory.Kind.ATTACH));
    private final JPanel attachmentStrip = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    private final java.util.List<java.nio.file.Path> attachedFiles = new java.util.ArrayList<>();
    private final TagStrip tagStrip;
    private final JPanel promptPanel = new JPanel(new BorderLayout());
    private final JLabel promptQuestion = new JLabel(" ");
    private final JPanel promptChoices = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    private NaruInputRequest shownFor;
    private long selectedTaskId = -1;
    private java.util.List<net.thevpc.naru.api.model.NaruModelInfo> modelInfos = java.util.List.of();
    private final java.util.Set<String> selectedModelProviders = new java.util.LinkedHashSet<>();
    private net.thevpc.naru.api.agent.NaruSession modelCatalogSession;
    private boolean modelCatalogLoading;
    private String modelCatalogFailure;

    private enum ComposerAction {RUN, SEND, ENQUEUE, STOP, DISABLED}

    private ComposerAction composerAction = ComposerAction.DISABLED;
    /**
     * Accent drawn around the composer card while the text area owns the keyboard focus.
     */
    private Color composerFocusBorder;
    private JPanel composerCard;
    private javax.swing.Timer focusBorderTimer;

    public InputPane(NaruSessionModel session, Runnable showAllTags) {
        super(new BorderLayout(6, 4));
        this.session = session;
        this.tagStrip = new TagStrip(session, showAllTags);
        this.area = new ComposerArea(session::complete);
        this.syntax = ComposerSyntax.install(area, session::session);
        setBorder(BorderFactory.createEmptyBorder(6, 10, 8, 10));

        UiFonts.apply(send, UiFonts.BODY, Font.BOLD);
        send.putClientProperty("JButton.buttonType", "roundRect");
        send.setMargin(new java.awt.Insets(4, 10, 4, 10));
        send.setOpaque(true);
        send.getAccessibleContext().setAccessibleName("Send");

        queued.setMargin(new java.awt.Insets(2, 6, 2, 6));
        UiFonts.apply(queued, UiFonts.CAPTION, Font.PLAIN);
        queued.putClientProperty("JButton.buttonType", "toolBarButton");
        queued.setVisible(false);

        model.putClientProperty("JButton.buttonType", "roundRect");
        model.setMargin(new java.awt.Insets(2, 8, 2, 8));
        attach.putClientProperty("JButton.buttonType", "toolBarButton");
        attach.setMargin(new java.awt.Insets(2, 6, 2, 6));
        attach.setToolTipText("Attach files or images to the message");
        attach.getAccessibleContext().setAccessibleName("Attach");

        JPanel composerCard = new JPanel(new BorderLayout(0, 4)) {
            @Override
            protected void paintComponent(java.awt.Graphics g) {
                java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
                g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(UiTheme.surfaceSunken());
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), UiTheme.RADIUS_PANEL, UiTheme.RADIUS_PANEL);
                // the border says where the keyboard is: focus draws the accent with a soft glow
                Color borderColor = composerFocusBorder != null ? composerFocusBorder : UiTheme.border();
                if (composerFocusBorder != null) {
                    g2.setColor(UiTheme.accentSoft());
                    g2.setStroke(new java.awt.BasicStroke(4f));
                    g2.drawRoundRect(2, 2, getWidth() - 4, getHeight() - 4,
                            UiTheme.RADIUS_PANEL, UiTheme.RADIUS_PANEL);
                }
                g2.setColor(borderColor);
                g2.setStroke(new java.awt.BasicStroke(composerFocusBorder != null ? 1.5f : 1f));
                g2.drawRoundRect(1, 1, getWidth() - 2, getHeight() - 2,
                        UiTheme.RADIUS_PANEL, UiTheme.RADIUS_PANEL);
                g2.dispose();
                super.paintComponent(g);
            }
        };
        composerCard.setOpaque(false);
        composerCard.setBorder(BorderFactory.createEmptyBorder(UiTheme.SPACE_1, UiTheme.SPACE_3,
                UiTheme.SPACE_2, UiTheme.SPACE_3));
        this.composerCard = composerCard;
        // focus returns to the composer after Send and after a Stop click, but Swing delivers
        // that asynchronously; a short one-shot timer re-reads the real focus so the border cannot
        // stay lit on a composer that no longer has it (or stay dark on one that does).
        focusBorderTimer = new javax.swing.Timer(120, e -> refreshComposerFocus());
        focusBorderTimer.setRepeats(false);

        JScrollPane scroller = new JScrollPane(area);
        scroller.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        scroller.setOpaque(false);
        scroller.getViewport().setOpaque(false);

        promptPanel.setVisible(false);
        promptPanel.setOpaque(false);
        promptQuestion.setFont(promptQuestion.getFont().deriveFont(Font.BOLD));
        promptChoices.setOpaque(false);
        promptPanel.add(promptQuestion, BorderLayout.NORTH);
        promptPanel.add(promptChoices, BorderLayout.SOUTH);
        attachmentStrip.setOpaque(false);
        attachmentStrip.setVisible(false);

        JPanel tools = new JPanel(new BorderLayout());
        tools.setOpaque(false);
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        left.setOpaque(false);
        model.setToolTipText("Choose the model for the selected task");
        agentMode.setToolTipText("Prompt mode: the engine's own list, for the task in the header");
        agentMode.addActionListener(e -> {
            if (modeSyncRunning) return;
            NaruTask task = selectedTask();
            String name = String.valueOf(agentMode.getSelectedItem());
            if (task == null || name.isBlank() || task.session() == null) return;
            var mode = task.session().registry().mode(name).orNull();
            if (mode == null) return;
            try {
                task.promptMode(mode);
            } catch (RuntimeException ex) {
                DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Mode",
                        String.valueOf(ex.getMessage()));
                refreshModes();
            }
        });
        attach.setToolTipText("Attach files or images to this task conversation");
        thinking.setToolTipText("Thinking for the selected task — the model decides which choices are offered");
        thinking.setOpaque(false);
        UiFonts.apply(inputMode, UiFonts.CAPTION, Font.BOLD);
        inputMode.setForeground(UiPalette.muted());
        inputMode.getAccessibleContext().setAccessibleName("Input mode");
        attach.addActionListener(e -> chooseAttachments());
        left.add(model);
        left.add(agentMode);
        left.add(thinking);
        left.add(inputMode);
        left.add(attach);
        left.add(queued);
        tools.add(left, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.setOpaque(false);
        right.add(reason);
        queued.addActionListener(e -> editQueue());
        send.addActionListener(this::doSend);
        model.addActionListener(e -> chooseModel());
        right.add(send);
        tools.add(right, BorderLayout.EAST);

        JPanel northStack = new JPanel(new BorderLayout(0, 4));
        northStack.setOpaque(false);
        northStack.add(attachmentStrip, BorderLayout.NORTH);
        northStack.add(promptPanel, BorderLayout.CENTER);
        composerCard.add(northStack, BorderLayout.NORTH);
        composerCard.add(scroller, BorderLayout.CENTER);
        composerCard.add(tools, BorderLayout.SOUTH);
        // the tag strip rides above the card, not inside it: the rounded card is the keyboard's
        // frame and the strip is task state, which survives a composer resize
        JPanel composerAndTags = new JPanel(new BorderLayout());
        composerAndTags.setOpaque(false);
        composerAndTags.add(tagStrip, BorderLayout.NORTH);
        composerAndTags.add(composerCard, BorderLayout.CENTER);
        add(composerAndTags, BorderLayout.CENTER);

        installKeys();
        installFocusBorder();
        area.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) {
                updateEnabledState();
            }

            public void removeUpdate(javax.swing.event.DocumentEvent e) {
                updateEnabledState();
            }

            public void changedUpdate(javax.swing.event.DocumentEvent e) {
                updateEnabledState();
            }
        });
        session.setInputListener(this::showPrompt);
        session.addListener(this);
        sessionModelChanged();
        refreshThemePalette();
    }

    /**
     * The widget owns its keys — see {@link ComposerArea} — so what is left here is the two things
     * only the pane knows: what "send" means, and where history lives.
     */
    private void installKeys() {
        area.setOnSend(() -> doSend(null));
        area.setHistory(session::historyPrev, session::historyNext);
    }

    /**
     * Track whether the composer's text area owns the keyboard focus, so the card can draw the
     * focus ring. A {@code FocusListener} answers the direct case; the timer covers the code
     * paths that move focus programmatically (Send, a Stop click, or a prompt answer).
     */
    private void installFocusBorder() {
        java.awt.event.FocusAdapter focus = new java.awt.event.FocusAdapter() {
            @Override
            public void focusGained(java.awt.event.FocusEvent e) {
                scheduleRefreshComposerFocus();
            }

            @Override
            public void focusLost(java.awt.event.FocusEvent e) {
                scheduleRefreshComposerFocus();
            }
        };
        area.addFocusListener(focus);
    }

    void scheduleRefreshComposerFocus() {
        if (focusBorderTimer != null) focusBorderTimer.restart();
        else refreshComposerFocus();
    }

    private void refreshComposerFocus() {
        boolean focused = area != null && area.isFocusOwner();
        Color next = focused ? focusAccent() : null;
        boolean changed = (next == null) != (composerFocusBorder == null)
                || (next != null && !next.equals(composerFocusBorder));
        composerFocusBorder = next;
        if (changed && composerCard != null) {
            composerCard.repaint();
        }
    }

    /**
     * The accent a focused component draws: the LAF's own, or the one the Send button uses.
     */
    private Color focusAccent() {
        return UiTheme.accent();
    }

    // ── prompt ────────────────────────────────────────────────────────────────

    void showPrompt(NaruInputRequest request) {
        SwingUtilities.invokeLater(() -> {
            shownFor = request;
            promptChoices.removeAll();
            InputPrompt p = InputPrompt.parse(
                    MsgText.plain(request.prompt() == null ? "" : request.prompt().toString()));
            // the readline parks on every prompt cycle and its "question" is the prompt string
            // ("> " or the model's own question). Only the engine's ask_user tool produces
            // numbered choices, so the panel is a question UI and not a decoration: showing it
            // for the prompt would tell the user the agent is asking when it is only waiting.
            if (p.choices().isEmpty()) {
                shownFor = request;
                clearPrompt();
                return;
            }
            promptQuestion.setText("<html><b>Agent asks:</b> " + escape(p.question()) + "</html>");
            int n = 0;
            for (String choice : p.choices()) {
                n++;
                final int number = n;
                JButton b = new JButton(number + ". " + abbrev(choice));
                b.addActionListener(e -> answer(p.choices().get(number - 1), number));
                promptChoices.add(b);
            }
            if (p.trailingHint() != null) {
                promptChoices.add(new JLabel(
                        "<html><div style='font-size:" + UiFonts.pointSize(UiFonts.CAPTION)
                                + "pt;color:" + UiPalette.css(UiTheme.textMuted()) + "'>"
                                + escape(p.trailingHint()) + "</div></html>"));
            }
            JButton skip = new JButton("Cancel");
            skip.setToolTipText("Abandons the question; the task fails rather than parking forever");
            skip.addActionListener(e -> {
                session.cancelPendingInput("cancelled from the desktop");
                clearPrompt();
            });
            promptChoices.add(skip);
            promptPanel.setVisible(true);
            promptPanel.revalidate();
            ensureComposerRoom();
            area.requestFocusInWindow();
            updateEnabledState();
        });
    }

    /**
     * The prompt panel sits above the field inside a card whose height the split pane owns. When it
     * appears the card asks for more room than the divider may currently give it, and a field with
     * zero height looks exactly like a composer that vanished until the next window resize. Asking
     * the split for the card's preferred height (never more than the window can give) keeps the
     * field visible as soon as the agent asks a question.
     */
    private void ensureComposerRoom() {
        revalidate();
        SwingUtilities.invokeLater(() -> {
            if (!(getParent() instanceof javax.swing.JSplitPane split)
                    || split.getBottomComponent() != this) {
                return;
            }
            int total = split.getHeight();
            if (total <= 0) {
                return;
            }
            int wanted = getPreferredSize().height;
            if (wanted <= 0) {
                return;
            }
            int location = Math.max(0, total - split.getDividerSize() - wanted);
            if (split.getDividerLocation() > location) {
                split.setDividerLocation(location);
            }
            revalidate();
            repaint();
        });
    }

    /**
     * A choice click sends the number, exactly as the tool tells the user to.
     */
    private void answer(String choice, int number) {
        if (shownFor == null) {
            return;
        }
        NaruSessionModel m = session;
        NaruInputRequest r = shownFor;
        clearPrompt();
        m.echoAndDeliver(String.valueOf(number), r);
    }

    private void clearPrompt() {
        shownFor = null;
        promptPanel.setVisible(false);
        promptChoices.removeAll();
        updateEnabledState();
    }

    private static String abbrev(String s) {
        String x = s.replace('\n', ' ').trim();
        return x.length() > 48 ? x.substring(0, 48) + "…" : x;
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ── sending ───────────────────────────────────────────────────────────────

    private void doSend(ActionEvent e) {
        if (composerAction == ComposerAction.STOP) {
            String failure = session.interruptForegroundStatement();
            if (failure != null)
                DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Stop statement", failure);
            updateEnabledState();
            area.requestFocusInWindow();
            return;
        }
        String line = area.composerText();
        NaruInputRequest r = shownFor;
        if (line.isEmpty() && attachedFiles.isEmpty()) {
            return;
        }
        // A directive is not a message. Route it to the engine as a statement now — even while
        // the agent is mid-turn — instead of letting it fall through to the queue, where it would
        // be delivered as a prompt and answered by the model (the "/model read as a prompt" bug).
        if (NaruSessionModel.isDirective(line)) {
            // The engine call runs on a worker, so the result — and any failure dialog — only
            // arrives later. The draft is cleared now because the line has been handed over.
            String rejection = session.submitDirective(line, failure -> {
                if (failure != null) {
                    DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Directive", failure);
                }
                updateEnabledState();
            });
            if (rejection != null) {
                DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Directive", rejection);
            } else {
                area.clearForSend();
            }
            updateEnabledState();
            SwingUtilities.invokeLater(() -> {
                if (area.isShowing()) area.requestFocusInWindow();
                scheduleRefreshComposerFocus();
            });
            return;
        }
        String outgoing = line;
        java.util.List<String> images = java.util.List.of();
        if (!attachedFiles.isEmpty()) {
            try {
                java.util.List<java.nio.file.Path> textFiles = MessageAttachments.textAttachments(attachedFiles);
                java.util.List<java.nio.file.Path> imageFiles = MessageAttachments.imageAttachments(attachedFiles);
                if (!textFiles.isEmpty()) {
                    outgoing = MessageAttachments.compose(line, textFiles);
                }
                images = MessageAttachments.encodeImages(imageFiles);
                if (outgoing.isBlank() && !images.isEmpty()) {
                    outgoing = "Please review the attached image(s).";
                }
            } catch (MessageAttachments.AttachmentException ex) {
                reason.setText("<html><i>" + escape(ex.getMessage()) + "</i></html>");
                reason.setForeground(UiTheme.danger());
                return;
            }
        }
        boolean accepted;
        // ask submit() where the line belongs: a restored session parks its conversation task on
        // input without ever handing us a request, and a queue nobody drains looks like a dropped
        // message. answerTargetTaskId() covers both the request and that park.
        long answerTarget = session.answerTargetTaskId();
        if (r != null) {
            clearPrompt();
            session.echoAndDeliver(outgoing, images, r);
            accepted = true;
        } else if (session.canAcceptInput()
                && (answerTarget < 0 || selectedTaskId <= 0 || selectedTaskId == answerTarget)) {
            session.submit(outgoing, images);
            accepted = true;
        } else if (images.isEmpty()) {
            accepted = queueDraft(outgoing);
        } else {
            accepted = false;
            reason.setText("<html><i>Image attachments cannot be queued while the agent is working; send when it asks for input.</i></html>");
            reason.setForeground(UiTheme.danger());
        }
        if (accepted) {
            area.clearForSend();
            if (!attachedFiles.isEmpty()) {
                clearAttachments();
            }
        } else {
            // Never clear a message that no task accepted. The old path dropped it on the
            // floor and looked exactly like a successful send.
            String why = session.inputDisabledReason();
            if (why == null) why = "no task is available to receive this message";
            reason.setText("<html><i>" + escape(why) + "</i></html>");
            reason.setForeground(UiTheme.danger());
        }
        updateEnabledState();
        // Submission changes task state asynchronously; return focus after Swing has applied
        // the enabled-state update so the next keystroke always goes back to the composer.
        SwingUtilities.invokeLater(() -> {
            if (area.isShowing()) area.requestFocusInWindow();
            scheduleRefreshComposerFocus();
        });
    }

    private boolean queueDraft(String draft) {
        NaruTask task = queueTargetTask();
        if (draft.isBlank() || task == null) return false;
        try {
            task.queueMessage(draft);
            // The queued line belongs in the conversation immediately. It will be delivered
            // when the task next asks for input; noteQueued() also records the echo so the
            // delivered copy is not drawn a second time.
            session.noteQueued(draft, task.id());
            updateEnabledState();
            area.requestFocusInWindow();
            return true;
        } catch (RuntimeException ex) {
            DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Message queue", String.valueOf(ex.getMessage()));
            return false;
        }
    }

    private void editQueue() {
        NaruTask task = selectedTask();
        if (task == null) return;
        DefaultListModel<String> rows = new DefaultListModel<>();
        task.queuedMessages().forEach(rows::addElement);
        JList<String> list = new JList<>(rows);
        list.setSelectionMode(javax.swing.ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        list.setVisibleRowCount(8);
        JButton edit = new JButton("Edit");
        JButton remove = new JButton("Delete");
        JButton merge = new JButton("Merge selected");
        JDialog dialog = DesktopDialog.create(SwingUtilities.getWindowAncestor(this), "Queued messages");
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(edit);
        actions.add(merge);
        actions.add(remove);
        edit.addActionListener(e -> {
            int i = list.getSelectedIndex();
            if (i < 0) return;
            String value = DesktopDialog.promptText(SwingUtilities.getWindowAncestor(this), "Edit queued message", "Message", rows.get(i));
            if (value != null && !value.isBlank()) {
                task.editQueuedMessage(i, value);
                rows.set(i, value);
                updateEnabledState();
            }
        });
        remove.addActionListener(e -> {
            int[] selected = list.getSelectedIndices();
            for (int i = selected.length - 1; i >= 0; i--) {
                task.deleteQueuedMessage(selected[i]);
                rows.remove(selected[i]);
            }
            updateEnabledState();
        });
        merge.addActionListener(e -> {
            int[] selected = list.getSelectedIndices();
            if (selected.length < 2) return;
            for (int i = 1; i < selected.length; i++)
                if (selected[i] != selected[0] + i) {
                    DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Message queue", "Select adjacent messages to merge.");
                    return;
                }
            task.mergeQueuedMessages(selected[0], selected[selected.length - 1]);
            String merged = String.join("\n\n", java.util.Arrays.stream(selected).mapToObj(rows::get).toList());
            for (int i = selected.length - 1; i >= selected[0]; i--) rows.remove(i);
            rows.add(selected[0], merged);
            list.setSelectedIndex(selected[0]);
            updateEnabledState();
        });
        JPanel body = new JPanel(new BorderLayout(8, 8));
        body.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        JLabel hint = new JLabel("Queued messages are sent in order when this task next asks for input.");
        body.add(hint, BorderLayout.NORTH);
        body.add(new JScrollPane(list), BorderLayout.CENTER);
        body.add(actions, BorderLayout.SOUTH);
        DesktopDialog.setBody(dialog, body);
        DesktopDialog.showCentered(dialog, SwingUtilities.getWindowAncestor(this), 560, 360);
    }

    private NaruTask selectedTask() {
        if (selectedTaskId >= 0 && session.session() != null) {
            NaruTask t = session.session().findTask(selectedTaskId).orNull();
            if (t != null) return t;
        }
        NaruInputRequest pending = session.pendingRequest();
        if (pending != null) {
            return pending.task();
        }
        return foregroundTask();
    }

    private NaruTask foregroundTask() {
        var current = session.session();
        if (current == null) return null;
        try {
            return current.findTask(current.foregroundTaskId()).orNull();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private NaruTask queueTargetTask() {
        NaruTask selected = selectedTask();
        return selected == null || selected.isCompleted() ? foregroundTask() : selected;
    }

    private void updateEnabledState() {
        String why = session.inputDisabledReason();
        NaruInputRequest pending = session.pendingRequest();
        boolean matchesTask = pending != null && (selectedTaskId <= 0 || selectedTaskId == pending.task().id());
        boolean can = session.canAcceptInput() && matchesTask;
        NaruTask task = queueTargetTask();
        NaruTask foreground = foregroundTask();
        boolean canQueue = session.isRunning() && task != null && !task.isCompleted();
        area.setEnabled(session.isRunning());
        String text = area.composerText();
        boolean hasText = !text.isBlank();
        boolean hasAttachments = !attachedFiles.isEmpty();
        boolean hasInput = hasText || hasAttachments;
        boolean directive = hasText && NaruSessionModel.isDirective(text);
        boolean busy = false;
        try {
            busy = foreground != null && !foreground.isCompleted()
                    && foreground.status() == net.thevpc.naru.api.scheduler.NaruTaskStatus.RUNNING;
        } catch (RuntimeException ignored) {
        }
        // The engine's task state is polled, and a turn that is streaming tokens can sit in a
        // state the poll never reads as RUNNING — the worker parks between ticks, and the
        // foreground pointer is not always the task doing the work. The desktop sees the output
        // itself, so live output counts as busy too: that is what turns Send into Stop while
        // the agent is still writing.
        if (!busy && canQueue && session.isStreamingOutput()) busy = true;
        // A directive runs against the conversation whether or not it is busy, so it gets its own
        // action rather than being mistaken for something to enqueue.
        if (directive && session.isRunning()) composerAction = ComposerAction.RUN;
        else if (can) composerAction = ComposerAction.SEND;
        else if (busy && !hasInput) composerAction = ComposerAction.STOP;
        else if (canQueue && hasInput) composerAction = ComposerAction.ENQUEUE;
        else composerAction = ComposerAction.DISABLED;
        send.setEnabled(composerAction != ComposerAction.DISABLED);
        // Icon only, never a word: the tools row has to survive an interface size that doubles the
        // text width, and the tooltip below is what carries the meaning.
        send.setIcon(switch (composerAction) {
            case RUN -> IconFactory.of(IconFactory.Kind.RUN);
            case SEND, DISABLED -> IconFactory.of(IconFactory.Kind.SEND);
            case ENQUEUE -> IconFactory.of(IconFactory.Kind.QUEUE);
            case STOP -> IconFactory.of(IconFactory.Kind.STOP);
        });
        send.setText("");
        send.getAccessibleContext().setAccessibleName(switch (composerAction) {
            case RUN -> "Run directive";
            case SEND -> "Send";
            case ENQUEUE -> "Enqueue";
            case STOP -> "Stop";
            case DISABLED -> "Send";
        });
        send.setToolTipText(switch (composerAction) {
            case RUN -> "Run this directive on the conversation now";
            case SEND -> "Send to the task waiting for input";
            case ENQUEUE -> "Queue this message for the task's next prompt";
            case STOP -> "Stop the current statement and return to interactive mode";
            case DISABLED -> "Select a task that can accept or queue input";
        });
        if (composerAction == ComposerAction.STOP) {
            send.setBackground(UiTheme.danger());
            send.setForeground(UiTheme.onAccent());
        } else {
            refreshThemePalette();
        }
        int queueSize = task == null ? 0 : task.queuedMessages().size();
        // the count is the whole message; the words are what an interface size grows past first
        queued.setIcon(IconFactory.of(IconFactory.Kind.QUEUE));
        queued.setText(String.valueOf(queueSize));
        queued.setToolTipText(queueSize + " queued message(s) — click to review them");
        queued.getAccessibleContext().setAccessibleName(queueSize + " queued messages");
        queued.setVisible(queueSize > 0);
        queued.setEnabled(task != null);
        if (can) {
            reason.setText(" ");
        } else {
            if (canQueue)
                why = hasInput ? "Agent is working. This message will be enqueued." : "Agent is working. Stop is available.";
            else if (pending != null && !matchesTask)
                why = "Select task #" + pending.task().id() + " to answer its question";
            reason.setText("<html><i>" + escape(why) + "</i></html>");
            reason.setForeground(canQueue ? UiTheme.textMuted() : UiTheme.danger());
        }
    }

    private void applySelectedModel() {
        var key = (net.thevpc.naru.api.model.NaruModelKey) model.getClientProperty("selectedModel");
        if (key == null || selectedTaskId < 0 || session.session() == null) return;
        var task = session.session().findTask(selectedTaskId).orNull();
        if (task == null) return;
        try {
            task.model(new net.thevpc.naru.api.model.NaruModelConfig(key));
            // changing the model is silent: the status bar's model label only knows what a finished call
            // reported, so the picker has to ask for a re-read.
            session.refreshModelLabel();
        } catch (RuntimeException ex) {
            DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Model", String.valueOf(ex.getMessage()));
        }
    }

    @Override
    public void sessionModelChanged() {
        refreshModels();
        refreshModes();
        thinking.refresh();
        updateEnabledState();
    }

    private void refreshModels() {
        if (session.session() == null) return;
        var task = selectedTaskId < 0 ? null : session.session().findTask(selectedTaskId).orNull();
        new javax.swing.SwingWorker<NaruModelKey, Void>() {
            NaruModelKey current;
            protected NaruModelKey doInBackground() {
                return current = task == null || task.model() == null ? null : task.model().key();
            }

            protected void done() {
                model.setEnabled(true);
                model.putClientProperty("selectedModel", current);
                // The button names the model it will change. The header used to, and then the header went
                // away; a bare glyph left the reader to open the picker just to ask which model is live. The
                // key stays in the tooltip because a provider/model:tag is the longest text this row holds.
                model.setIcon(IconFactory.of(IconFactory.Kind.MODEL));
                model.setText(ModelIcons.buttonLabel(current == null ? null : current.provider(),
                        current == null ? null : current.model(), 22));
                String absent = absentProvidersSummary();
                int hidden = hiddenFromListing();
                model.setToolTipText((current == null ? "No model selected" : current.toString())
                        + " · " + modelInfos.size() + " models exposed by providers registered for this session"
                        // the count above is what the session fetched, so a model the reader hid says
                        // where it went instead of leaving the picker listing one short
                        + (hidden == 0 ? "" : " · " + hidden + " hidden by this project's picker settings")
                        + (modelCatalogFailure == null ? "" : " · model list failed: " + modelCatalogFailure)
                        + (absent == null ? "" : " · " + absent));
            }
        }.execute();
        if (modelCatalogSession != session.session()) {
            if (!modelCatalogLoading) {
                modelCatalogLoading = true;
                model.setEnabled(false);
                model.setIcon(IconFactory.of(IconFactory.Kind.MODEL));
                model.setText("Loading…");
                model.setToolTipText("Loading the model list…");
                var owner = session.session();
                new javax.swing.SwingWorker<java.util.List<net.thevpc.naru.api.model.NaruModelInfo>, Void>() {
                    protected java.util.List<net.thevpc.naru.api.model.NaruModelInfo> doInBackground() {
                        return java.util.List.copyOf(owner.registry().modelsInfos(owner));
                    }

                    protected void done() {
                        modelCatalogLoading = false;
                        if (session.session() != owner) return;
                        try {
                            modelInfos = get();
                            modelCatalogSession = owner;
                            modelCatalogFailure = null;
                        } catch (Exception ex) {
                            modelCatalogFailure = catalogFailure(ex);
                            modelCatalogSession = owner;
                        }
                        model.setEnabled(true);
                        refreshModels();
                    }
                }.execute();
            }
            return;
        }
    }

    /**
     * Fill the mode combo from the registry and show the selected task's mode.
     *
     * <p>The list is the engine's own — modes are declared by extensions and by the project, so a
     * hard-coded trio of names silently disagreed with any session that had others. Refilling only
     * when the set changed keeps the popup from collapsing under the reader's cursor.
     */
    private void refreshModes() {
        NaruTask task = null;
        try {
            task = selectedTask();
        } catch (RuntimeException stopped) {
            task = null;
        }
        String current = null;
        try {
            current = task == null || task.promptMode() == null ? null : task.promptMode().name();
        } catch (RuntimeException stopped) {
            current = null;
        }
        java.util.List<String> names = new java.util.ArrayList<>();
        var owner = session.session();
        if (owner != null) {
            try {
                names.addAll(owner.registry().modeNames());
            } catch (RuntimeException ignored) {
                // a registry that cannot answer keeps whatever the combo already holds
            }
        }
        if (names.isEmpty()) {
            names.add(net.thevpc.naru.api.mode.NaruPromptMode.DEFAULT);
        }
        modeSyncRunning = true;
        try {
            java.util.List<String> shown = new java.util.ArrayList<>();
            for (int i = 0; i < agentMode.getItemCount(); i++) {
                shown.add(agentMode.getItemAt(i));
            }
            if (!shown.equals(names)) {
                agentMode.removeAllItems();
                for (String n : names) {
                    agentMode.addItem(n);
                }
            }
            if (current != null && names.contains(current)) {
                agentMode.setSelectedItem(current);
            } else if (agentMode.getSelectedItem() == null) {
                agentMode.setSelectedIndex(0);
            }
        } finally {
            modeSyncRunning = false;
        }
        // A mode belongs to a task; with none selected there is nothing for the choice to mean.
        agentMode.setEnabled(task != null && owner != null);
        NaruInputMode shownMode = NaruInputMode.LINE;
        try {
            if (task != null && task.inputMode() != null) {
                shownMode = task.inputMode();
            }
        } catch (RuntimeException stopped) {
            shownMode = NaruInputMode.LINE;
        }
        inputMode.setText(shownMode == NaruInputMode.BLOC ? "BLOC" : "LINE");
        inputMode.setToolTipText(shownMode == NaruInputMode.BLOC
                ? "BLOC input mode — collect lines until /buffer off switches back to LINE"
                : "LINE input mode — /buffer on switches to BLOC");
    }

    /** Open the model picker, as the composer's model button does. */
    public void openModelPicker() {
        chooseModel();
    }

    private void chooseModel() {
        if (session.session() == null) return;
        if (modelCatalogLoading) {
            DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Models", "Loading the model list…");
            return;
        }
        modelCatalogLoading = true;
        model.setEnabled(false);
        model.setText(ModelIcons.glyph(null) + " loading…");
        final var owner = session.session();
        new javax.swing.SwingWorker<java.util.List<net.thevpc.naru.api.model.NaruModelInfo>, Void>() {
            protected java.util.List<net.thevpc.naru.api.model.NaruModelInfo> doInBackground() {
                return java.util.List.copyOf(owner.registry().modelsInfos(owner));
            }
            protected void done() {
                modelCatalogLoading = false;
                if (session.session() != owner) return;
                try {
                    modelInfos = get();
                    modelCatalogSession = owner;
                    modelCatalogFailure = null;
                } catch (Exception ex) {
                    modelCatalogFailure = catalogFailure(ex);
                    modelCatalogSession = owner;
                }
                model.setEnabled(true);
                refreshModels();
                showModelChooser();
            }
        }.execute();
        return;
    }

    private void showModelChooser() {
        if (modelInfos == null) modelInfos = java.util.List.of();
        // the view axis: what this project's reader chose not to see, and the filters they left the
        // chooser on last time. Neither is a policy — the engine's own refusal is a model.filter.*
        // key, and it applies whether or not this listing shows the model.
        final ModelViewPreferences viewPrefs = modelViewPreferences();
        java.util.List<net.thevpc.naru.api.model.NaruModelInfo> visible = viewPrefs.visible(modelInfos);
        final int hiddenCount = modelInfos.size() - visible.size();
        // most recent first; the picker is mostly used to go back to one of a few models
        final java.util.List<String> recent = recentModels(viewPrefs);
        final NaruModelKey current = (NaruModelKey) model.getClientProperty("selectedModel");
        final javax.swing.JLabel emptyLabel = new javax.swing.JLabel("No models match the filters.");
        emptyLabel.setHorizontalAlignment(javax.swing.SwingConstants.CENTER);
        emptyLabel.setForeground(javax.swing.UIManager.getColor("Label.disabledForeground"));
        DefaultListModel<net.thevpc.naru.api.model.NaruModelInfo> rows = new DefaultListModel<>();
        DefaultListModel<net.thevpc.naru.api.model.NaruModelInfo> all = new DefaultListModel<>();
        visible.forEach(info -> {
            rows.addElement(info);
            all.addElement(info);
        });
        JList<net.thevpc.naru.api.model.NaruModelInfo> list = new JList<>(rows);
        list.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer((l, value, index, selected, focus) -> {
            var cap = value.capabilities();
            String features = cap == null ? "" : String.join(" ", java.util.stream.Stream.of(cap.isVision() ? "V" : null, cap.isTools() ? "T" : null, cap.isThinking() ? "R" : null, cap.isEmbedding() ? "E" : null).filter(java.util.Objects::nonNull).toList());
            long configuredContext = configuredContextLength(value);
            long reportedContext = cap == null ? -1 : cap.contextLength();
            boolean local = isLocal(value);
            String context = contextLabel(configuredContext, reportedContext, local);
            String contextTip = contextTip(configuredContext, reportedContext, local);
            String meta = String.join(" · ", java.util.stream.Stream.of(value.quantization(), value.parameterSize(), context, features, rateStatus(value.provider())).filter(s -> s != null && !s.isBlank()).toList());
            boolean isCurrent = current != null && current.equals(value.key());
            String mark = isCurrent ? " <small>✓ current</small>"
                    : recent.contains(String.valueOf(value.key())) ? " <small>· recent</small>" : "";
            JLabel label = new JLabel("<html><b><font color='" + ModelIcons.colorHex(value.provider()) + "'>" + ModelIcons.glyph(value.provider()) + "</font> "
                    + value.provider() + "/" + value.model() + "</b>" + mark + " <small>" + meta + "</small></html>");
            label.setOpaque(true);
            label.setBackground(selected ? l.getSelectionBackground() : l.getBackground());
            label.setForeground(selected ? l.getSelectionForeground() : l.getForeground());
            label.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
            label.setToolTipText(value.provider() + "/" + value.model() + " — " + meta + " — " + contextTip);
            return label;
        });
        javax.swing.JTextField filter = new javax.swing.JTextField();
        filter.putClientProperty("JTextField.placeholderText", "Search models…  ↑↓ to move, Enter to use, Esc to close");
        filter.putClientProperty("JTextField.showClearButton", true);
        JLabel matchCount = new JLabel();
        matchCount.setForeground(UiPalette.muted());
        if (modelCatalogLoading) {
            DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Models", "Loading the model list…");
            return;
        }
        java.util.List<String> allProviderNames0 = new java.util.ArrayList<>();
        try {
            for (var p : session.session().registry().modelProviders().values()) {
                if (p != null && p.name() != null) allProviderNames0.add(p.name());
            }
        } catch (RuntimeException ignored) {
        }
        visible.stream().map(net.thevpc.naru.api.model.NaruModelInfo::provider).filter(java.util.Objects::nonNull).forEach(allProviderNames0::add);
        final java.util.List<String> allProviderNames = allProviderNames0.stream().filter(java.util.Objects::nonNull).distinct().sorted(String.CASE_INSENSITIVE_ORDER).collect(java.util.stream.Collectors.toList());
        java.util.Set<String> providersWithModels = new java.util.LinkedHashSet<>();
        visible.stream().map(net.thevpc.naru.api.model.NaruModelInfo::provider).filter(java.util.Objects::nonNull).forEach(providersWithModels::add);

        javax.swing.JCheckBox allProvidersFlag = new javax.swing.JCheckBox("Show providers without models", true);
        selectedModelProviders.clear();
        // remembered from the last time this project's chooser was open, kept to the providers that
        // still exist: a provider unregistered since then must not be silently selected as an empty
        // checkbox, and no remembered list at all means every provider this session can offer
        String rememberedProviders = viewPrefs.filter("providers");
        for (String name : allProviderNames) {
            if (rememberedProviders == null || rememberedProviders.isEmpty()) {
                selectedModelProviders.add(name);
            } else if (rememberedProviders.contains("\n" + name + "\n")) {
                selectedModelProviders.add(name);
            }
        }
        allProvidersFlag.setSelected(!"false".equals(viewPrefs.filter("showEmptyProviders")));

        javax.swing.JTextField providerFilter = new javax.swing.JTextField();
        providerFilter.setFont(providerFilter.getFont().deriveFont(11f));
        providerFilter.putClientProperty("JTextField.placeholderText", "Filter providers…");

        javax.swing.JPanel providerBoxPanel = new javax.swing.JPanel();
        providerBoxPanel.setLayout(new javax.swing.BoxLayout(providerBoxPanel, javax.swing.BoxLayout.Y_AXIS));
        javax.swing.JScrollPane providerScroll = new javax.swing.JScrollPane(providerBoxPanel);
        providerScroll.setBorder(null);
        providerScroll.setPreferredSize(new java.awt.Dimension(200, 120));

        Runnable[] refilterHolder = new Runnable[1];
        Runnable rebuildProviders = () -> {
            providerBoxPanel.removeAll();
            String q = providerFilter.getText().trim().toLowerCase(java.util.Locale.ROOT);
            java.util.List<String> names = allProvidersFlag.isSelected()
                    ? new java.util.ArrayList<>(allProviderNames)
                    : new java.util.ArrayList<>(providersWithModels);
            for (String name : names) {
                if (!q.isEmpty() && !name.toLowerCase(java.util.Locale.ROOT).contains(q)) continue;
                javax.swing.JCheckBox cb = new javax.swing.JCheckBox(ModelIcons.glyph(name) + "  " + name);
                cb.setForeground(ModelIcons.color(name));
                cb.setSelected(selectedModelProviders.contains(name) || selectedModelProviders.isEmpty());
                cb.addActionListener(e -> {
                    if (cb.isSelected()) selectedModelProviders.add(name);
                    else selectedModelProviders.remove(name);
                    refilterHolder[0].run();
                });
                providerBoxPanel.add(cb);
            }
            providerBoxPanel.revalidate();
            providerBoxPanel.repaint();
        };

        javax.swing.JCheckBox srcLocal = new javax.swing.JCheckBox("Local");
        javax.swing.JCheckBox srcRemote = new javax.swing.JCheckBox("Remote");
        javax.swing.JPanel sourcePanel = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
        sourcePanel.setBorder(javax.swing.BorderFactory.createTitledBorder("Sources (none = all)"));
        sourcePanel.add(srcLocal); sourcePanel.add(srcRemote);
        sourcePanel.add(allProvidersFlag);

        javax.swing.JCheckBox capVision = new javax.swing.JCheckBox("Vision");
        javax.swing.JCheckBox capTools = new javax.swing.JCheckBox("Tools");
        javax.swing.JCheckBox capReasoning = new javax.swing.JCheckBox("Reasoning");
        javax.swing.JCheckBox capEmbeddings = new javax.swing.JCheckBox("Embeddings");
        javax.swing.JCheckBox capFree = new javax.swing.JCheckBox("Free");
        javax.swing.JPanel capPanel = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
        capPanel.setBorder(javax.swing.BorderFactory.createTitledBorder("Capabilities (all selected = AND)"));
        capPanel.add(capVision); capPanel.add(capTools); capPanel.add(capReasoning); capPanel.add(capEmbeddings); capPanel.add(capFree);

        javax.swing.JComboBox<String> sort = new javax.swing.JComboBox<>(new String[]{"Name", "Context size"});
        String rememberedSort = viewPrefs.filter("sort");
        if (rememberedSort != null) {
            sort.setSelectedItem(rememberedSort);
        }
        String rememberedText = viewPrefs.filter("text");
        if (rememberedText != null) {
            filter.setText(rememberedText);
        }
        srcLocal.setSelected("true".equals(viewPrefs.filter("local")));
        srcRemote.setSelected("true".equals(viewPrefs.filter("remote")));
        capVision.setSelected("true".equals(viewPrefs.filter("vision")));
        capTools.setSelected("true".equals(viewPrefs.filter("tools")));
        capReasoning.setSelected("true".equals(viewPrefs.filter("reasoning")));
        capEmbeddings.setSelected("true".equals(viewPrefs.filter("embeddings")));
        capFree.setSelected("true".equals(viewPrefs.filter("free")));
        JDialog dialog = DesktopDialog.create(SwingUtilities.getWindowAncestor(this), "Choose model");
        filter.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private void apply() {
                String q = filter.getText().trim().toLowerCase(java.util.Locale.ROOT);
                rows.clear();
                java.util.List<net.thevpc.naru.api.model.NaruModelInfo> matches = new java.util.ArrayList<>();
                for (int i = 0; i < all.size(); i++) {
                    var x = all.get(i);
                    String hay = x.toString() + " " + x.quantization() + " " + x.parameterSize() + " " + x.family() + " " + (x.capabilities() == null ? "" : x.capabilities().keys());
                    boolean providerMatch = selectedModelProviders.isEmpty() || selectedModelProviders.contains(x.provider());
                    boolean anySourceSelected = srcLocal.isSelected() || srcRemote.isSelected();
                    boolean sourceMatch;
                    if (!anySourceSelected) {
                        sourceMatch = true;
                    } else {
                        sourceMatch = (srcLocal.isSelected() && isLocal(x))
                                || (srcRemote.isSelected() && !isLocal(x));
                    }
                    boolean capMatch = true;
                    if (capVision.isSelected() && !(x.capabilities() != null && x.capabilities().isVision())) capMatch = false;
                    if (capTools.isSelected() && !(x.capabilities() != null && x.capabilities().isTools())) capMatch = false;
                    if (capReasoning.isSelected() && !(x.capabilities() != null && x.capabilities().isThinking())) capMatch = false;
                    if (capEmbeddings.isSelected() && !(x.capabilities() != null && x.capabilities().isEmbedding())) capMatch = false;
                    if (capFree.isSelected() && !isFreeModel(x)) capMatch = false;
                    if (providerMatch && sourceMatch && capMatch && hay.toLowerCase(java.util.Locale.ROOT).contains(q))
                        matches.add(x);
                }
                if ("Context size".equals(sort.getSelectedItem()))
                    matches.sort(java.util.Comparator.comparingLong((net.thevpc.naru.api.model.NaruModelInfo x) -> {
                        long configured = configuredContextLength(x);
                        if (configured > 0) return configured;
                        return x.capabilities() == null ? 0 : x.capabilities().contextLength();
                    }).reversed());
                else {
                    matches.sort(java.util.Comparator.comparing(x -> x.provider() + "/" + x.model(), String.CASE_INSENSITIVE_ORDER));
                    if (q.isEmpty()) {
                        // stable: the recent ones lead in the order they were used, the rest stay sorted
                        matches.sort(java.util.Comparator.comparingInt(x -> {
                            int at = recent.indexOf(String.valueOf(x.key()));
                            return at < 0 ? Integer.MAX_VALUE : at;
                        }));
                    }
                }
                rows.clear();
                rows.addAll(matches);
                matchCount.setText(matches.size() + " of " + all.size() + " models");
                // keep a row selected so Enter always means something: the best match while the
                // reader types, the live model when the search is empty
                int keep = matches.isEmpty() ? -1 : 0;
                for (int i = 0; q.isEmpty() && current != null && i < matches.size(); i++) {
                    if (current.equals(matches.get(i).key())) keep = i;
                }
                if (keep >= 0) {
                    list.setSelectedIndex(keep);
                    list.ensureIndexIsVisible(keep);
                }
                if (matches.isEmpty()) {
                    String reason = emptyListingReason();
                    String base = reason == null ? "No models match the filters." : reason;
                    int hidden = hiddenCount;
                    emptyLabel.setText(base + (hidden == 0 ? ""
                            : " · " + hidden + " more hidden by this project's picker settings"));
                    emptyLabel.setVisible(true);
                } else {
                    emptyLabel.setVisible(false);
                }
            }

            public void insertUpdate(javax.swing.event.DocumentEvent e) {
                apply();
            }

            public void removeUpdate(javax.swing.event.DocumentEvent e) {
                apply();
            }

            public void changedUpdate(javax.swing.event.DocumentEvent e) {
                apply();
            }
        });
        JButton select = new JButton("Use model");
        select.addActionListener(e -> {
            var value = list.getSelectedValue();
            if (value != null) {
                model.putClientProperty("selectedModel", value.key());
                applySelectedModel();
                rememberRecentModel(viewPrefs, recent, String.valueOf(value.key()));
            }
            dialog.dispose();
        });
        // the search field keeps the focus; the arrows and Enter reach the list through it
        bindFilterKey(filter, "DOWN", "model-next", () -> moveSelection(list, 1));
        bindFilterKey(filter, "UP", "model-previous", () -> moveSelection(list, -1));
        bindFilterKey(filter, "PAGE_DOWN", "model-page-down", () -> moveSelection(list, 10));
        bindFilterKey(filter, "PAGE_UP", "model-page-up", () -> moveSelection(list, -10));
        bindFilterKey(filter, "ENTER", "model-use", select::doClick);
        list.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("ENTER"), "model-use");
        list.getActionMap().put("model-use", new javax.swing.AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) { select.doClick(); }
        });
        list.addMouseListener(new java.awt.event.MouseAdapter() {
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) select.doClick();
            }
        });
        JPanel body = new JPanel(new BorderLayout(6, 6));
        body.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        JPanel top = new JPanel(new BorderLayout(0, 6));
        JPanel filters = new JPanel(new BorderLayout(5, 5));
        filters.add(filter, BorderLayout.SOUTH);
        javax.swing.JButton selectAllProviders = new javax.swing.JButton("All");
        javax.swing.JButton selectNoProviders = new javax.swing.JButton("None");
        selectAllProviders.setFont(selectAllProviders.getFont().deriveFont(10f));
        selectNoProviders.setFont(selectNoProviders.getFont().deriveFont(10f));
        selectAllProviders.addActionListener(e -> {
            for (java.awt.Component c : providerBoxPanel.getComponents()) {
                if (c instanceof javax.swing.JCheckBox cb) {
                    cb.setSelected(true);
                    String name = cb.getText().replaceFirst("^\\S+\\s+", "");
                    selectedModelProviders.add(name);
                }
            }
            refilterHolder[0].run();
        });
        selectNoProviders.addActionListener(e -> {
            selectedModelProviders.clear();
            for (java.awt.Component c : providerBoxPanel.getComponents()) {
                if (c instanceof javax.swing.JCheckBox cb) cb.setSelected(false);
            }
            refilterHolder[0].run();
        });
        javax.swing.JPanel providerButtons = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 2, 0));
        providerButtons.setOpaque(false);
        providerButtons.add(selectAllProviders);
        providerButtons.add(selectNoProviders);

        JPanel providerPanel = new JPanel(new BorderLayout(4, 4));
        providerPanel.setBorder(javax.swing.BorderFactory.createTitledBorder("Providers (none = all)"));
        javax.swing.JPanel providerNorth = new javax.swing.JPanel(new BorderLayout(4, 2));
        providerNorth.setOpaque(false);
        providerNorth.add(providerFilter, BorderLayout.CENTER);
        providerNorth.add(providerButtons, BorderLayout.EAST);
        providerPanel.add(providerNorth, BorderLayout.NORTH);
        providerPanel.add(providerScroll, BorderLayout.CENTER);
        providerPanel.add(allProvidersFlag, BorderLayout.SOUTH);

        JPanel facets = new JPanel(new java.awt.GridLayout(1, 3, 6, 6));
        facets.add(providerPanel);
        facets.add(sourcePanel);
        facets.add(capPanel);
        filters.add(facets, BorderLayout.NORTH);
        // The facets are for narrowing a long catalogue; most picks are a few typed letters. They
        // stay folded unless one of them is already narrowing the list, which must be visible.
        boolean facetActive = srcLocal.isSelected() || srcRemote.isSelected() || capVision.isSelected()
                || capTools.isSelected() || capReasoning.isSelected() || capEmbeddings.isSelected()
                || capFree.isSelected() || rememberedProviders != null && !rememberedProviders.isEmpty();
        facets.setVisible(facetActive);
        javax.swing.JToggleButton showFilters = new javax.swing.JToggleButton("Filters", facetActive);
        showFilters.setFocusable(false);
        showFilters.setToolTipText("Narrow by provider, source and capability");
        showFilters.addActionListener(e -> {
            facets.setVisible(showFilters.isSelected());
            dialog.getContentPane().revalidate();
            filter.requestFocusInWindow();
        });
        JPanel titleAndSort = new JPanel(new BorderLayout(5, 0));
        titleAndSort.add(matchCount, BorderLayout.CENTER);
        JPanel sortBox = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        sortBox.setOpaque(false);
        sortBox.add(showFilters);
        sortBox.add(new JLabel("Sort:"));
        sortBox.add(sort);
        sort.setFocusable(false);
        titleAndSort.add(sortBox, BorderLayout.EAST);
        top.add(filters, BorderLayout.NORTH);
        top.add(titleAndSort, BorderLayout.SOUTH);
        java.awt.event.ActionListener refilter = e -> {
            String q = filter.getText();
            filter.setText(q + " ");
            filter.setText(q);
        };
        refilterHolder[0] = () -> refilter.actionPerformed(null);
        allProvidersFlag.addActionListener(e -> rebuildProviders.run());
        providerFilter.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { rebuildProviders.run(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { rebuildProviders.run(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { rebuildProviders.run(); }
        });
        rebuildProviders.run();
        srcLocal.addActionListener(refilter);
        srcRemote.addActionListener(refilter);
        capVision.addActionListener(refilter);
        capTools.addActionListener(refilter);
        capReasoning.addActionListener(refilter);
        capEmbeddings.addActionListener(refilter);
        capFree.addActionListener(refilter);
        sort.addActionListener(refilter);
        // Remember where this project's reader left the picker. The provider set is only stored when
        // it is a real subset: "everything this session can offer" is what an absent entry means, so
        // writing the full list would silently hide the provider they register next week.
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent e) {
                boolean everyProvider = selectedModelProviders.size() == allProviderNames.size();
                StringBuilder names = new StringBuilder("\n");
                if (!everyProvider) {
                    for (String name : selectedModelProviders) {
                        names.append(name).append('\n');
                    }
                }
                viewPrefs.setFilter("providers", everyProvider || names.length() <= 1 ? null : names.toString());
                viewPrefs.setFilter("text", filter.getText().trim());
                viewPrefs.setFilter("sort", String.valueOf(sort.getSelectedItem()));
                viewPrefs.setFilter("local", String.valueOf(srcLocal.isSelected()));
                viewPrefs.setFilter("remote", String.valueOf(srcRemote.isSelected()));
                viewPrefs.setFilter("vision", String.valueOf(capVision.isSelected()));
                viewPrefs.setFilter("tools", String.valueOf(capTools.isSelected()));
                viewPrefs.setFilter("reasoning", String.valueOf(capReasoning.isSelected()));
                viewPrefs.setFilter("embeddings", String.valueOf(capEmbeddings.isSelected()));
                viewPrefs.setFilter("free", String.valueOf(capFree.isSelected()));
                viewPrefs.setFilter("showEmptyProviders", String.valueOf(allProvidersFlag.isSelected()));
            }
        });
        javax.swing.JPanel centerPanel = new javax.swing.JPanel(new java.awt.BorderLayout());
        javax.swing.JScrollPane listScroll = new javax.swing.JScrollPane(list);
        centerPanel.add(listScroll, java.awt.BorderLayout.CENTER);
        centerPanel.add(emptyLabel, java.awt.BorderLayout.SOUTH);
        body.add(top, BorderLayout.NORTH);
        body.add(centerPanel, BorderLayout.CENTER);
        body.add(select, BorderLayout.SOUTH);
        DesktopDialog.setBody(dialog, body);
        dialog.getRootPane().setDefaultButton(select);
        // run the filter once so the empty-list note states the real reason before the reader
        // has touched anything; without this the dialog opens claiming no filter matched
        refilterHolder[0].run();
        DesktopDialog.makeResizable(dialog);
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowOpened(java.awt.event.WindowEvent e) {
                filter.selectAll();
                filter.requestFocusInWindow();
            }
        });
        DesktopDialog.showCentered(dialog, SwingUtilities.getWindowAncestor(this), 760, 560);
    }

    private static final int RECENT_MODELS = 5;

    private static java.util.List<String> recentModels(ModelViewPreferences prefs) {
        String stored = prefs.filter("recent");
        java.util.List<String> keys = new java.util.ArrayList<>();
        if (stored != null) {
            for (String key : stored.split("\n")) if (!key.isBlank()) keys.add(key);
        }
        return keys;
    }

    private static void rememberRecentModel(ModelViewPreferences prefs, java.util.List<String> recent, String key) {
        java.util.List<String> next = new java.util.ArrayList<>(recent);
        next.remove(key);
        next.add(0, key);
        while (next.size() > RECENT_MODELS) next.remove(next.size() - 1);
        prefs.setFilter("recent", String.join("\n", next));
    }

    private static void bindFilterKey(javax.swing.JTextField field, String stroke, String name, Runnable action) {
        field.getInputMap().put(javax.swing.KeyStroke.getKeyStroke(stroke), name);
        field.getActionMap().put(name, new javax.swing.AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) { action.run(); }
        });
    }

    private static void moveSelection(JList<?> list, int delta) {
        int size = list.getModel().getSize();
        if (size == 0) return;
        int at = list.getSelectedIndex();
        int next = at < 0 ? (delta > 0 ? 0 : size - 1) : Math.max(0, Math.min(size - 1, at + delta));
        list.setSelectedIndex(next);
        list.ensureIndexIsVisible(next);
    }

    /**
     * This project's picker settings, read fresh: the settings pane can hide a provider while this
     * chooser is closed, and a cached copy would keep listing what the reader just removed. Inert
     * when no session is open, which is the same as nothing remembered.
     */
    private ModelViewPreferences modelViewPreferences() {
        net.thevpc.nuts.io.NPath dir = null;
        try {
            net.thevpc.naru.api.agent.NaruSession s = session.session();
            dir = s == null || s.agent() == null ? null : s.agent().projectDirectory();
        } catch (RuntimeException ignored) {
        }
        return ModelViewPreferences.of(dir);
    }

    /** How many of the models this session fetched are hidden from this window. */
    private int hiddenFromListing() {
        return modelInfos.size() - modelViewPreferences().visible(modelInfos).size();
    }

    private boolean isDeclaredFree(net.thevpc.naru.api.model.NaruModelInfo info) {
        var registration = registration(info.provider());
        try {
            return registration != null && Boolean.TRUE.equals(registration.free().orNull());
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean isFreeModel(net.thevpc.naru.api.model.NaruModelInfo info) {
        if (info.capabilities() != null && info.capabilities().isFree()) return true;
        if (info.model() != null && info.model().toLowerCase(java.util.Locale.ROOT).endsWith(":free")) return true;
        String p = String.valueOf(info.provider()).toLowerCase(java.util.Locale.ROOT);
        if (p.contains("ollama") || p.contains("llamacpp") || p.contains("llama-cpp") || p.contains("colibri")) return true;
        if (isDeclaredFree(info)) return true;
        return isLocal(info);
    }

    /**
     * Why the listing is empty, or null when the filters are the whole story.
     *
     * <p>A failed fetch used to report "No models match the filters", which sent the reader hunting
     * for a filter they never set. The fetch error comes first because it is the one they can act on.
     */
    private String emptyListingReason() {
        if (modelCatalogFailure != null) {
            return "The model list could not be built: " + modelCatalogFailure;
        }
        return absentProvidersSummary();
    }

    /**
     * The engine failure behind a wrapped one. {@code SwingWorker} hands back an
     * {@code ExecutionException} whose own message names nothing, and the cause's class is the part
     * worth reading: it is what tells the reader that a provider jar and the API it loads disagree.
     */
    private static String catalogFailure(Throwable t) {
        Throwable c = t.getCause();
        return (c == null ? t : c).toString();
    }

    /**
     * One line naming the providers that are registered but contributed no model to the catalog,
     * with the reason each gives. Null when every provider either listed models or has nothing to
     * report, so the common case adds no noise.
     */
    private String absentProvidersSummary() {
        var current = session.session();
        if (current == null) return null;
        java.util.List<String> listed = new java.util.ArrayList<>();
        for (var info : modelInfos) {
            if (info.provider() != null) listed.add(info.provider().toLowerCase(java.util.Locale.ROOT));
        }
        java.util.List<String> notes = new java.util.ArrayList<>();
        try {
            for (var p : current.registry().modelProviders().values()) {
                if (listed.contains(p.name().toLowerCase(java.util.Locale.ROOT))) continue;
                if (!selectedModelProviders.isEmpty() && !selectedModelProviders.contains(p.name())) continue;
                if (!p.isEnabled()) {
                    notes.add(p.name() + ": disabled");
                    continue;
                }
                String why = p.statusMessage(NaruModelContext.of(current));
                if (why != null && !why.isBlank()) {
                    notes.add(p.name() + ": " + why);
                }
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        if (notes.isEmpty()) return null;
        return "No models from — " + String.join("; ", notes);
    }

    private boolean isLocal(net.thevpc.naru.api.model.NaruModelInfo info) {
        String p = String.valueOf(info.provider()).toLowerCase(java.util.Locale.ROOT);
        if (p.contains("ollama") || p.contains("local") || p.contains("lmstudio") || p.contains("llamacpp"))
            return true;
        var r = registration(info.provider());
        if (r == null) return false;
        if (Boolean.TRUE.equals(r.local().orNull())) return true;
        // every endpoint spelling (baseUrl, endpoint, host) already folded onto url when read
        String v = r.url().orNull();
        if (v != null) {
            String x = v.toLowerCase(java.util.Locale.ROOT);
            return x.contains("localhost") || x.contains("127.0.0.1") || x.contains("::1");
        }
        return false;
    }

    private net.thevpc.naru.api.model.NaruModelRegistration registration(String provider) {
        try {
            return session.session() == null ? null : session.session().registrations().get(provider);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * What the chooser should print for a model's context window: the registration's own
     * {@code contextLength} when it sets one, because that is the value the request carries; a
     * plain {@code default} for a local endpoint that leaves it unset, because the server's
     * default (Ollama's included) is what actually runs and the model's reported maximum is not;
     * and the reported maximum for a hosted model, where that is the window.
     *
     * <p>Package-private so the label rules can be tested without building a live registry.
     */
    static String contextLabel(long configured, long reported, boolean local) {
        if (configured > 0) {
            return formatTokens(configured) + " ctx";
        }
        if (local) {
            return "default ctx";
        }
        return reported > 0 ? formatTokens(reported) + " max ctx" : "? ctx";
    }

    private static String contextTip(long configured, long reported, boolean local) {
        if (configured > 0) {
            return "Context window: " + formatTokens(configured)
                    + " tokens, from this registration's contextLength";
        }
        if (local) {
            return "No contextLength is set, so the local server's default context window applies"
                    + (reported > 0
                    ? " (the model reports " + formatTokens(reported) + " tokens maximum)"
                    : "");
        }
        if (reported > 0) {
            return "Context window: " + formatTokens(reported) + " tokens (model maximum)";
        }
        return "The model does not report a context window";
    }

    private static String formatTokens(long tokens) {
        return String.format(java.util.Locale.ROOT, "%,d", tokens);
    }

    /** The registration's contextLength when it has one, or -1 when the provider's own value applies. */
    private long configuredContextLength(net.thevpc.naru.api.model.NaruModelInfo info) {
        var registration = registration(info.provider());
        if (registration == null) {
            return -1;
        }
        try {
            Integer value = registration.contextLength().orNull();
            return value == null || value <= 0 ? -1 : value;
        } catch (RuntimeException ignored) {
            return -1;
        }
    }

    private String rateStatus(String provider) {
        for (var info : session.providerRateLimits())
            if (java.util.Objects.equals(info.providerName(), provider)) {
                for (var bucket : info.tokenBuckets()) {
                    Integer limit = bucket.getLimit().orNull(), remaining = bucket.getRemaining().orNull();
                    if (limit != null && remaining != null && limit > 0) {
                        if (remaining == 0) return "Rate limited";
                        int used = 100 - (int) Math.round(100d * remaining / limit);
                        return "Quota " + used + "% used";
                    }
                }
                var retry = info.retryAfter().orNull();
                if (retry != null) return "Retry after " + retry;
            }
        return "";
    }

    /**
     * Prompt the user to look at the transcript when output stops mid-turn.
     */
    private void chooseAttachments() {
        if (attachedFiles.size() >= MessageAttachments.MAX_FILES) {
            DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Attach files",
                    "At most " + MessageAttachments.MAX_FILES + " files can be attached to one message.");
            return;
        }
        javax.swing.JFileChooser chooser = new javax.swing.JFileChooser();
        chooser.setDialogTitle("Attach files or images");
        chooser.setMultiSelectionEnabled(true);
        if (session.sessionDir() != null) {
            java.io.File start = new java.io.File(session.sessionDir().toString());
            if (start.isDirectory()) {
                chooser.setCurrentDirectory(start);
            }
        }
        if (chooser.showOpenDialog(this) != javax.swing.JFileChooser.APPROVE_OPTION) {
            return;
        }
        String firstError = null;
        for (java.io.File selected : chooser.getSelectedFiles()) {
            String error = addAttachment(selected.toPath());
            if (error != null && firstError == null) {
                firstError = error;
            }
        }
        refreshAttachmentStrip();
        updateEnabledState();
        if (firstError != null) {
            DesktopDialog.showMessage(SwingUtilities.getWindowAncestor(this), "Attach files", firstError);
        }
    }

    /**
     * Add a file to the pending attachment list. Returns null on success, otherwise a message
     * explaining why it was refused. Package-visible so headless tests can exercise the same
     * path the chooser uses without opening a dialog.
     */
    String addAttachment(java.nio.file.Path file) {
        if (file == null) {
            return "No file selected.";
        }
        java.nio.file.Path normalized = file.toAbsolutePath().normalize();
        if (attachedFiles.contains(normalized)) {
            return null;
        }
        if (attachedFiles.size() >= MessageAttachments.MAX_FILES) {
            return "At most " + MessageAttachments.MAX_FILES + " files can be attached to one message.";
        }
        try {
            MessageAttachments.validateAttachment(normalized);
            boolean image = MessageAttachments.isImageFile(normalized);
            if (image) {
                long imageCount = 0;
                long total = Files.size(normalized);
                for (java.nio.file.Path existing : attachedFiles) {
                    if (MessageAttachments.isImageFile(existing)) {
                        imageCount++;
                        total += Files.size(existing);
                    }
                }
                if (imageCount >= MessageAttachments.MAX_IMAGES) {
                    return "At most " + MessageAttachments.MAX_IMAGES + " images can be attached to one message.";
                }
                if (total > MessageAttachments.MAX_IMAGE_TOTAL_BYTES) {
                    return "Attached images total more than "
                            + MessageAttachments.MAX_IMAGE_TOTAL_BYTES / (1024 * 1024) + " MB.";
                }
            } else {
                long total = Files.size(normalized);
                for (java.nio.file.Path existing : attachedFiles) {
                    if (!MessageAttachments.isImageFile(existing)) {
                        total += Files.size(existing);
                    }
                }
                if (total > MessageAttachments.MAX_TOTAL_BYTES) {
                    return "Attached files total more than "
                            + MessageAttachments.MAX_TOTAL_BYTES / 1024 + " KB. Remove a file or use the file read tools.";
                }
            }
        } catch (MessageAttachments.AttachmentException ex) {
            return ex.getMessage();
        } catch (java.io.IOException ex) {
            return "Could not read " + normalized.getFileName() + ": " + ex.getMessage();
        }
        attachedFiles.add(normalized);
        refreshAttachmentStrip();
        updateEnabledState();
        return null;
    }

    void removeAttachment(int index) {
        if (index >= 0 && index < attachedFiles.size()) {
            attachedFiles.remove(index);
            refreshAttachmentStrip();
            updateEnabledState();
        }
    }

    private void clearAttachments() {
        if (attachedFiles.isEmpty()) {
            return;
        }
        attachedFiles.clear();
        refreshAttachmentStrip();
    }

    private void refreshAttachmentStrip() {
        attachmentStrip.removeAll();
        for (int i = 0; i < attachedFiles.size(); i++) {
            final int index = i;
            java.nio.file.Path file = attachedFiles.get(i);
            JButton chip = new JButton(file.getFileName() + "  ×");
            chip.setToolTipText(file.toString() + (MessageAttachments.isImageFile(file)
                    ? " — image attachment, click to remove" : " — click to remove"));
            chip.putClientProperty("JButton.buttonType", "toolBarButton");
            chip.setMargin(new java.awt.Insets(1, 6, 1, 6));
            chip.setForeground(UiTheme.textMuted());
            UiFonts.apply(chip, UiFonts.CAPTION, Font.PLAIN);
            chip.getAccessibleContext().setAccessibleName("Remove attachment " + file.getFileName());
            chip.addActionListener(e -> removeAttachment(index));
            attachmentStrip.add(chip);
        }
        attachmentStrip.setVisible(!attachedFiles.isEmpty());
        if (attachedFiles.isEmpty()) {
            attach.setText("");
            attach.setToolTipText("Attach files or images to this task conversation");
        } else {
            attach.setText(String.valueOf(attachedFiles.size()));
            StringBuilder tip = new StringBuilder(attachedFiles.size() == 1 ? "1 file attached:" : attachedFiles.size() + " files attached:");
            for (java.nio.file.Path file : attachedFiles) {
                tip.append("\n").append(file.getFileName());
            }
            attach.setToolTipText(tip.toString());
        }
        revalidate();
        repaint();
    }

    int attachmentCount() {
        return attachedFiles.size();
    }

    java.util.List<String> attachmentNames() {
        java.util.List<String> names = new java.util.ArrayList<>();
        for (java.nio.file.Path file : attachedFiles) {
            names.add(file.getFileName().toString());
        }
        return names;
    }

    String attachmentButtonText() {
        return attach.getText();
    }

    public void focusInput() {
        area.requestFocusInWindow();
    }

    public void refreshThemePalette() {
        send.setBackground(UiTheme.accent());
        send.setForeground(UiTheme.onAccent());
        send.setOpaque(true);
        send.putClientProperty("JButton.buttonType", "roundRect");
        for (JButton b : new JButton[]{queued, attach}) {
            b.putClientProperty("JButton.buttonType", "toolBarButton");
            b.setForeground(UiTheme.textMuted());
        }
        model.setForeground(UiTheme.text());
        reason.setForeground(UiTheme.textMuted());
        inputMode.setForeground(UiTheme.textMuted());
        refreshAttachmentStrip();
        refreshComposerFocus();
        if (composerCard != null) {
            composerCard.repaint();
        }
        revalidate();
        repaint();
    }

    /**
     * Whether the composer card is drawing its focus ring, for a gate run that has to see it.
     */
    public boolean composerFocusRingVisible() {
        return composerFocusBorder != null;
    }

    @Override
    public void addNotify() {
        super.addNotify();
        SwingUtilities.invokeLater(() -> {
            javax.swing.JRootPane root = SwingUtilities.getRootPane(this);
            if (root != null) root.setDefaultButton(send);
            scheduleRefreshComposerFocus();
        });
    }

    public ComposerArea composer() {
        return area;
    }

    public void setSelectedTaskId(long taskId) {
        selectedTaskId = taskId;
        tagStrip.setSelectedTaskId(taskId);
        NaruTask task = selectedTask();
        thinking.setTask(task);
        refreshModels();
        refreshModes();
        NaruInputRequest pending = session.pendingRequest();
        if (pending != null && (taskId <= 0 || pending.task().id() == taskId)) showPrompt(pending);
        else if (shownFor != null) clearPrompt();
        updateEnabledState();
    }

    public void dispose() {
        session.removeListener(this);
        session.setInputListener(null);
        if (focusBorderTimer != null) focusBorderTimer.stop();
    }

    /**
     * Which grammar is painting the composer: {@code "naru"} for a command line, otherwise the
     * {@code SyntaxConstants} id of the draft's detected language.
     */
    public String composerMode() {
        return syntax.mode();
    }

    /**
     * Lines the engine could not be asked about, and the first reason. Meant for a gate run to read.
     */
    public String composerSyntaxFailure() {
        return syntax.describeFailure();
    }
}
