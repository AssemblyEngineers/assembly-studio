package org.assemblyengine.studio.workspace.run;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.nio.file.Path;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogFocus;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.jspecify.annotations.Nullable;

/// The status bar task control and its two independent sources of work for this site.
public final class TasksPopover {
  private final Path site;
  private final LocalCommandRuns runs;
  private final Runnable showRun;
  private final Consumer<LocalCommandRuns.Entry> showLocalRun;
  private final JComponent focusFallback;
  private final JButton control = Buttons.quiet("", Buttons.Height.COMPACT);
  private final JLabel status = Ui.small("", "text-secondary");
  private final JLabel title = Ui.title("");
  private final Progress strip = Progress.strip("Background task progress");
  private final TaskRow command = new TaskRow("", "Command progress", this::openLocalRun);
  private final TaskRow check =
      new TaskRow("Checking design", "Design check progress", this::openRun);
  private final Popover popup;
  private final JPanel statusContent;
  private final AtomicBoolean updateQueued = new AtomicBoolean();
  private final Runnable progressChanged = this::queueUpdate;
  private LocalCommandRuns.@Nullable Entry local;
  private @Nullable String checkingFile;
  private boolean checking;
  private boolean canStop;
  private boolean stopping;
  private boolean closed;

  public TasksPopover(
      Path site,
      LocalCommandRuns runs,
      Runnable showRun,
      Consumer<LocalCommandRuns.Entry> showLocalRun,
      Runnable stopEngine,
      JComponent focusFallback) {
    this.site = site.toAbsolutePath().normalize();
    this.runs = runs;
    this.showRun = showRun;
    this.showLocalRun = showLocalRun;
    this.focusFallback = focusFallback;

    var stripCell =
        new StudioPanel(new BorderLayout()) {
          @Override
          public Dimension getPreferredSize() {
            var size = super.getPreferredSize();
            size.width += 2 * UIScale.scale(StudioTheme.px("space-32"));
            return size;
          }
        };
    stripCell.setOpaque(false);
    stripCell.add(strip);
    int iconSize = StudioTheme.px("icon-sm");
    statusContent =
        Ui.row(
            StudioTheme.px("space-6"),
            new JLabel(Icons.get("stale", iconSize, "text-secondary")),
            status,
            stripCell,
            new JLabel(Icons.get("chevron-down", iconSize, "text-secondary")));
    control.setLayout(new BorderLayout());
    control.add(statusContent);
    control.setName("backgroundTasks");
    control.putClientProperty("studio.actionId", "view.tasks");
    control.setToolTipText("Show background tasks");
    control.addActionListener(event -> show());
    control.setVisible(false);

    command.link.setName("tasksLocalRun");
    command.link.putClientProperty("studio.actionId", "view.runs");
    command.cancel.setName("tasksCancelLocal");
    command.cancel.putClientProperty("studio.actionId", "run.cancel");
    command.cancel.addActionListener(event -> {
      var entry = currentCommand();
      if (entry != null) entry.cancel(false);
      sync();
    });
    check.link.setName("tasksDesignRun");
    check.link.putClientProperty("studio.actionId", "view.runs");
    check.link.getAccessibleContext().setAccessibleName("Checking design. Show in Run");
    check.file.setFont(StudioTheme.font("code-small"));
    check.cancel.setName("tasksStopEngine");
    check.cancel.putClientProperty("studio.actionId", "language.disconnect");
    check.cancel.setText(Actions.get("language.disconnect").name());
    check.cancel.addActionListener(event -> {
      if (!canStop || stopping) return;
      stopping = true;
      sync();
      stopEngine.run();
    });
    var body = Ui.column(StudioTheme.px("space-4"), title, command, check);
    int inset = StudioTheme.px("space-16");
    body.setBorder(Ui.pad(StudioTheme.px("space-8"), inset, StudioTheme.px("space-12"), inset));
    popup = new Popover("tasks-popover-width", body);
  }

  public JComponent control() {
    return control;
  }

  JComponent popup() {
    return popup;
  }

  public boolean available() {
    return control.isVisible();
  }

  public void show() {
    if (available() && control.isShowing() && !GraphicsEnvironment.isHeadless()) {
      popup.showAt(control, command.isVisible() ? command.link : check.link);
    }
  }

  public void refresh(boolean checking, @Nullable String checkingFile, boolean canStopEngine) {
    if (closed) return;
    this.checking = checking;
    this.checkingFile = checkingFile;
    canStop = canStopEngine;
    if (!checking) stopping = false;
    var running = runs.backgroundTask(site);
    if (running != local) {
      // Stop and Show in Run both belong to the command shown at press time.
      Buttons.cancelPress(command.link);
      Buttons.cancelPress(command.cancel);
      if (local != null) local.unsubscribeProgress(progressChanged);
      local = running;
      if (local != null) local.subscribeProgress(progressChanged);
    }
    sync();
  }

  private void queueUpdate() {
    if (!updateQueued.compareAndSet(false, true)) return;
    SwingUtilities.invokeLater(() -> {
      updateQueued.set(false);
      if (!closed) sync();
    });
  }

  private void sync() {
    var entry = local != null && local.running() ? local : null;
    int count = (entry == null ? 0 : 1) + (checking ? 1 : 0);
    // Hiding a row can move focus before we know which surviving row should receive it.
    var focus = focusedPart();
    control.setVisible(count != 0);
    boolean rowsChanged = command.isVisible() != (entry != null) || check.isVisible() != checking;
    command.setVisible(entry != null);
    check.setVisible(checking);
    if (count == 0) {
      popup.dismiss();
      if (focus != FocusPart.ELSEWHERE) restoreFocus(focusFallback);
      return;
    }
    String text = count == 1 ? "1 task running" : "2 tasks running";
    title.setText(text);
    status.setText(text);
    control.getAccessibleContext().setAccessibleName(text + ". Show background tasks");
    var progress = entry == null ? null : entry.progress();
    updateStatusProgress(progress);
    if (entry != null) updateCommandRow(entry, Objects.requireNonNull(progress));
    if (checking) updateCheckRow();
    if (rowsChanged) popup.refit(control);
    restoreVisibleTaskFocus(focus, entry != null);
  }

  private enum FocusPart {
    ANCHOR,
    COMMAND,
    CHECK,
    ELSEWHERE
  }

  private FocusPart focusedPart() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (focus == null) return FocusPart.ELSEWHERE;
    if (focus == control) return FocusPart.ANCHOR;
    if (SwingUtilities.isDescendingFrom(focus, command)) return FocusPart.COMMAND;
    if (SwingUtilities.isDescendingFrom(focus, check)) return FocusPart.CHECK;
    return FocusPart.ELSEWHERE;
  }

  private void restoreVisibleTaskFocus(FocusPart focus, boolean commandVisible) {
    if (focus == FocusPart.COMMAND && !commandVisible) restoreFocus(check.link);
    if (focus == FocusPart.CHECK && !checking) restoreFocus(command.link);
  }

  private void updateStatusProgress(LocalCommandRuns.@Nullable TaskProgress progress) {
    setProgress(strip, progress);
    var insets = control.getInsets();
    var size = statusContent.getPreferredSize();
    size.width += insets.left + insets.right;
    size.height = Math.max(size.height, UIScale.scale(StudioTheme.px("status-height")));
    control.setPreferredSize(size);
  }

  private void updateCommandRow(
      LocalCommandRuns.Entry entry, LocalCommandRuns.TaskProgress progress) {
    command.title.setText(progress.title());
    command.link.getAccessibleContext().setAccessibleName(progress.title() + ". Show in Run");
    setProgress(command.progress, progress);
    boolean cancelling = entry.cancellationRequested();
    String reason =
        cancelling
            ? entry.launched() ? "Waiting for the command to stop" : "Cancelling the command"
            : null;
    command.detail(reason == null ? progress.detail() : reason);
    command.cancel.setText(entry.cancelLabel());
    command.cancel.setEnabled(!cancelling);
    command.cancel.setToolTipText(reason);
  }

  private void updateCheckRow() {
    check.file.setText(checkingFile);
    check.file.setToolTipText(checkingFile);
    check.file.getAccessibleContext().setAccessibleName(checkingFile);
    String reason = stopping ? "Waiting for the engine to stop" : null;
    check.detail(reason == null ? "" : reason);
    check.cancel.setVisible(canStop);
    check.cancel.setEnabled(!stopping);
    check.cancel.setToolTipText(reason);
  }

  private static void restoreFocus(JComponent target) {
    if (target.isShowing() && target.isEnabled() && target.isFocusable()) {
      DialogFocus.restoreExplicitly(SwingUtilities.getWindowAncestor(target), target);
    }
  }

  private static void setProgress(Progress bar, LocalCommandRuns.@Nullable TaskProgress task) {
    if (task == null || task.total() == 0) {
      bar.setCount(0, OptionalLong.empty(), "");
    } else {
      bar.setCount(task.completed(), OptionalLong.of(task.total()), task.unit());
    }
  }

  private void openRun() {
    popup.dismiss();
    showRun.run();
  }

  private void openLocalRun() {
    var entry = currentCommand();
    if (entry == null) return;
    popup.dismiss();
    showLocalRun.accept(entry);
  }

  private LocalCommandRuns.@Nullable Entry currentCommand() {
    // The worker can finish before this row is refreshed on the event thread.
    return local != null && local == runs.backgroundTask(site) ? local : null;
  }

  public void close() {
    closed = true;
    if (local != null) local.unsubscribeProgress(progressChanged);
    local = null;
    popup.dismiss();
    control.setVisible(false);
  }

  private static JPanel transparentRow(JComponent leading, JComponent trailing) {
    var row = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
    row.setOpaque(false);
    row.add(leading, BorderLayout.CENTER);
    row.add(trailing, BorderLayout.LINE_END);
    return row;
  }

  private static final class TaskRow extends StudioPanel {
    private final JLabel title;
    private final JButton link;
    private final JLabel file = Ui.small("", "text-secondary");
    private final JLabel detail = Ui.small("", "text-secondary");
    private final JButton cancel = Buttons.quiet("", Buttons.Height.COMPACT);
    private final Progress progress;

    TaskRow(String title, String activity, Runnable open) {
      super(new BorderLayout(0, StudioTheme.px("space-4")));
      setOpaque(false);
      int pad = StudioTheme.px("space-8");
      setBorder(BorderFactory.createCompoundBorder(Ui.line(1, 0, 0, 0), Ui.pad(pad, 0, pad, 0)));
      this.title = Ui.title(title);
      link = Buttons.secondary("Show in Run", Buttons.Height.COMPACT);
      link.addActionListener(event -> open.run());
      file.putClientProperty("html.disable", true);
      file.setHorizontalAlignment(SwingConstants.TRAILING);
      var heading = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
      heading.setOpaque(false);
      heading.add(this.title, BorderLayout.LINE_START);
      heading.add(file, BorderLayout.CENTER);
      heading.add(link, BorderLayout.LINE_END);
      progress = Progress.bar(activity);
      add(heading, BorderLayout.NORTH);
      add(progress, BorderLayout.CENTER);
      add(transparentRow(detail, cancel), BorderLayout.SOUTH);
    }

    void detail(String text) {
      detail.setText(text);
      detail.setToolTipText(text.isEmpty() ? null : text);
    }
  }
}
