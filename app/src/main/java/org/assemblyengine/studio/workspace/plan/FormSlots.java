package org.assemblyengine.studio.workspace.plan;

import java.awt.Container;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.JDialog;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandFormReads;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.jspecify.annotations.Nullable;

/// The site's open command forms, one slot for each kind, and the saved-file reads they wait on.
///
/// An answer reaches only the form that asked for it. A read for a slot is dropped when its form
/// closes, and a refresh read for a form that closed and opened again while it ran is not given to
/// the new form, which asks for its own.
public final class FormSlots implements AutoCloseable {
  /// A form on screen. [#of] shows one in a dialog; a test supplies one without a display.
  public interface Shown {
    boolean displayable();

    void toFront();

    Container content();

    /// Gives the form the site's saved files as they are now.
    void refreshDefaults(CommandDefaults defaults);

    /// Ends what the form runs and closes it.
    void close();

    /// Runs once the person or the system has closed the form.
    void whenClosed(Runnable closed);

    static Shown of(JDialog dialog) {
      return new Shown() {
        @Override
        public boolean displayable() {
          return dialog.isDisplayable();
        }

        @Override
        public void toFront() {
          dialog.toFront();
        }

        @Override
        public Container content() {
          return dialog.getContentPane();
        }

        @Override
        public void refreshDefaults(CommandDefaults defaults) {
          if (dialog.getContentPane() instanceof LocalCommandPanel local)
            local.refreshDefaults(defaults);
          else if (dialog.getContentPane() instanceof MutationPanel review)
            review.refreshDefaults(defaults);
        }

        @Override
        public void close() {
          if (dialog.getContentPane() instanceof LocalCommandPanel local) local.close();
          else if (dialog.getContentPane() instanceof MutationPanel review) review.close();
          dialog.dispose();
        }

        @Override
        public void whenClosed(Runnable closed) {
          dialog.addWindowListener(
              new WindowAdapter() {
                @Override
                public void windowClosed(WindowEvent event) {
                  closed.run();
                }
              });
        }
      };
    }
  }

  /// Why a form can't act on the plan its read inspected, which command availability decides.
  @FunctionalInterface
  public interface Refusals {
    @Nullable String inspectedPlanReason(CommandForm form, String id, PlanInspection.Result result);
  }

  private record Slot(Shown shown, Runnable closed) {}

  private final CommandFormReads reads;
  private final StatusBar status;
  private final Refusals refusals;
  private final Consumer<String> choosePlan;
  private final EnumMap<CommandForm, Slot> slots = new EnumMap<>(CommandForm.class);

  /// @param reads the site's saved-file reads, which only this asks
  /// @param choosePlan selects a saved plan, offered when a form's plan has gone
  public FormSlots(
      CommandFormReads reads, StatusBar status, Refusals refusals, Consumer<String> choosePlan) {
    this.reads = reads;
    this.status = status;
    this.refusals = refusals;
    this.choosePlan = choosePlan;
  }

  /// Reads what `form` needs and shows it, or says why the form can't act on it.
  void request(
      CommandForm form, @Nullable CommandTarget target, Consumer<CommandForm.Selection> show) {
    reads.request(
        form,
        target,
        selection -> {
          status.clearProblem("stored-files");
          var refusal = selection.refusal();
          if (refusal == null && selection.plan() != null) {
            // A selection carries an inspection only with the target it was read for.
            var inspected = Objects.requireNonNull(selection.target());
            refusal = refusals.inspectedPlanReason(form, inspected.id(), selection.plan());
          }
          if (refusal == null) {
            show.accept(selection);
          } else if (CommandForm.PLAN_MISSING.equals(refusal)) {
            planUnavailable(selection.choices());
          } else {
            status.message(refusal);
          }
        });
  }

  /// Says the form's plan is gone, and offers the newest plan from the list just read rather than
  /// the older Plan pane list that led here.
  private void planUnavailable(CommandDefaults defaults) {
    status.clearProblem("plan-unavailable");
    String text = CommandForm.PLAN_MISSING;
    if (defaults.plans().ids().isEmpty()) status.message(text);
    else
      status.problem(
          "plan-unavailable",
          text,
          "status.retry",
          "Select most recently modified plan",
          () -> {
            status.clearProblem("plan-unavailable");
            choosePlan.accept(defaults.plans().ids().getFirst());
          });
  }

  /// The form open in `form`'s slot, or null.
  @Nullable Shown shown(CommandForm form) {
    var slot = slots.get(form);
    return slot != null && slot.shown().displayable() ? slot.shown() : null;
  }

  /// Brings the open form forward, and says whether there was one.
  boolean raise(CommandForm form) {
    var shown = shown(form);
    if (shown == null) return false;
    shown.toFront();
    return true;
  }

  /// Empties a slot whose form is gone but whose closing event is still queued, so a new request is
  /// not cancelled by it.
  void forgetClosed(CommandForm form) {
    if (shown(form) == null) slots.remove(form);
  }

  /// Keeps `shown` in `form`'s slot until it closes.
  ///
  /// @param closed runs when the form leaves the slot, whether it closed or the slot was closed
  void track(CommandForm form, Shown shown, Runnable closed) {
    var slot = new Slot(shown, closed);
    slots.put(form, slot);
    shown.whenClosed(() -> {
      if (!slots.remove(form, slot)) return;
      reads.cancel(form);
      closed.run();
    });
  }

  /// Gives every open form the site's saved files as they are now.
  public void refresh() {
    var updates = new EnumMap<CommandForm, Consumer<CommandDefaults>>(CommandForm.class);
    slots.forEach((form, slot) -> {
      if (!slot.shown().displayable()) return;
      updates.put(
          form,
          defaults -> {
            if (slots.get(form) != slot || !slot.shown().displayable()) return;
            status.clearProblem("stored-files");
            slot.shown().refreshDefaults(defaults);
          });
    });
    reads.refresh(updates);
  }

  public void artifactsChanged(List<Path> paths) {
    reads.artifactsChanged(paths);
  }

  /// Drops the read `form` waits for, and closes its form.
  void close(CommandForm form) {
    reads.cancel(form);
    var slot = slots.remove(form);
    if (slot == null) return;
    slot.shown().close();
    slot.closed().run();
  }

  /// Drops every read still to arrive. The window does this before it closes the forms.
  public void closeReads() {
    reads.close();
  }

  /// Closes every form, in [CommandForm] order.
  @Override
  public void close() {
    reads.close();
    for (var form : CommandForm.values()) close(form);
  }
}
