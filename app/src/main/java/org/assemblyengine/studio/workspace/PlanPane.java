package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.ScrollPaneConstants;
import javax.swing.Scrollable;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;

/// Saved plans and their receipts share one selection list and distinct detail views.
public final class PlanPane extends StudioPanel {
  public enum ApplyReceipt {
    NOT_CHECKED("Apply receipts not checked"),
    NOT_FOUND(CommandDefaults.NO_COMPLETED_APPLY),
    RECORDED(CommandDefaults.APPLY_RECORDED),
    ROLLED_BACK(PlanList.ROLLED_BACK);

    final String label;

    ApplyReceipt(String label) {
      this.label = label;
    }
  }

  /// @param rolledBack the sentence that says which receipt rolled the plan back and when, shown
  ///   under the plan's counts, or empty
  public record Metadata(
      String dateLabel, ApplyReceipt appliedState, String currentDesignStatus, String rolledBack) {
    public Metadata {
      Objects.requireNonNull(appliedState);
      Objects.requireNonNull(currentDesignStatus);
      Objects.requireNonNull(rolledBack);
    }

    public Metadata(String dateLabel, ApplyReceipt appliedState, String currentDesignStatus) {
      this(dateLabel, appliedState, currentDesignStatus, "");
    }
  }

  private static final Metadata UNCHECKED =
      new Metadata("Date unavailable", ApplyReceipt.NOT_CHECKED, "Current design not checked");
  private final CardLayout cards = new CardLayout();
  private final JPanel detailCards = new StudioPanel(cards);
  final PlanList records = new PlanList();
  private final Prose snapshotLine = Prose.small("", "text-secondary");
  // Said beside the counts, which stay those of the plan: they do not show the undo.
  private final Prose rolledBackLine = Prose.of("", "text-primary");
  private final JLabel title = Ui.label("", "text-primary");
  private final JLabel date = Ui.small("", "text-secondary");
  private final JLabel elements = exactValue("selectedPlanElements");
  private final JLabel fingerprint = exactValue("selectedPlanFingerprint");
  private final JLabel snapshot = exactValue("selectedPlanSnapshot");
  private final JLabel engine = exactValue("selectedPlanEngine");
  private final JPanel facts =
      artifactFacts(
          artifactFact("Elements", elements),
          artifactFact("Design fingerprint", fingerprint),
          artifactFact("World snapshot", snapshot),
          artifactFact("Engine build", engine));
  private final JPanel badge = new StudioPanel(new BorderLayout());
  private final Prose summary = Prose.of("", "text-primary");
  private final Prose design = Prose.of("", "text-secondary");
  private final Prose details = Prose.of("", "text-secondary");
  private final Prose applyBlock = Prose.small("", "text-secondary");
  private final JPanel problemDetails = new StudioPanel(new BorderLayout());
  private final JButton next = Buttons.secondary("", Buttons.Height.COMPACT);
  private final JPanel nextRow = Ui.row(0, next);
  private final Prose inspectionRecord = Prose.small("", "text-secondary");
  private final Disclosure disclosure;
  private final MaterialPanel material = new MaterialPanel();
  private final PlanRenders renders;
  private final JTabbedPane information = Tabs.create();
  private final JButton render = Buttons.secondary("Render…", Buttons.Height.COMPACT);
  private final JButton apply = Buttons.primary("Apply…", Buttons.Height.COMPACT);
  private final JButton create = Buttons.secondary("Create plan…", Buttons.Height.COMPACT);
  // Under the summary's sentence that the site uses another snapshot or block list: the command
  // the sentence points to, there to press. It is offered only while pressing it would work.
  private final JButton again = Buttons.secondary("Create plan…", Buttons.Height.COMPACT);
  private final JPanel againRow = Ui.row(0, again);
  private String snapshotAction;
  private final Consumer<String> renderRequested;
  private ActionContext actions;
  private Consumer<String> applyRequested;
  private Consumer<String> rollBackRequested;
  private String renderReason;
  private String applyReason;
  private java.util.function.Function<String, List<EngineFinding>> planFindings = id -> List.of();
  private java.util.function.Predicate<String> inPlace = id -> false;
  private java.util.function.Function<String, PlanList.World> world = id -> PlanList.World.UNKNOWN;
  private java.util.function.Function<String, String> appliedBy = id -> null;
  private java.util.function.Function<String, String> partway = id -> null;

  /// What the saved files of a plan the pane has read say of whether it can be applied.
  ///
  /// @param readProblem why the plan couldn't be read, or null
  /// @param cells what its cells come to
  /// @param releases whether it releases an element, which Apply does even with no cells to write
  /// @param renamed whether it releases an element whose cells were all in place, as a rename does
  private record Content(
      String readProblem,
      boolean blocking,
      PlanList.CellState cells,
      boolean releases,
      boolean renamed) {}

  // By plan id, which names a plan's content, so what was read of it stays true.
  private final java.util.Map<String, Content> contents = new java.util.HashMap<>();

  /// Where the pane finds the findings of the run that made a plan, which the plan directory does
  /// not keep: empty for a plan Studio did not make in this session.
  void planFindings(java.util.function.Function<String, List<EngineFinding>> findings) {
    planFindings = java.util.Objects.requireNonNull(findings);
  }

  /// Where the pane learns whether the run that made a plan found every cell of its elements in
  /// place, which Studio keeps with the plan's date, and whether the world still holds them.
  void world(
      java.util.function.Predicate<String> inPlace,
      java.util.function.Function<String, PlanList.World> world) {
    this.inPlace = java.util.Objects.requireNonNull(inPlace);
    this.world = java.util.Objects.requireNonNull(world);
    records.world(world);
  }

  static final String NO_CELLS = "This plan has no cells to apply.";

  /// An empty plan of a design with no element, which is not one whose cells are already placed.
  static final String NO_ELEMENTS =
      "This plan has no cells because the design has no elements yet. Add a design file or the"
          + " example, then plan again.";

  private java.util.function.BooleanSupplier designEmpty = () -> false;

  /// @param empty whether the checked design declares no element
  void designEmpty(java.util.function.BooleanSupplier empty) {
    designEmpty = java.util.Objects.requireNonNull(empty);
  }

  /// Where the pane learns which finished Apply holds a plan in the world now: the id of its
  /// receipt, or null for a plan no Apply holds, as one rolled back. The toolbar takes its Apply
  /// away by the same receipts ([CommandFlow.Facts#applied]).
  void applied(java.util.function.Function<String, String> receipt) {
    appliedBy = java.util.Objects.requireNonNull(receipt);
    updateActions();
  }

  /// Where the pane learns what to say of a staged plan an earlier Apply stopped partway through,
  /// which Apply can finish: null for any other plan.
  void stoppedPartway(java.util.function.Function<String, String> note) {
    partway = java.util.Objects.requireNonNull(note);
    updateActions();
  }

  /// What the summary says of a plan a finished Apply holds, where Apply is off. Applying it again
  /// is not refused up front: the server would fail the transaction, since its cells no longer hold
  /// what the plan expects, and leave a failed receipt.
  static String applied(String receipt) {
    return "Apply "
        + CommandDefaults.shortId(receipt)
        + " wrote this plan to the world. Roll back to undo it, or create a new plan for the next"
        + " change.";
  }

  /// What the summary says of a plan whose design is already in the world, where Apply is off.
  static final String IN_WORLD =
      "This design is already in the world. The world snapshot holds every cell it sets, so there"
          + " is nothing to apply.";

  private String nextAction;
  private boolean retryRead;
  private boolean blocking;
  private String selectedPlan;
  private ReceiptSummary receipt;
  private boolean receiptShowing;
  private boolean closed;

  public PlanPane(Path site, Consumer<String> renderRequested) {
    this.renderRequested = Objects.requireNonNull(renderRequested);
    renderReason = site == null ? "Open a local site to render this plan." : null;
    renders = new PlanRenders(site, this::renderDisplayedPlan);
    setLayout(new BorderLayout());
    add(records, BorderLayout.NORTH);
    add(detailCards);
    setName("selectedPlanPane");
    StudioTheme.bg(this, "surface-panel");

    int gap = StudioTheme.px("space-6");
    title.setName("selectedPlanTitle");
    applyBlock.setName("selectedPlanApplyReason");
    problemDetails.setOpaque(false);
    next.setName("selectedPlanNext");
    next.addActionListener(e -> {
      // Roll back is of the receipt that holds this plan, not of whichever one is selected.
      if ("server.rollback".equals(nextAction)) rollBackRequested.accept(selectedPlan);
      else MenuBars.dispatch(actions, nextAction);
    });
    date.setName("selectedPlanDate");
    badge.setOpaque(false);
    var header = artifactHeader(title, date, badge);
    summary.setName("selectedPlanSummary");
    rolledBackLine.setName("selectedPlanRolledBack");
    rolledBackLine.setVisible(false);
    snapshotLine.setName("selectedPlanSnapshotLine");
    snapshotLine.setVisible(false);
    again.setName("selectedPlanAgain");
    again.addActionListener(e -> {
      if (snapshotAction != null) MenuBars.dispatch(actions, snapshotAction);
    });
    againRow.setVisible(false);
    design.setName("selectedPlanDesign");
    details.setFocusable(false);
    inspectionRecord.setVisible(false);
    details.setName("selectedPlanDetails");
    configureAction(render, "renderPlan", "Render selected plan", this::renderDisplayedPlan);
    configureAction(
        apply, "applyPlan", "Apply selected plan", () -> applyRequested.accept(selectedPlan));
    var actionsRow = Ui.row(gap, apply, render);
    actionsRow.setName("selectedPlanActions");

    var detailFacts = Ui.column(gap, header, design, facts, details, inspectionRecord);
    disclosure = new Disclosure("Details", "planDetailsDisclosure", detailFacts);
    var summaryBody =
        new SummaryBody(
            summary,
            rolledBackLine,
            snapshotLine,
            againRow,
            actionsRow,
            applyBlock,
            nextRow,
            problemDetails,
            renders,
            disclosure);
    var scroll =
        new JScrollPane(
            summaryBody,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setBorder(null);
    StudioTheme.bg(scroll.getViewport(), "surface-panel");
    scroll
        .getViewport()
        .addChangeListener(event -> summaryBody.viewportChanged(scroll.getViewport().getWidth()));
    information.addTab("Summary", PaneContent.fill(scroll));
    information.addTab("Material", material);
    information.getAccessibleContext().setAccessibleName("Plan information");
    var plan = new StudioPanel(new BorderLayout());
    plan.setOpaque(false);
    plan.add(information, BorderLayout.CENTER);
    detailCards.add(plan, "plan");

    create.setName("selectedPlanCreate");
    create.addActionListener(
        e -> MenuBars.dispatch(actions, actions.demo() ? "file.open-site" : "plan.again"));
    detailCards.add(
        PaneContent.fill(
            new EmptyState(
                "plan",
                Ui.heading("No plan selected"),
                Ui.small("Plans you create appear here.", "text-secondary"),
                create)),
        "empty");
    clearPlan();
  }

  static JPanel artifactHeader(JLabel id, JLabel date, JPanel badge) {
    var identity = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
    identity.setOpaque(false);
    identity.add(id);
    identity.add(badge, BorderLayout.EAST);
    return Ui.column(StudioTheme.px("space-4"), identity, date);
  }

  static JLabel exactValue(String name) {
    var label = Ui.label("", "text-primary");
    label.setName(name);
    label.setFont(StudioTheme.font("code-small"));
    return label;
  }

  static void exactText(JLabel value, String display, String full) {
    value.setText(display);
    value.setToolTipText(full);
    value.getAccessibleContext().setAccessibleName(full);
  }

  static JPanel artifactFact(String name, JLabel value) {
    var row = new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
    row.setOpaque(false);
    var caption = Ui.small(name, "text-secondary");
    caption.setLabelFor(value);
    row.add(caption, BorderLayout.WEST);
    row.add(value);
    return row;
  }

  static JPanel artifactFacts(JComponent... rows) {
    var captions = new java.util.ArrayList<JLabel>(rows.length);
    int width = 0;
    for (var row : rows) {
      if (row.getLayout() instanceof BorderLayout layout
          && layout.getLayoutComponent(BorderLayout.WEST) instanceof JLabel caption) {
        captions.add(caption);
        width = Math.max(width, caption.getPreferredSize().width);
      }
    }
    for (var caption : captions)
      caption.setPreferredSize(new Dimension(width, caption.getPreferredSize().height));
    return Ui.column(StudioTheme.px("space-2"), rows);
  }

  void showReceipt(ReceiptSummary card) {
    if (receipt == null) {
      receipt = Objects.requireNonNull(card);
      var scroll =
          new JScrollPane(
              card,
              JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
              JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
      scroll.setBorder(null);
      StudioTheme.bg(scroll.getViewport(), "surface-panel");
      scroll
          .getViewport()
          .addChangeListener(event -> card.viewportChanged(scroll.getViewport().getWidth()));
      detailCards.add(scroll, "receipt");
    }
    receiptShowing = true;
    updateActions();
    getAccessibleContext().setAccessibleName("Plan, selected receipt");
    cards.show(detailCards, "receipt");
  }

  boolean isReceiptShowing() {
    return receiptShowing;
  }

  public void attachActions(ActionContext actions) {
    this.actions = Objects.requireNonNull(actions);
    material.attachActions(actions);
    updateActions();
  }

  /// These callbacks open the parent command confirmation; this pane never runs a command.
  public void onApply(Consumer<String> callback) {
    applyRequested = Objects.requireNonNull(callback);
    updateActions();
  }

  /// Opens the Roll back review of the receipt of the Apply that holds the plan.
  void onRollBack(Consumer<String> callback) {
    rollBackRequested = Objects.requireNonNull(callback);
  }

  public void setActionAvailability(String renderReason, String applyReason) {
    this.renderReason = renderReason;
    this.applyReason = applyReason;
    updateActions();
  }

  public CompletableFuture<Void> showPlan(String id, PlanInspection.Result result) {
    return showPlan(id, result, UNCHECKED);
  }

  public CompletableFuture<Void> showPlan(
      String id, PlanInspection.Result result, Metadata metadata) {
    return showPlan(id, result, metadata, null);
  }

  CompletableFuture<Void> showPlan(
      String id, PlanInspection.Result result, Metadata metadata, java.time.Instant modified) {
    if (id == null || !id.matches("p-[0-9a-f]{16}")) {
      throw new IllegalArgumentException("A full plan ID is required");
    }
    if (result.manifest() != null && !id.equals(result.manifest().planId())) {
      throw new IllegalArgumentException("The inspection belongs to another plan");
    }
    if (receiptShowing || !id.equals(selectedPlan)) {
      disclosure.setExpanded(false);
      snapshot("");
      information.setSelectedIndex(0);
    }
    selectedPlan = id;
    receiptShowing = false;
    records.highlight(id);
    cards.show(detailCards, "plan");
    getAccessibleContext().setAccessibleName("Plan");
    exactText(title, CommandDefaults.shortId(id), id);
    var counts = CellCounts.of(result.cells());
    var cells = counts == null ? PlanList.CellState.UNKNOWN : counts.state();
    // The engine says an element's cells are all in place with a warning on it, which read as six
    // problems after an Apply and a fetch. A plan that writes and clears nothing, releases nothing,
    // and has that warning from the run that made it is said to be in the world. An empty plan
    // alone is not: it may be one of a design with no element, or one Studio didn't make.
    var findings = planFindings.apply(id);
    boolean renamed =
        findings.stream().anyMatch(EngineFinding::alreadyInPlace)
            && result.manifest() != null
            && result.manifest().releases();
    if (cells == PlanList.CellState.EMPTY
        && inPlace.test(id)
        && result.manifest() != null
        && !result.manifest().blocking()
        && !result.manifest().releases()) cells = PlanList.CellState.IN_WORLD;
    records.recordCells(id, cells, modified);
    blocking = result.manifest() != null && result.manifest().blocking();
    contents.put(
        id,
        new Content(
            result.manifest() == null ? planReadProblem(result) : null,
            blocking,
            cells,
            result.manifest() != null && result.manifest().releases(),
            renamed));
    retryRead = result.readFailed();
    summary.setText(
        result.manifest() == null
            ? ""
            : (counts == null ? "Change counts not available" : counts.text())
                + (cells == PlanList.CellState.NO_BLOCK_CHANGES
                    ? "\nThis plan contains no block writes or clears."
                    : ""));
    summary.setVisible(result.manifest() != null);
    updateMetadata(metadata);
    updateManifestFacts(result);
    inspectionRecord.setVisible(false);
    updateActions();
    return CompletableFuture.allOf(material.showPlan(result.cells()), renders.showPlan(id));
  }

  /// Why Apply can't open for a plan, from the Apply that holds it or what its saved files say, or
  /// null when they say nothing against it or the pane hasn't read the plan. The Plan pane's Apply
  /// and the toolbar's both ask this, so the two are on and off together and give the same reason.
  /// Whether the plan's files say it has no cells at all, so a render of it would draw nothing. An
  /// applied plan, or one whose cells are already in the world, still has cells to draw.
  boolean drawsNothing(String id) {
    var content = id == null ? null : contents.get(id);
    return content != null
        && content.readProblem() == null
        && !content.releases()
        && content.cells() == PlanList.CellState.EMPTY;
  }

  String contentReason(String id) {
    var receipt = id == null ? null : appliedBy.apply(id);
    if (receipt != null) return applied(receipt);
    var content = id == null ? null : contents.get(id);
    if (content == null) return null;
    if (content.readProblem() != null) return content.readProblem();
    if (content.blocking()) return "This plan records findings that prevent Apply.";
    // Apply refuses only a plan with no cells that releases nothing. One that releases
    // an element has that to apply.
    if (content.releases()) return null;
    return switch (content.cells()) {
      case EMPTY -> designEmpty.getAsBoolean() ? NO_ELEMENTS : NO_CELLS;
      case IN_WORLD -> {
        var known = world.apply(id);
        yield switch (known.kind()) {
          case CURRENT -> IN_WORLD;
          case CHANGED -> NO_CELLS + " " + known.changed();
          case OTHER_SNAPSHOT, UNKNOWN, NO_SNAPSHOT -> NO_CELLS;
        };
      }
      default -> null;
    };
  }

  /// What is worth knowing before applying a plan that can be applied, or null: that an earlier
  /// Apply stopped partway, or what a rename does to cells already in place.
  private String contentNote(String id) {
    var stopped = id == null ? null : partway.apply(id);
    if (stopped != null) return stopped;
    var content = id == null ? null : contents.get(id);
    return content != null && content.renamed()
        ? org.assemblyengine.studio.cli.PlanEvents.RENAMED
        : null;
  }

  /// Whether the pane has read the plan's files and they could be read. A failed read is not kept
  /// as the plan's content: it may have been of a plan still being written.
  boolean readWhole(String id) {
    var content = id == null ? null : contents.get(id);
    return content != null && content.readProblem() == null;
  }

  /// Whether the plan is of a design the world holds now, which needs no next step.
  private boolean inWorld(String id) {
    var content = id == null ? null : contents.get(id);
    return content != null
        && content.readProblem() == null
        && content.cells() == PlanList.CellState.IN_WORLD
        && world.apply(id).kind() == PlanList.World.Kind.CURRENT;
  }

  /// Whether the world has changed since the snapshot of a plan whose cells were all in place, so
  /// the next step is to fetch it again.
  private boolean worldChanged(String id) {
    var content = id == null ? null : contents.get(id);
    return content != null
        && content.readProblem() == null
        && content.cells() == PlanList.CellState.IN_WORLD
        && world.apply(id).kind() == PlanList.World.Kind.CHANGED;
  }

  private static String planReadProblem(PlanInspection.Result result) {
    if (result.usesOlderFormat()) return "This plan uses an older format. Create a new plan.";
    return switch (result.status()) {
      case ABSENT -> "The plan file is missing.";
      case MALFORMED -> "The saved plan is not valid.";
      case UNSUPPORTED -> "This plan uses a format Studio cannot read.";
      case REFUSED -> "Studio did not open this plan.";
      default -> "Studio couldn’t read this plan.";
    };
  }

  void snapshot(String text) {
    snapshot(text, null);
  }

  /// @param action the command the text points to and that can run now, put under it as a button:
  ///   `plan.again` when it says to create a new plan, `go.newest-plan` when it names the newest
  ///   plan, `language.restart` when it says the engine is stopped, or null for no button
  void snapshot(String text, String action) {
    if (!Objects.equals(action, snapshotAction)) {
      snapshotAction = action;
      updateActions();
    }
    if (text.equals(snapshotLine.getText()) && snapshotLine.isVisible() == !text.isEmpty()) return;
    snapshotLine.setText(text);
    snapshotLine.getAccessibleContext().setAccessibleName(text);
    snapshotLine.setVisible(!text.isEmpty());
    // The line can grow by two sentences while the plan stays on show.
    snapshotLine.revalidate();
  }

  void showInspectionRecord(String id, String record) {
    if (id.equals(selectedPlan) && !record.isEmpty()) {
      inspectionRecord.setText(record.strip());
      inspectionRecord.setCaretPosition(0);
      inspectionRecord.setVisible(!inspectionRecord.getText().isEmpty());
    }
  }

  private void updateManifestFacts(PlanInspection.Result result) {
    var manifest = result.manifest();
    facts.setVisible(manifest != null);
    if (manifest != null) {
      var values = PlanBrowser.manifestFacts(manifest);
      var fields = List.of(elements, fingerprint, snapshot, engine);
      for (int i = 0; i < fields.size(); i++) {
        String value = values.get(i).value();
        exactText(fields.get(i), value, value);
      }
    }
    boolean cellsAvailable = result.cells().status() == PlanCells.Status.AVAILABLE;
    details.setText(
        cellsAvailable ? "These facts describe the saved plan, not the world now." : "");
    details.setVisible(cellsAvailable);
    disclosure.setVisible(manifest != null);
    problemDetails.removeAll();
    String diagnostic =
        manifest == null ? result.reason() : cellsAvailable ? "" : result.cells().reason();
    problemDetails.setVisible(!diagnostic.isBlank());
    if (!diagnostic.isBlank())
      problemDetails.add(ProblemDetails.disclosure("selectedPlanProblemDetails", diagnostic));
  }

  public void updateMetadata(Metadata metadata) {
    Objects.requireNonNull(metadata);
    if (selectedPlan == null) return;
    date.setText(metadata.dateLabel());
    date.setToolTipText(date.getText());
    var state = metadata.appliedState().label;
    if (badge.getComponentCount() == 0
        || !state.equals(((JLabel) badge.getComponent(0)).getText())) {
      badge.removeAll();
      var chip = new Chip(state, Chip.Kind.PLAIN);
      chip.setName("selectedPlanState");
      badge.add(chip);
      badge.setMaximumSize(badge.getPreferredSize());
      badge.revalidate();
      badge.repaint();
    }
    design.setText(metadata.currentDesignStatus());
    // What the world holds can change with no new plan: an Apply, a Roll back or a fetch.
    updateActions();
    records.refreshStatus();
    rolledBackLine.setText(metadata.rolledBack());
    rolledBackLine.getAccessibleContext().setAccessibleName(metadata.rolledBack());
    rolledBackLine.setVisible(!metadata.rolledBack().isEmpty());
    rolledBackLine.revalidate();
  }

  public String selectedPlanId() {
    return selectedPlan;
  }

  boolean retryReadAvailable() {
    return !closed && !receiptShowing && selectedPlan != null && retryRead;
  }

  PlanRenders renders() {
    return renders;
  }

  public CompletableFuture<Void> refreshRenders() {
    return renders.refresh();
  }

  public void clearPlan() {
    selectedPlan = null;
    receiptShowing = false;
    cards.show(detailCards, "empty");
    getAccessibleContext().setAccessibleName("Plan, none selected");
    title.setText("");
    title.setToolTipText(null);
    summary.setText("");
    details.setText("");
    disclosure.setExpanded(false);
    material.clear();
    renders.clear();
    updateActions();
  }

  public void showMaterial() {
    if (receiptShowing || selectedPlan == null) return;
    information.setSelectedIndex(1);
    material.focusContent();
  }

  MaterialPanel material() {
    return material;
  }

  public void close() {
    closed = true;
    updateActions();
    material.clear();
    renders.clear();
  }

  private void updateActions() {
    var content = selectedPlan == null ? null : contents.get(selectedPlan);
    String renderProblem = content == null ? null : content.readProblem();
    if (renderProblem == null && drawsNothing(selectedPlan))
      renderProblem = "This plan has no cells to render.";
    availability(render, renderRequested, renderProblem == null ? renderReason : renderProblem);
    renders.setRetryUnavailable(render.isEnabled() ? null : render.getToolTipText());
    String reason = applyReason(selectedPlan, applyReason);
    availability(apply, applyRequested, reason);
    var said = reason != null ? reason : contentNote(selectedPlan);
    applyBlock.setText(said == null ? "" : said);
    applyBlock.setVisible(said != null);
    nextAction =
        actions == null || closed || selectedPlan == null || reason == null || inWorld(selectedPlan)
            ? null
            : appliedBy.apply(selectedPlan) != null
                ? rollBackRequested != null && actions.unavailableReason("server.rollback") == null
                    ? "server.rollback"
                    : null
                : retryReadAvailable()
                    ? "plan.retry-read"
                    : blocking && actions.unavailableReason("view.findings") == null
                        ? "view.findings"
                        // A new plan from the same snapshot would say the same: the world comes
                        // first.
                        : worldChanged(selectedPlan)
                            ? actions.unavailableReason("server.fetch-world") == null
                                ? "server.fetch-world"
                                : null
                            // One Create plan… is enough: the one under the snapshot sentence
                            // stands.
                            : !"plan.again".equals(snapshotAction)
                                    && actions.primaryCommand("plan.again")
                                ? "plan.again"
                                : null;
    nextRow.setVisible(nextAction != null);
    next.setActionCommand(nextAction);
    if (nextAction != null) {
      next.setText(
          switch (nextAction) {
            case "plan.retry-read" -> "Retry";
            case "view.findings" -> "Show current findings";
            case "server.fetch-world" -> "Fetch world…";
            case "server.rollback" -> "Roll back…";
            default -> "Create plan…";
          });
    }
    boolean offerAgain = snapshotAction != null && actions != null && !closed && !actions.demo();
    if (offerAgain) {
      again.setText(
          snapshotAction.equals("plan.again")
              ? "Create plan…"
              : org.assemblyengine.studio.actions.Actions.get(snapshotAction).name());
      again.putClientProperty("studio.actionId", snapshotAction);
    }
    if (againRow.isVisible() != offerAgain) {
      againRow.setVisible(offerAgain);
      againRow.revalidate();
    }
    create.setVisible(
        actions != null && !closed && (actions.demo() || actions.primaryCommand("plan.again")));
    create.setText(actions != null && actions.demo() ? "Open site…" : "Create plan…");
  }

  /// Why Apply can't open for a plan: what the plan's files say first, then `commandReason`, why
  /// the command can't run at all. One rule for the Plan pane's Apply and the toolbar's.
  String applyReason(String id, String commandReason) {
    var content = contentReason(id);
    return content != null ? content : commandReason;
  }

  private void availability(JButton button, Consumer<String> callback, String reason) {
    String unavailable =
        closed
            ? "This plan pane is closed."
            : selectedPlan == null || receiptShowing
                ? "Select a plan first."
                : reason != null ? reason : callback == null ? "The command is unavailable." : null;
    button.setEnabled(unavailable == null);
    button.setToolTipText(
        unavailable == null ? "Open command confirmation for " + selectedPlan : unavailable);
  }

  private void renderDisplayedPlan() {
    if (!closed && !receiptShowing && selectedPlan != null && render.isEnabled())
      renderRequested.accept(selectedPlan);
  }

  private void configureAction(
      JButton button, String name, String accessibleName, Runnable callback) {
    button.setName(name);
    button.getAccessibleContext().setAccessibleName(accessibleName);
    button.addActionListener(e -> {
      if (!closed && selectedPlan != null) callback.run();
    });
  }

  private record CellCounts(long writes, long clears, long confirms, long conflicts) {
    static CellCounts of(PlanCells.Result cells) {
      if (cells.status() != PlanCells.Status.AVAILABLE) return null;
      long writes = 0;
      long clears = 0;
      long confirms = 0;
      long conflicts = 0;
      for (var cell : cells.cells()) {
        switch (cell.kind()) {
          case WRITE -> writes++;
          case CLEAR -> clears++;
          case CONFIRM -> confirms++;
          case CONFLICT -> conflicts++;
        }
      }
      return new CellCounts(writes, clears, confirms, conflicts);
    }

    PlanList.CellState state() {
      if (writes > 0 || clears > 0) return PlanList.CellState.CHANGES;
      if (confirms > 0 || conflicts > 0) return PlanList.CellState.NO_BLOCK_CHANGES;
      return PlanList.CellState.EMPTY;
    }

    String text() {
      return String.format(Locale.ROOT, "%,d writes, %,d clears", writes, clears)
          + (confirms == 0 ? "" : String.format(Locale.ROOT, ", %,d confirmations", confirms))
          + (conflicts == 0 ? "" : String.format(Locale.ROOT, ", %,d conflicts", conflicts));
    }
  }

  /// The entire summary scrolls as one piece; the render has no fixed-height slot to letterbox it.
  private final class SummaryBody extends StudioPanel implements Scrollable {
    private final int gap = StudioTheme.px("space-6");
    private int viewportWidth;

    SummaryBody(JComponent... rows) {
      super(null);
      setOpaque(false);
      for (var row : rows) add(row);
    }

    void viewportChanged(int width) {
      if (viewportWidth == width) return;
      viewportWidth = width;
      summary.setWidthHint(width);
      snapshotLine.setWidthHint(width);
      rolledBackLine.setWidthHint(width);
      applyBlock.setWidthHint(width);
      inspectionRecord.setWidthHint(width);
      details.setWidthHint(width);
      design.setWidthHint(width);
      disclosure.content().invalidate();
      disclosure.invalidate();
      revalidate();
    }

    @Override
    public Dimension getPreferredSize() {
      int width = Math.max(viewportWidth, 1);
      int height = 0;
      for (int index = 0; index < getComponentCount(); index++) {
        var row = getComponent(index);
        if (row.isVisible()) height += row.getPreferredSize().height + (height > 0 ? gap : 0);
      }
      return new Dimension(width, height);
    }

    @Override
    public void doLayout() {
      int y = 0;
      for (int index = 0; index < getComponentCount(); index++) {
        var row = getComponent(index);
        if (!row.isVisible()) continue;
        int height = row.getPreferredSize().height;
        row.setBounds(0, y, getWidth(), height);
        y += height + gap;
      }
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
      return StudioTheme.px("row-height-compact");
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
      return visible.height;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
      return false;
    }
  }
}
