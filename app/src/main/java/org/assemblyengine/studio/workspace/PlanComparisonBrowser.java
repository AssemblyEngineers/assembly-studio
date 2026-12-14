package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.PlanComparison;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Compares two explicitly selected local plan manifests.
final class PlanComparisonBrowser extends DialogScaffold {
  interface Backend {
    PlanInspection.Discovery discover();

    PlanInspection.Result inspect(String id);

    default String cells(
        String from, String to, PlanInspection.Result first, PlanInspection.Result second) {
      return null;
    }
  }

  /// How many lines of the comparison show before it scrolls.
  private static final int DETAIL_LINES = 12;

  private final Backend backend;
  private final JComboBox<String> left = new JComboBox<>();
  private final JComboBox<String> right = new JComboBox<>();
  private final JTextArea details = new JTextArea();
  private SwingWorker<?, ?> worker;
  private long generation;
  private boolean closed;
  private boolean updating;
  private CompletedComparison observation;
  private boolean listed;
  private ActionContext actions;
  static final String SWAP = "plan.compare-swap";
  static final String RENDER = "plan.compare-render";
  static final String APPLY = "plan.compare-apply";
  private final JButton swap = Buttons.secondary("Swap");
  private final JButton render = Buttons.secondary("Render…");
  private final JButton apply = Buttons.secondary("Review Apply…");
  private final javax.swing.JLabel target = Ui.small("", "text-secondary");
  private String destination;
  private String initialFrom, initialTo;

  void seed(String from, String to) {
    initialFrom = from;
    initialTo = to;
  }

  private java.util.function.BiConsumer<String, String> openReview;
  private java.util.function.Function<String, String> applyReason;
  private final JButton next = Buttons.primary("");
  private final JButton refresh = Buttons.secondary("Refresh");
  private final JPanel diagnosticHost = new StudioPanel(new BorderLayout());
  private Runnable readAction;
  private JComboBox<String> recoveryPicker;

  static JDialog showLocal(Component parent, Path site) {
    return show(
        parent,
        new Backend() {
          public PlanInspection.Discovery discover() {
            return PlanInspection.discover(site);
          }

          public PlanInspection.Result inspect(String id) {
            return PlanInspection.inspect(site, id);
          }

          @Override
          public String cells(
              String from, String to, PlanInspection.Result first, PlanInspection.Result second) {
            return PlanCellComparison.describe(site, from, to, first, second);
          }
        });
  }

  static JDialog showDemo(Component parent) {
    return show(parent, (Backend) null);
  }

  private static JDialog show(Component parent, Backend backend) {
    return new PlanComparisonBrowser(backend).showWindow(parent, "Compare with another plan");
  }

  PlanComparisonBrowser(Backend backend) {
    this(backend, () -> {});
  }

  PlanComparisonBrowser(Backend backend, Runnable closeDialog) {
    super(Width.WIDE, Risk.ORDINARY);
    heading("Compare plans from A to B. Plan B is the destination.");
    this.backend = backend;
    left.setName("planComparisonA");
    right.setName("planComparisonB");
    left.getAccessibleContext().setAccessibleName("Plan A");
    right.getAccessibleContext().setAccessibleName("Plan B");
    details.setName("planComparisonDetails");
    details.getAccessibleContext().setAccessibleName("Plan comparison details");
    details.setEditable(false);
    details.setLineWrap(true);
    details.setWrapStyleWord(true);
    details.setRows(DETAIL_LINES);
    var scroll = new JScrollPane(details);
    scroll.setBorder(Ui.line(1, 1, 1, 1));
    diagnosticHost.setOpaque(false);
    diagnosticHost.setVisible(false);
    var output = Ui.column(StudioTheme.px("space-4"), scroll, diagnosticHost);
    var form = FormLayout.form().pair("Plan A", left, "Plan B", right).field("Comparison", output);
    form.labelAt(1, 0).setLabelFor(details);
    bind(swap, SWAP);
    bind(render, RENDER);
    bind(apply, APPLY);
    updateDestination(null);
    body(
        Ui.column(
            StudioTheme.px("space-8"),
            form,
            Ui.row(
                StudioTheme.px("space-8"),
                swap,
                target,
                javax.swing.Box.createHorizontalGlue(),
                render,
                apply)));
    left.addActionListener(event -> selectionChanged());
    right.addActionListener(event -> selectionChanged());
    refresh.setEnabled(backend != null);
    refresh.setName("planComparisonRead");
    refresh.addActionListener(event -> readAction.run());
    secondary(refresh);
    primary(next);
    onDismiss(() -> {
      close();
      closeDialog.run();
    });
    next.setName("planComparisonNext");
    next.setVisible(false);
    next.addActionListener(event -> takeNext());
    if (backend == null) {
      setPickersEnabled(false);
      details.setText("Open a site to compare saved plans.");
    } else discover();
  }

  private void bind(JButton button, String id) {
    button.setName(id);
    button.setActionCommand(id);
    button.addActionListener(event -> {
      if (actions != null) MenuBars.dispatch(actions, id);
    });
  }

  void route(
      java.util.function.BiConsumer<String, String> open,
      java.util.function.Function<String, String> check) {
    openReview = open;
    applyReason = check;
    updateDestination(destination);
  }

  String unavailable(String command) {
    if (closed || backend == null || !listed) return "Open a comparison of two saved plans first.";
    if (command.equals(SWAP)) {
      return left.getSelectedItem() != null
              && right.getSelectedItem() != null
              && !left.getSelectedItem().equals(right.getSelectedItem())
          ? null
          : "Choose two different plans.";
    }
    if (destination == null || !destination.equals(right.getSelectedItem()))
      return "Wait for Studio to read two different plans.";
    if (openReview == null || actions == null) return "Open this comparison from its site.";
    return command.equals(APPLY)
        ? applyReason.apply(destination)
        : actions.unavailableReason("plan.render");
  }

  void invoke(String command) {
    if (unavailable(command) != null) return;
    if (command.equals(SWAP)) {
      var from = left.getSelectedItem();
      updating = true;
      try {
        left.setSelectedItem(right.getSelectedItem());
        right.setSelectedItem(from);
      } finally {
        updating = false;
      }
      selectionChanged();
    } else if (command.equals(APPLY) || command.equals(RENDER)) {
      String plan = destination;
      String id = command.equals(APPLY) ? "server.apply" : "plan.render";

      openReview.accept(id, plan);
    }
  }

  private void updateDestination(String id) {
    destination = id;
    target.setText(id == null ? "" : "Destination · " + id);
    for (var button : java.util.List.of(swap, render, apply)) {
      String reason = unavailable(button.getActionCommand());
      button.setVisible(backend != null);
      button.setEnabled(reason == null);
      button.setToolTipText(reason);
      button.getAccessibleContext().setAccessibleDescription(reason);
    }
  }

  static void attachActions(JDialog dialog, ActionContext actions) {
    ((PlanComparisonBrowser) dialog.getContentPane()).attachActions(actions);
  }

  void attachActions(ActionContext actions) {
    this.actions = java.util.Objects.requireNonNull(actions);
    updateDestination(destination);
    updateNext();
  }

  private String commandId() {
    return backend == null ? "file.open-site" : "plan.again";
  }

  private void takeNext() {
    if (closed) return;
    if (recoveryPicker != null) {
      recoveryPicker.requestFocusInWindow();
      if (recoveryPicker.isShowing()) recoveryPicker.showPopup();
      return;
    }
    String id = commandId();
    if (actions == null || actions.unavailableReason(id) != null) return;
    if (dialog() != null) {
      dismiss();
      SwingUtilities.invokeLater(() -> MenuBars.dispatch(actions, id));
    } else MenuBars.dispatch(actions, id);
  }

  private void updateNext() {
    boolean choose = recoveryPicker != null;
    var id = commandId();
    boolean offer =
        !closed
            && (choose
                || actions != null
                    && (backend == null || listed && left.getItemCount() < 3)
                    && actions.unavailableReason(id) == null);
    next.setText(choose ? "Choose another plan…" : backend == null ? "Open site…" : "Create plan…");
    next.setActionCommand(choose ? "planComparison.select" : id);
    next.setVisible(offer);
    next.setEnabled(offer);
    if (dialog() != null) dialog().getRootPane().setDefaultButton(defaultButton());
  }

  @Override
  public JButton defaultButton() {
    return next.isVisible() ? next : closeButton();
  }

  private void discover() {
    if (closed || backend == null) return;
    listed = false;
    setPickersEnabled(false);
    String a = (String) left.getSelectedItem();
    String b = (String) right.getSelectedItem();
    progress("Refreshing plans.", this::discover);
    run(
        () -> backend.discover(),
        result -> {
          if (result.status() != PlanInspection.DiscoveryStatus.AVAILABLE
              && result.status() != PlanInspection.DiscoveryStatus.ABSENT) {
            discoveryFailed(result.reason());
            return;
          }
          updating = true;
          left.removeAllItems();
          right.removeAllItems();
          left.addItem(null);
          right.addItem(null);
          result
              .planIds()
              .forEach(id -> {
                left.addItem(id);
                right.addItem(id);
              });
          String from = a == null ? initialFrom : a;
          String to = b == null ? initialTo : b;
          initialFrom = initialTo = null;
          left.setSelectedItem(from != null && result.planIds().contains(from) ? from : null);
          right.setSelectedItem(to != null && result.planIds().contains(to) ? to : null);
          updating = false;
          listed = true;
          setPickersEnabled(result.planIds().size() >= 2);
          if (result.planIds().size() >= 2
              && left.getSelectedItem() != null
              && right.getSelectedItem() != null) {
            compareSelected();
          } else {
            observation = null;
            prompt();
          }
        },
        error -> discoveryFailed(error.toString()));
  }

  private void discoveryFailed(String reason) {
    readControl("Retry", this::discover);
    show("Studio couldn't list the saved plans." + earlier(false), withEarlierDetails(reason));
  }

  private void setPickersEnabled(boolean enabled) {
    left.setEnabled(enabled);
    right.setEnabled(enabled);
  }

  private void prompt() {
    readControl("Refresh", this::discover);
    show(
        switch (left.getItemCount() - 1) {
          case 0 -> "No saved plans yet. Save two plans to compare them.";
          case 1 -> "Save one more plan to compare them.";
          default -> "Select two plans to compare their saved details.";
        },
        null);
    updateNext();
  }

  private void selectionChanged() {
    if (closed || updating || !listed || left.getItemCount() < 3) return;
    updateDestination(null);
    observation = null;
    recoveryPicker = null;
    if (left.getSelectedItem() == null || right.getSelectedItem() == null) {
      cancel();
      prompt();
    } else compareSelected();
  }

  private void compareSelected() {
    String a = (String) left.getSelectedItem();
    String b = (String) right.getSelectedItem();
    if (a.equals(b)) {
      cancel();
      readControl("Refresh", this::discover);
      show("Choose two different plans. Plan B is the destination.", null);
      return;
    }
    progress("Loading the two saved plans", this::compareSelected);
    run(
        () -> {
          var first = new PlanRead(a, backend.inspect(a));
          if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
          var second = new PlanRead(b, backend.inspect(b));
          String cells =
              first.matches() && second.matches()
                  ? backend.cells(a, b, first.result(), second.result())
                  : null;
          return new ReadPair(first, second, cells);
        },
        this::publishComparison,
        error -> {
          readControl("Retry", this::compareSelected);
          show(
              "Studio couldn't compare the selected plans." + earlier(false),
              withEarlierDetails("Plan A: " + a + "\nPlan B: " + b + "\n\n" + error));
        });
  }

  private void publishComparison(ReadPair pair) {
    String description = pair.description();
    if (pair.matches()) {
      observation = new CompletedComparison(description, pair.fingerprints());
      readControl("Refresh", this::discover);
      updateDestination(pair.second().id());
      show(description, observation.fingerprints());
      return;
    }
    offerRecovery(pair.recovery(left.getItemCount() > 3, right.getItemCount() > 3));
    updateNext();
    show(description + earlier(false), withEarlierDetails(pair.diagnostics()));
  }

  private void offerRecovery(Recovery recovery) {
    switch (recovery) {
      case CHOOSE_A, CHOOSE_B -> {
        recoveryPicker = recovery == Recovery.CHOOSE_A ? left : right;
        readControl("Refresh", this::discover);
      }
      case RETRY_PAIR -> readControl("Retry", this::compareSelected);
      case RETRY_DISCOVERY -> readControl("Retry", this::discover);
      case REFRESH -> readControl("Refresh", this::discover);
    }
  }

  private enum Recovery {
    CHOOSE_A,
    CHOOSE_B,
    RETRY_PAIR,
    RETRY_DISCOVERY,
    REFRESH
  }

  private record PlanRead(String id, PlanInspection.Result result) {
    boolean matches() {
      return hasManifest() && id.equals(result.manifest().planId());
    }

    boolean changedId() {
      return hasManifest() && !matches();
    }

    boolean hasManifest() {
      return result.manifest() != null;
    }

    boolean needsReplacement() {
      return !hasManifest() && !result.readFailed();
    }

    String detail() {
      String manifestId =
          hasManifest() ? "Saved manifest plan ID: " + result.manifest().planId() + "\n" : "";
      return id + "\n" + manifestId + result.reason();
    }
  }

  /// An observation of the exact distinct IDs captured when the read began.
  private record ReadPair(PlanRead first, PlanRead second, String cells) {
    boolean matches() {
      return first.matches() && second.matches();
    }

    String description() {
      return cells != null
          ? cells
          : PlanComparison.describe(first.id(), first.result(), second.id(), second.result());
    }

    String fingerprints() {
      return "Design fingerprint\n  A: "
          + first.result().manifest().provenance().model()
          + "\n  B: "
          + second.result().manifest().provenance().model();
    }

    String diagnostics() {
      return "Plan A: " + first.detail() + "\n\nPlan B: " + second.detail();
    }

    Recovery recovery(boolean alternativesForA, boolean alternativesForB) {
      // A manifest with a different ID invalidates the listing used to select it.
      if (first.changedId() || second.changedId()) return Recovery.RETRY_DISCOVERY;
      boolean replaceA = first.needsReplacement();
      boolean replaceB = second.needsReplacement();
      if ((replaceA && (second.hasManifest() || alternativesForA))
          || (replaceB && (first.hasManifest() || alternativesForB)))
        return replaceA ? Recovery.CHOOSE_A : Recovery.CHOOSE_B;
      if (first.result().readFailed() || second.result().readFailed()) return Recovery.RETRY_PAIR;
      return Recovery.REFRESH;
    }
  }

  private record CompletedComparison(String text, String fingerprints) {}

  private <T> void run(
      java.util.concurrent.Callable<T> task,
      java.util.function.Consumer<T> accept,
      java.util.function.Consumer<Throwable> failed) {
    if (closed) return;
    cancel();
    long request = generation;
    worker =
        new SwingWorker<T, Void>() {
          @Override
          protected T doInBackground() throws Exception {
            return task.call();
          }

          @Override
          protected void done() {
            if (closed || request != generation) return;
            worker = null;
            try {
              accept.accept(get());
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            } catch (ExecutionException e) {
              failed.accept(e.getCause());
            } catch (CancellationException e) {
              /* A newer request or closing invalidated this result. */
            }
          }
        };
    worker.execute();
  }

  private void cancel() {
    generation++;
    if (worker != null) {
      worker.cancel(true);
      worker = null;
    }
  }

  private void progress(String message, Runnable restart) {
    recoveryPicker = null;
    updateDestination(null);
    updateNext();
    readControl(
        "Cancel",
        () -> {
          cancel();
          readControl("Refresh", restart);
          show("Reading saved plans cancelled." + earlier(false), withEarlierDetails(null));
        });
    show(message + earlier(true), withEarlierDetails(null));
  }

  private void readControl(String label, Runnable action) {
    readAction = action;
    refresh.setText(label);
    refresh.setActionCommand("planComparison." + label.toLowerCase(Locale.ROOT));
  }

  private String earlier(boolean loading) {
    if (observation == null) return "";
    return "\n\n"
        + (loading
            ? "Showing the last comparison while Studio reloads the plans."
            : "Showing the last comparison. Studio couldn't check it again.")
        + "\n\n"
        + observation.text();
  }

  private String withEarlierDetails(String reason) {
    if (observation == null) return reason;
    String prior = "Last comparison\n" + observation.fingerprints();
    return reason == null ? prior : reason + "\n\n" + prior;
  }

  private void show(String summary, String diagnostic) {
    diagnosticHost.removeAll();
    diagnosticHost.setVisible(diagnostic != null);
    if (diagnostic != null)
      diagnosticHost.add(ProblemDetails.disclosure("planComparisonRawDetails", diagnostic));
    details.setText(summary);
    details.setCaretPosition(0);
    fit();
  }

  void close() {
    closed = true;
    updateDestination(null);
    cancel();
  }
}
