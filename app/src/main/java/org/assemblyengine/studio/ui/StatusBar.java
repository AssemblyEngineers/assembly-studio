package org.assemblyengine.studio.ui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Insets;
import java.util.LinkedHashMap;
import java.util.OptionalLong;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;
import org.jspecify.annotations.Nullable;

/// Keeps background work and things that need attention before the caret and engine details.
public final class StatusBar extends StudioPanel {
  private final JLabel message = Ui.small("", "text-secondary");
  private final JButton recovery = Buttons.link("", Buttons.Height.COMPACT);
  private String notice = "";
  private @Nullable ActionNotice noticeAction;
  private @Nullable ActionNotice problem;
  private final LinkedHashMap<String, ActionNotice> persistentProblems = new LinkedHashMap<>();
  private @Nullable ActionNotice work;
  private @Nullable ActionNotice result;

  private record ActionNotice(
      @Nullable String key,
      String text,
      @Nullable String id,
      @Nullable String label,
      @Nullable Runnable run) {}

  /// The message at its own width, cut with an ellipsis only when the room is short, and the action
  /// after it.
  private final class MessageRow implements java.awt.LayoutManager {
    @Override
    public void addLayoutComponent(String name, java.awt.Component component) {}

    @Override
    public void removeLayoutComponent(java.awt.Component component) {}

    @Override
    public Dimension preferredLayoutSize(java.awt.Container parent) {
      var text = message.getPreferredSize();
      var link = recovery.isVisible() ? recovery.getPreferredSize() : new Dimension();
      return new Dimension(text.width + gap() + link.width, Math.max(text.height, link.height));
    }

    @Override
    public Dimension minimumLayoutSize(java.awt.Container parent) {
      return new Dimension(0, preferredLayoutSize(parent).height);
    }

    @Override
    public void layoutContainer(java.awt.Container parent) {
      int width = parent.getWidth();
      int height = parent.getHeight();
      var link = recovery.isVisible() ? recovery.getPreferredSize() : new Dimension();
      int room = Math.max(0, width - link.width - gap());
      int text = Math.min(message.getPreferredSize().width, room);
      message.setBounds(0, 0, text, height);
      recovery.setBounds(text + gap(), (height - link.height) / 2, link.width, link.height);
    }

    private int gap() {
      return recovery.isVisible() ? StudioTheme.px("space-4") : 0;
    }
  }

  private final Timer clearMessage =
      new Timer(Tokens.get().millis("status-message-duration"), event -> message(null));
  private final JLabel right = Ui.small("", "text-secondary");
  private final JPanel opening = slot(false);
  private final JPanel tasks = slot(false);
  private final JPanel agent = slot(false);
  private final JPanel solve = slot(false);
  private final JPanel findings = slot(false);
  private final JPanel engine = slot(true);
  private final JLabel openingStage = Ui.small("", "text-secondary");
  private final Progress openingProgress = Progress.strip("Opening site");
  private final JButton openingCancel = Buttons.link("Cancel loading", Buttons.Height.COMPACT);
  private @Nullable String openingSentence;
  private int openingCompleted;
  private int openingTotal;
  private boolean previewHidden;

  public StatusBar() {
    clearMessage.setRepeats(false);
    var edge = StudioTheme.px("space-12");
    setLayout(new BorderLayout());
    StudioTheme.bg(this, "surface-base");
    setBorder(Ui.pad(0, edge, 0, edge));
    setPreferredSize(new Dimension(0, StudioTheme.px("status-height")));
    // The recovery action and Cancel loading come and go with their message.
    FocusReturn.install(this);
    message.putClientProperty("html.disable", true);
    message.setName("statusMessage");

    var openingRail =
        new StudioPanel(new BorderLayout()) {
          @Override
          public Dimension getPreferredSize() {
            var size = super.getPreferredSize();
            size.width += 3 * StudioTheme.px("space-32");
            return size;
          }
        };
    openingRail.setOpaque(false);
    openingRail.add(openingProgress);
    openingCancel.setName("statusCancelLoading");
    openingCancel.setFocusable(true);
    var openingItem = Ui.row(StudioTheme.px("space-8"), openingStage, openingRail, openingCancel);
    replace(opening, openingItem);
    opening.setVisible(false);
    right.setFont(StudioTheme.font("numeric"));

    add(Ui.row(0, opening, tasks, agent, findings, solve), BorderLayout.WEST);
    // The action goes right after the sentence it belongs to, not at the far edge beside the
    // caret position, where it would read as a command of its own.
    var middle = new StudioPanel(new MessageRow());
    middle.setOpaque(false);
    middle.add(message);
    middle.add(recovery);
    recovery.setFont(StudioTheme.font("ui-small"));
    recovery.setMargin(new Insets(0, StudioTheme.px("space-2"), 0, StudioTheme.px("space-2")));
    recovery.setName("statusRecovery");
    recovery.setVisible(false);
    recovery.addActionListener(event -> {
      var shown = shownAction();
      if (shown != null && shown.run() != null) shown.run().run();
    });
    add(middle, BorderLayout.CENTER);
    add(Ui.row(0, right, engine), BorderLayout.EAST);
  }

  public void setTasks(@Nullable JComponent item) {
    replace(tasks, item);
  }

  public void setAgent(@Nullable JComponent item) {
    replace(agent, item);
  }

  public void setFindings(@Nullable JComponent item) {
    replace(findings, item);
  }

  public void setSolveConfirmation(@Nullable JComponent item) {
    replace(solve, item);
  }

  public void setEngine(JComponent item) {
    replace(engine, item);
  }

  /// The sentence the preview's notice row shows while the site loads. The status bar repeats it
  /// only while the preview is hidden, so the builder never reads one state twice.
  public void siteOpening(@Nullable String sentence, int completed, int total) {
    openingSentence = sentence;
    openingCompleted = completed;
    openingTotal = total;
    showOpening();
  }

  /// What the status bar's Cancel loading runs, under the action id the preview's own button uses.
  public void onCancelLoading(String actionId, Runnable run) {
    openingCancel.putClientProperty("studio.actionId", actionId);
    openingCancel.addActionListener(event -> run.run());
  }

  /// Whether the preview is on screen; hiding it moves the loading sentence here.
  public void previewHidden(boolean hidden) {
    previewHidden = hidden;
    showOpening();
  }

  private void showOpening() {
    boolean show = previewHidden && openingSentence != null;
    opening.setVisible(show);
    openingStage.setText(show ? openingSentence : "");
    if (!show) return;
    openingProgress.setCount(
        openingCompleted,
        openingTotal > 0 ? OptionalLong.of(openingTotal) : OptionalLong.empty(),
        "tiles",
        false);
  }

  private static JPanel slot(boolean trailing) {
    var panel = new StudioPanel(new BorderLayout());
    panel.setOpaque(false);
    panel.setVisible(false);
    int gap = StudioTheme.px("space-8");
    panel.setBorder(Ui.pad(0, trailing ? gap : 0, 0, trailing ? 0 : gap));
    return panel;
  }

  private static void replace(JPanel slot, @Nullable JComponent item) {
    if (slot.getComponentCount() == 1 && slot.getComponent(0) == item) return;
    slot.removeAll();
    if (item != null) slot.add(item);
    slot.setVisible(item != null);
    slot.revalidate();
    slot.repaint();
  }

  /// Shows a short-lived message after the fixed items, or clears the slot when text is null.
  public void message(@Nullable String text) {
    message(text, null, null, null);
  }

  /// A short-lived message with one action beside it, such as Undo, for as long as it shows.
  public void message(
      @Nullable String text,
      @Nullable String actionId,
      @Nullable String actionLabel,
      @Nullable Runnable action) {
    clearMessage.stop();
    notice = text == null ? "" : text;
    // A newer message replaces a kept result. Clearing a short outcome leaves the result kept.
    if (!notice.isEmpty()) result = null;
    noticeAction =
        notice.isEmpty() || action == null
            ? null
            : new ActionNotice(actionId, notice, actionId, actionLabel, action);
    updateMessage();
    if (!notice.isEmpty()) clearMessage.start();
  }

  /// Clears the short-lived message only while it is still this text. A component can take back its
  /// own notice once it no longer holds without erasing a message another component posted since.
  public void clearMessage(@Nullable String text) {
    if (text != null && !notice.isEmpty() && notice.equals(text)) message(null);
  }

  /// The result of a command whose form has closed, which stays until another message replaces it
  /// or the builder dismisses it. A form keeps its own result until it is closed, and a result the
  /// form handed here is kept as long, so the builder can read it after looking elsewhere.
  ///
  /// A problem, kept or not, shows ahead of the result for as long as it holds, and the result
  /// shows again once it clears: the problem needs the builder now, and the result is still true.
  public void result(String text) {
    result(null, text);
  }

  /// A result that [#clearResult] can take back by key once what it names no longer holds, such as
  /// a plan that was deleted.
  public void result(@Nullable String key, @Nullable String text) {
    clearMessage.stop();
    notice = "";
    noticeAction = null;
    result =
        text == null
            ? null
            : new ActionNotice(
                key,
                text,
                DISMISS,
                "Dismiss",
                () -> {
                  result = null;
                  updateMessage();
                });
    updateMessage();
  }

  /// Takes back the kept result given under this key, and leaves any other one.
  public void clearResult(String key) {
    if (result != null && key.equals(result.key())) {
      result = null;
      updateMessage();
    }
  }

  /// The action id of a result's Dismiss.
  public static final String DISMISS = "status.dismiss";

  /// Whether the message shown leaves by itself after a few seconds, for tests.
  boolean messageTimed() {
    return clearMessage.isRunning();
  }

  /// Keeps a problem until its operation resolves it, rather than timing it out like an outcome.
  public void problem(String text, String actionId, String actionLabel, Runnable action) {
    problem(actionId, text, actionId, actionLabel, action);
  }

  public void problem(
      String key,
      String text,
      @Nullable String actionId,
      @Nullable String actionLabel,
      @Nullable Runnable action) {
    if (text != null) {
      clearMessage.stop();
      notice = "";
    }
    problem = text == null ? null : new ActionNotice(key, text, actionId, actionLabel, action);
    updateMessage();
  }

  /// The problem that stands, or null. Another object once that one is replaced or cleared.
  public @Nullable Object standingProblem() {
    return problem;
  }

  public void clearProblem(String key) {
    if (problem != null && key.equals(problem.key())) {
      problem = null;
      updateMessage();
    }
  }

  /// A site-wide problem comes back after more recent operations finish.
  public void persistentProblem(String text, String actionId, String actionLabel, Runnable action) {
    persistentProblem("site-watcher", text, actionId, actionLabel, action);
  }

  public void persistentProblem(
      String key,
      @Nullable String text,
      @Nullable String actionId,
      @Nullable String actionLabel,
      @Nullable Runnable action) {
    if (text == null) persistentProblems.remove(key);
    else persistentProblems.put(key, new ActionNotice(key, text, actionId, actionLabel, action));
    updateMessage();
  }

  /// Shows a working message until the caller replaces or clears it.
  public void progress(@Nullable String text) {
    progress(text, null, null, null);
  }

  public void progress(
      @Nullable String text,
      @Nullable String actionId,
      @Nullable String actionLabel,
      @Nullable Runnable action) {
    work = text == null ? null : new ActionNotice(actionId, text, actionId, actionLabel, action);
    updateMessage();
  }

  public @Nullable String actionLabel(String id) {
    var shown = shownAction();
    return shown != null && shown.run() != null && id.equals(shown.id()) ? shown.label() : null;
  }

  public boolean hasAction(String id) {
    return actionLabel(id) != null;
  }

  public void runAction(String id) {
    if (hasAction(id)) recovery.doClick(0);
  }

  private @Nullable ActionNotice shownAction() {
    if (work != null) return work;
    if (!notice.isEmpty()) return noticeAction;
    if (problem != null) return problem;
    if (!persistentProblems.isEmpty()) return persistentProblems.sequencedValues().getFirst();
    return result;
  }

  public void clear() {
    clearMessage.stop();
    notice = "";
    problem = null;
    persistentProblems.clear();
    work = null;
    result = null;
    updateMessage();
  }

  private void updateMessage() {
    var shown = shownAction();
    String text = shown == null ? notice : shown.text();
    boolean actionable = shown != null && shown.run() != null;
    boolean wasVisible = recovery.isVisible();
    if (shown != null && shown.run() != null) {
      recovery.setText(shown.label());
      recovery.setActionCommand(shown.id());
      recovery.putClientProperty("studio.actionId", shown.id());
      recovery.getAccessibleContext().setAccessibleName(shown.label());
      recovery.setPreferredSize(null);
      var size = recovery.getPreferredSize();
      recovery.setPreferredSize(
          new Dimension(size.width, StudioTheme.px("status-height") - StudioTheme.px("space-6")));
    }
    recovery.setVisible(actionable);
    if (wasVisible != actionable) {
      recovery
          .getParent()
          .getAccessibleContext()
          .firePropertyChange(
              javax.accessibility.AccessibleContext.ACCESSIBLE_CHILD_PROPERTY,
              wasVisible ? recovery : null,
              actionable ? recovery : null);
    }
    message.setText(text);
    message.setToolTipText(text.isEmpty() ? null : text);
  }

  /// The text of the message slot, empty when nothing is shown.
  public String message() {
    return message.getText();
  }

  /// Shows text at the right edge, such as the caret position.
  public void right(String text) {
    right.setText(text);
  }
}
