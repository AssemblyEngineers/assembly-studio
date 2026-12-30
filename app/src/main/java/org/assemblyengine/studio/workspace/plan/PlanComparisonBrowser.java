package org.assemblyengine.studio.workspace.plan;

import java.awt.BorderLayout;
import java.awt.Component;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.Box;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.PlanComparison;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.PlanPickerLabel;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Compares two explicitly selected local plan manifests.
public final class PlanComparisonBrowser extends DialogScaffold {
  interface Backend {
    PlanInspection.Discovery discover();

    PlanInspection.Result inspect(String id);

    /// Captured on the event thread from the last site read.
    default List<SiteArtifacts.Plan> catalog() {
      return List.of();
    }

    default @Nullable String cells(
        String from, String to, PlanInspection.Result first, PlanInspection.Result second) {
      return null;
    }
  }

  /// How many lines of the comparison show before it scrolls.
  private static final int DETAIL_LINES = 12;

  private static final String FROM = "Plan A (from)";
  private static final String DESTINATION = "Plan B (destination)";
  private static final String CHOOSE_A = "Choose plan A…";
  private static final String CHOOSE_B = "Choose plan B…";

  private final @Nullable Backend backend;
  private Map<String, PlanChoice> choices = Map.of();
  private final JComboBox<String> left = picker("planComparisonA", FROM, CHOOSE_A);
  private final JComboBox<String> right = picker("planComparisonB", DESTINATION, CHOOSE_B);
  private final JTextArea details = new JTextArea();
  private @Nullable SwingWorker<?, ?> worker;
  private long generation;
  private boolean closed;
  private boolean updating;
  private @Nullable CompletedComparison observation;
  private boolean listed;
  private ComparablePlans listedPlans = ComparablePlans.NONE;
  private @Nullable ActionContext actions;
  static final String SWAP = "plan.compare-swap";
  static final String RENDER = "plan.compare-render";
  static final String APPLY = "plan.compare-apply";
  private final JButton swap = Buttons.secondary("Swap");
  private final JButton render = Buttons.secondary("Render…");
  private final JButton apply = Buttons.secondary("Review Apply…");
  private final JLabel target = Ui.small("", "text-secondary");
  private @Nullable PlanRead destination;
  private @Nullable String initialFrom, initialTo;

  void seed(@Nullable String from, String to) {
    initialFrom = from;
    initialTo = to;
  }

  private @Nullable BiConsumer<CommandForm, PlanRead> openReview;
  private @Nullable BiFunction<CommandForm, PlanRead, @Nullable String> destinationReason;
  private final JButton next = Buttons.primary("");
  private final JButton refresh = Buttons.secondary("Refresh");
  private final JPanel diagnosticHost = new StudioPanel(new BorderLayout());
  private Runnable readAction = () -> {};
  private @Nullable JComboBox<String> recoveryPicker;

  static PlanComparisonBrowser local(Path site, Supplier<List<SiteArtifacts.Plan>> catalog) {
    return local(SiteScope.legacy(site), catalog);
  }

  static PlanComparisonBrowser local(SiteScope scope, Supplier<List<SiteArtifacts.Plan>> catalog) {
    var world = scope.world();
    return new PlanComparisonBrowser(
        new Backend() {
          public PlanInspection.Discovery discover() {
            return world == null
                ? PlanInspection.discover(scope.root())
                : PlanInspection.discover(world);
          }

          public PlanInspection.Result inspect(String id) {
            return world == null
                ? PlanInspection.inspect(scope.root(), id)
                : PlanInspection.inspect(world, id);
          }

          @Override
          public List<SiteArtifacts.Plan> catalog() {
            return catalog.get();
          }

          @Override
          public String cells(
              String from, String to, PlanInspection.Result first, PlanInspection.Result second) {
            return PlanCellComparison.describe(scope, from, to, first, second);
          }
        });
  }

  void showWindow(Component parent) {
    showWindow(parent, "Compare with another plan");
  }

  PlanComparisonBrowser(@Nullable Backend backend) {
    this(backend, () -> {});
  }

  PlanComparisonBrowser(@Nullable Backend backend, Runnable closeDialog) {
    super(Width.WIDE, Risk.ORDINARY);
    heading("Compare saved plans");
    this.backend = backend;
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
    var form = FormLayout.form().pair(FROM, left, DESTINATION, right).field("Comparison", output);
    Objects.requireNonNull(form.labelAt(1, 0)).setLabelFor(details); // The Comparison row has one.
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
                Box.createHorizontalGlue(),
                render,
                apply)));
    left.addActionListener(event -> selectionChanged());
    right.addActionListener(event -> selectionChanged());
    refresh.setEnabled(backend != null);
    refresh.setName("planComparisonRead");
    refresh.addActionListener(event -> readAction.run());
    secondary(refresh);
    primary(next);
    initialFocus(left);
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

  private JComboBox<String> picker(String name, String label, String placeholder) {
    var picker = new JComboBox<String>();
    picker.setName(name);
    picker.getAccessibleContext().setAccessibleName(label);
    // Size the closed picker for an exact ID without measuring every archived row.
    picker.setPrototypeDisplayValue("p-0000000000000000");
    var closedValue = new DefaultListCellRenderer();
    var rows = ListRows.<String>renderer(this::popupRow);
    picker.setRenderer((list, id, index, selected, focus) ->
        index < 0
            ? closedValue.getListCellRendererComponent(
                list, id == null ? placeholder : id, index, selected, focus)
            : rows.getListCellRendererComponent(list, id, index, selected, focus));
    return picker;
  }

  private ListRows.Cell popupRow(@Nullable String id) {
    if (id == null) return new ListRows.Cell("No plan selected", null);
    return choice(id).row();
  }

  private void describePickers() {
    for (var picker : List.of(left, right)) {
      var id = (String) picker.getSelectedItem();
      var description = id == null ? null : choice(id).description();
      picker.setToolTipText(description == null ? null : Html.literal(description));
      picker.getAccessibleContext().setAccessibleDescription(description);
    }
  }

  private PlanChoice choice(String id) {
    var choice = choices.get(id);
    return choice == null ? PlanChoice.unlisted(id) : choice;
  }

  /// Catalog facts describe the dated publication. Command targets come from pair inspection.
  private record PlanChoice(
      PlanPickerLabel label, @Nullable String version, @Nullable String problem) {
    private static final PlanPickerLabel.Receipts NO_RECEIPT_LABEL =
        new PlanPickerLabel.Receipts("", "");

    static PlanChoice fromCatalog(SiteArtifacts.Plan plan) {
      var stages = plan.stages() == null ? "" : count(plan.stages(), "stage");
      var version = plan.designInputs() == null ? null : plan.designInputs().manifestFingerprint();
      var label =
          new PlanPickerLabel(
              plan.id(), ArtifactDate.fileTime(plan.modified()), stages, stages, NO_RECEIPT_LABEL);
      return new PlanChoice(label, version, null);
    }

    static PlanChoice unlisted(String id) {
      return new PlanChoice(new PlanPickerLabel(id, "", "", "", NO_RECEIPT_LABEL), null, null);
    }

    PlanChoice withRead(PlanRead plan) {
      if (!plan.matches()) return new PlanChoice(label, version, readProblem(plan));
      var manifest = Objects.requireNonNull(plan.result().manifest()); // matches() needs one.
      var elements = count(manifest.elementCount(), "element");
      var cells = plan.result().cells();
      var cellCount = cells.tally() == null ? null : count(cells.tally().cells(), "cell");
      var inspectedVersion = plan.result().version();
      // A same-ID replacement must not inherit the catalog date of the earlier publication.
      var date = version != null && version.equals(inspectedVersion) ? label.date() : "";
      return new PlanChoice(
          new PlanPickerLabel(
              label.id(),
              date,
              cellCount == null ? elements : elements + "\n" + cellCount,
              cellCount == null ? elements : cellCount,
              NO_RECEIPT_LABEL),
          inspectedVersion,
          null);
    }

    private static String readProblem(PlanRead plan) {
      if (plan.changedId()) return "Saved plan ID changed.";
      if (plan.result().usesOlderFormat()) return "Older plan format.";
      return switch (plan.result().status()) {
        case ABSENT, PARTIAL -> "Plan files are missing.";
        case MALFORMED -> "This saved plan isn’t valid. Its files may be damaged.";
        case UNSUPPORTED -> "Unsupported plan format.";
        default -> "Studio couldn’t read this plan.";
      };
    }

    ListRows.Cell row() {
      String detail =
          label.compactInputs().isEmpty() || problem != null ? null : label.compactInputs();
      String supporting = problem != null ? problem : label.date();
      if (supporting.isEmpty()) supporting = detail == null ? "Saved details unavailable" : null;
      return new ListRows.Cell(label.id(), detail, null, problem, description(), supporting);
    }

    String description() {
      if (problem != null) return problem;
      if (label.date().isEmpty() && label.inputs().isEmpty()) return "Saved details unavailable";
      return label.description().stripTrailing();
    }

    private static String count(long count, String noun) {
      return count + " " + noun + (count == 1 ? "" : "s");
    }
  }

  private void rememberChoice(PlanRead read) {
    choices.put(read.id(), choice(read.id()).withRead(read));
  }

  private record Listing(PlanInspection.Discovery discovery, Map<String, PlanChoice> choices) {
    boolean listed() {
      return discovery.status() == PlanInspection.DiscoveryStatus.AVAILABLE
          || discovery.status() == PlanInspection.DiscoveryStatus.ABSENT;
    }
  }

  private Listing readListing(Backend source, List<SiteArtifacts.Plan> catalog) {
    var discovery = source.discover();
    var choices = new HashMap<String, PlanChoice>();
    if (!discovery.planIds().isEmpty()) {
      for (var plan : catalog) choices.put(plan.id(), PlanChoice.fromCatalog(plan));
    }
    return new Listing(discovery, choices);
  }

  private void bind(JButton button, String id) {
    button.setName(id);
    button.setActionCommand(id);
    button.addActionListener(event -> {
      if (actions != null) MenuBars.dispatch(actions, id);
    });
  }

  void route(
      BiConsumer<CommandForm, PlanRead> open,
      BiFunction<CommandForm, PlanRead, @Nullable String> check) {
    openReview = open;
    destinationReason = check;
    refreshActions();
  }

  @Nullable String unavailable(String command) {
    if (closed || backend == null || !listed) return "Open a comparison of two saved plans first.";
    if (left.isEnabled() && missingPicker() != null) return selectionPrompt();
    if (command.equals(SWAP)) {
      return left.getSelectedItem() != null
              && right.getSelectedItem() != null
              && !left.getSelectedItem().equals(right.getSelectedItem())
          ? null
          : "Choose two different plans.";
    }
    if (destination == null || !destination.id().equals(right.getSelectedItem()))
      return "Wait for Studio to read two different plans.";
    if (openReview == null || destinationReason == null || actions == null)
      return "Open this comparison from its site.";
    return destinationReason.apply(destinationForm(command), destination);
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
      // unavailable() refuses without both.
      Objects.requireNonNull(openReview)
          .accept(destinationForm(command), Objects.requireNonNull(destination));
    }
  }

  private static CommandForm destinationForm(String command) {
    return command.equals(APPLY) ? CommandForm.APPLY : CommandForm.RENDER;
  }

  private void updateDestination(@Nullable PlanRead plan) {
    destination = plan;
    target.setText(plan == null ? "" : "Destination · " + plan.id());
    refreshActions();
  }

  public void refreshActions() {
    for (var button : List.of(swap, render, apply)) {
      String reason = unavailable(button.getActionCommand());
      button.setVisible(backend != null);
      Buttons.block(button, reason);
    }
  }

  void attachActions(ActionContext actions) {
    this.actions = Objects.requireNonNull(actions);
    refreshActions();
    updateNext();
  }

  private String commandId() {
    return backend == null ? "file.open-site" : "plan.again";
  }

  private void takeNext() {
    if (closed) return;
    var picker = nextPicker();
    if (picker != null) {
      picker.requestFocusInWindow();
      if (picker.isShowing()) picker.showPopup();
      return;
    }
    String id = commandId();
    var context = actions;
    if (context == null || context.unavailableReason(id) != null) return;
    if (dialog() != null) {
      dismiss();
      SwingUtilities.invokeLater(() -> MenuBars.dispatch(context, id));
    } else MenuBars.dispatch(context, id);
  }

  private void updateNext() {
    var picker = nextPicker();
    var id = commandId();
    boolean offer =
        !closed
            && (picker != null
                || actions != null
                    && (backend == null || listed && left.getItemCount() < 3)
                    && actions.unavailableReason(id) == null);
    next.setText(
        picker != null ? chooseLabel(picker) : backend == null ? "Open site…" : "Create plan…");
    next.setActionCommand(picker != null ? "planComparison.select" : id);
    next.setVisible(offer);
    next.setEnabled(offer);
    if (dialog() != null) dialog().getRootPane().setDefaultButton(defaultButton());
  }

  private @Nullable JComboBox<String> nextPicker() {
    return recoveryPicker != null ? recoveryPicker : left.isEnabled() ? missingPicker() : null;
  }

  private @Nullable JComboBox<String> missingPicker() {
    if (left.getSelectedItem() == null) return left;
    return right.getSelectedItem() == null ? right : null;
  }

  private String chooseLabel(JComboBox<String> picker) {
    return picker == left ? CHOOSE_A : CHOOSE_B;
  }

  @Override
  public JButton defaultButton() {
    return next.isVisible() ? next : closeButton();
  }

  /// The site read its plans again. A plan that left the site, or was saved again under its ID, can
  /// no longer stand for what this comparison read, so the listing and pair are read again. An
  /// unchanged listing keeps the comparison as it is.
  public void catalogChanged() {
    if (closed || backend == null || !listed) return;
    if (!ComparablePlans.of(backend.catalog()).equals(listedPlans)) discover();
  }

  private void discover() {
    var source = backend;
    if (closed || source == null) return;
    listed = false;
    setPickersEnabled(false);
    String a = (String) left.getSelectedItem();
    String b = (String) right.getSelectedItem();
    var catalog = source.catalog();
    listedPlans = ComparablePlans.of(catalog);
    progress("Refreshing plans.", this::discover);
    run(
        () -> readListing(source, catalog),
        result -> {
          if (!result.listed()) {
            discoveryFailed(result.discovery().reason());
            return;
          }
          showListing(result, a, b);
        },
        error -> discoveryFailed(error.toString()));
  }

  private void showListing(Listing result, @Nullable String a, @Nullable String b) {
    var ids = result.discovery().planIds();
    choices = result.choices();
    // A null entry allows clearing either role. The remaining values stay exact IDs for
    // the combo box's native type-to-select and the comparison's identity checks.
    var values = new String[ids.size() + 1];
    for (int i = 0; i < ids.size(); i++) values[i + 1] = ids.get(i);
    updating = true;
    try {
      left.setModel(new DefaultComboBoxModel<>(values));
      right.setModel(new DefaultComboBoxModel<>(values));
      String from = a == null ? initialFrom : a;
      String to = b == null ? initialTo : b;
      initialFrom = initialTo = null;
      left.setSelectedItem(from != null && ids.contains(from) ? from : null);
      right.setSelectedItem(to != null && ids.contains(to) ? to : null);
    } finally {
      updating = false;
    }
    listed = true;
    setPickersEnabled(ids.size() >= 2);
    describePickers();
    if (left.isEnabled() && missingPicker() == null) {
      compareSelected();
    } else {
      observation = null;
      prompt();
    }
  }

  private void discoveryFailed(String reason) {
    readControl("Retry", this::discover);
    show("Studio couldn’t list the saved plans." + earlier(false), withEarlierDetails(reason));
  }

  private void setPickersEnabled(boolean enabled) {
    left.setEnabled(enabled);
    right.setEnabled(enabled);
  }

  private void prompt() {
    readControl("Refresh", this::discover);
    updateNext();
    refreshActions();
    show(selectionPrompt(), null);
  }

  private String selectionPrompt() {
    return switch (left.getItemCount() - 1) {
      case 0 -> "No saved plans yet. Save two plans to compare them.";
      case 1 -> "Save one more plan to compare them.";
      default -> {
        if (right.getSelectedItem() == null && left.getSelectedItem() == null)
          yield "Choose Plan A, then choose Plan B as the destination.";
        yield missingPicker() == left
            ? "Choose Plan A to compare with the selected destination."
            : "Choose Plan B as the destination for the comparison.";
      }
    };
  }

  private void selectionChanged() {
    if (closed || updating || !listed || left.getItemCount() < 3) return;
    describePickers();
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
      updateNext();
      show("Choose two different plans. Plan B is the destination.", null);
      return;
    }
    var source = Objects.requireNonNull(backend); // Only a listing leads here.
    progress("Loading the two saved plans", this::compareSelected);
    run(
        () -> {
          var first = new PlanRead(a, source.inspect(a));
          if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
          var second = new PlanRead(b, source.inspect(b));
          String cells =
              first.matches() && second.matches()
                  ? source.cells(a, b, first.result(), second.result())
                  : null;
          return new ReadPair(first, second, cells);
        },
        this::publishComparison,
        error -> {
          readControl("Retry", this::compareSelected);
          show(
              "Studio couldn’t compare the selected plans." + earlier(false),
              withEarlierDetails("Plan A: " + a + "\nPlan B: " + b + "\n\n" + error));
        });
  }

  private void publishComparison(ReadPair pair) {
    rememberChoice(pair.first());
    rememberChoice(pair.second());
    describePickers();
    String description = pair.description();
    if (pair.matches()) {
      observation = new CompletedComparison(description, pair.fingerprints());
      readControl("Refresh", this::discover);
      updateDestination(pair.second());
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

  public record PlanRead(String id, PlanInspection.Result result) {
    boolean matches() {
      var manifest = result.manifest();
      return manifest != null && id.equals(manifest.planId());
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
      var manifest = result.manifest();
      String manifestId =
          manifest != null ? "Saved manifest plan ID: " + manifest.planId() + "\n" : "";
      return id + "\n" + manifestId + result.reason();
    }
  }

  /// An observation of the exact distinct IDs captured when the read began.
  private record ReadPair(PlanRead first, PlanRead second, @Nullable String cells) {
    boolean matches() {
      return first.matches() && second.matches();
    }

    String description() {
      return cells != null
          ? cells
          : PlanComparison.describe(first.id(), first.result(), second.id(), second.result());
    }

    String fingerprints() {
      // Both plans match, so each has a manifest.
      return "Engine model ID\n  A: "
          + Objects.requireNonNull(first.result().manifest()).provenance().model()
          + "\n  B: "
          + Objects.requireNonNull(second.result().manifest()).provenance().model();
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

  private <T> void run(Callable<T> task, Consumer<T> accept, Consumer<Throwable> failed) {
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
            : "Showing the last comparison. Studio couldn’t check it again.")
        + "\n\n"
        + observation.text();
  }

  private @Nullable String withEarlierDetails(@Nullable String reason) {
    if (observation == null) return reason;
    String prior = "Last comparison\n" + observation.fingerprints();
    return reason == null ? prior : reason + "\n\n" + prior;
  }

  private void show(String summary, @Nullable String diagnostic) {
    diagnosticHost.removeAll();
    diagnosticHost.setVisible(diagnostic != null);
    if (diagnostic != null)
      diagnosticHost.add(ProblemDetails.disclosure("planComparisonRawDetails", diagnostic));
    details.setText(summary);
    details.setCaretPosition(0);
    fit();
  }

  boolean closed() {
    return closed;
  }

  void close() {
    closed = true;
    updateDestination(null);
    cancel();
  }
}
