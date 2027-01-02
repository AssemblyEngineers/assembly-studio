package org.assemblyengine.studio.workspace.plan;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.HeadlessException;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.ScrollPaneConstants;
import javax.swing.Scrollable;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.InspectorGroup;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.assemblyengine.studio.workspace.inspector.MaterialPanel;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeResult;
import org.jspecify.annotations.Nullable;

/// The plan on show and what Apply would change, with what was applied before behind History.
public final class PlanPane extends StudioPanel implements PlanStanding.Evidence {
  public enum ApplyReceipt {
    NOT_CHECKED("Apply history not checked"),
    NOT_FOUND(CommandDefaults.NO_COMPLETED_APPLY),
    RECORDED(CommandDefaults.APPLY_RECORDED),
    ROLLED_BACK(AppliedChanges.ROLLED_BACK);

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
  static final String NO_PLANS = "Plans you create appear here.";
  static final String PLANS_LISTED = "Show the current plan to see what it would change.";
  private static final String COPY_ID = "plan.copy-id";
  private static final String PLAN_VIEW = "plan";
  private static final String HISTORY_VIEW = "history";
  private static final String SHOW_PLAN = "plan.show-in-preview";
  private static final String SHOW_CURRENT = PlanLead.SHOW_CURRENT;
  private final CardLayout cards = new CardLayout();
  private final JPanel detailCards = new StudioPanel(cards);
  private final AppliedChanges changes = new AppliedChanges();
  private final CardLayout views = new CardLayout();
  private final JPanel viewCards = new StudioPanel(views);
  private boolean historyShowing;
  private final PlanLead lead = new PlanLead();
  private final ResultRow resultRow = new ResultRow();
  private @Nullable WorldChangeResult result;
  // The plan whose comparison the 3D view has put away, after a build or from its bar, or null.
  private @Nullable String comparisonLeft;
  private final Prose snapshotLine = Prose.small("", "text-secondary");
  // Said beside the counts, which stay those of the plan: they do not show the undo.
  private final Prose rolledBackLine = Prose.of("", "text-primary");
  private final JLabel title = lead.title();
  private final JLabel date = Ui.small("", "text-secondary");
  private final JLabel elements = exactValue("selectedPlanElements");
  private final JLabel modelId = exactValue("selectedPlanFingerprint");
  private final JLabel snapshot = exactValue("selectedPlanSnapshot");
  private final JLabel engine = exactValue("selectedPlanEngine");
  private final JPanel facts =
      artifactFacts(
          artifactFact("Elements", elements),
          artifactFact("Engine model ID", modelId),
          artifactFact("World snapshot", snapshot),
          artifactFact("Engine build", engine));
  private final JPanel badge = lead.badge();
  private final PlanFigures figures = new PlanFigures();
  private final PlanElementChanges elementChanges = new PlanElementChanges(this::showElement);
  private Consumer<@Nullable String> elementShown = element -> {};
  // What the summary says beyond the counts, such as stages and releases, or the whole summary
  // when the counts were not read.
  private final Prose summary = Prose.of("", "text-primary");
  private final Prose design = Prose.of("", "text-secondary");
  private final Prose details = Prose.of("", "text-secondary");
  private final Prose applyBlock = lead.applyBlock();
  private final JPanel problemDetails = new StudioPanel(new BorderLayout());
  // Quiet like Show in preview beside it, so the card offers its steps at one weight. Roll back is
  // one of them, and it only opens the review.
  private final JButton next = Buttons.quiet("", Buttons.Height.COMPACT);
  private final JPanel nextRow = Ui.row(0, next);
  private final Prose inspectionRecord = Prose.small("", "text-secondary");
  private final Disclosure disclosure;
  private final InspectorGroup countsCard;
  private final InspectorGroup elementsCard;
  private final InspectorGroup actionsCard;
  private final JButton showComparison = Buttons.quiet("Show comparison", Buttons.Height.COMPACT);
  private final JPanel comparisonRow = Ui.row(0, showComparison);
  private final InspectorGroup detailsCard;
  private final MaterialPanel material = new MaterialPanel();
  private final PlanRenders renders;
  private static final int MATERIAL_TAB = 1;
  private final JTabbedPane planTabs = Tabs.create();
  private PlanLead.State leadState = PlanLead.State.NONE;
  private final JButton render = lead.render();
  private final JButton showInPreview = Buttons.quiet("Show in preview", Buttons.Height.COMPACT);
  private final JButton apply = lead.apply();
  private final JButton create = Buttons.secondary("Open site…", Buttons.Height.COMPACT);
  private final JLabel emptyTitle = Ui.heading("No plan yet");
  private final JLabel emptyHint = Ui.small(NO_PLANS, "text-secondary");
  // Under the summary's sentence that the site uses another snapshot or block list: the command
  // the sentence points to, there to press. It is offered only while pressing it would work.
  private final JButton again = Buttons.secondary("Create plan…", Buttons.Height.COMPACT);
  private final JPanel againRow = Ui.row(0, again);
  private final JButton staging =
      Buttons.secondary(Actions.get(CommandFlow.STAGING).name(), Buttons.Height.COMPACT);
  private final JPanel stagingRow = Ui.row(0, staging);
  private @Nullable String snapshotAction;
  private @Nullable String stagingPlan;
  private final Consumer<String> renderRequested;
  private @Nullable ActionContext actions;
  private @Nullable Consumer<String> applyRequested;
  private @Nullable Consumer<String> rollBackRequested;
  private @Nullable String renderReason;
  private @Nullable String applyReason;
  private BiFunction<String, @Nullable String, PlanEvidence.Findings> planFindings =
      (id, version) -> PlanEvidence.Findings.NONE;
  private BiFunction<String, @Nullable String, PlanHistory.World> world =
      (id, version) -> PlanHistory.World.UNKNOWN;
  private Function<String, @Nullable String> appliedBy = id -> null;
  private Function<String, @Nullable String> partway = id -> null;

  // Only facts derived from plan bytes belong here. The catalog and inspection finish
  // independently, so findings, world and receipts are read when a decision is made.
  private record PlanContents(
      PlanEvidence evidence, @Nullable String version, @Nullable Instant modified) {}

  private final Map<String, PlanContents> contents = new HashMap<>();

  public void planFindings(BiFunction<String, @Nullable String, PlanEvidence.Findings> findings) {
    planFindings = Objects.requireNonNull(findings);
  }

  public void world(BiFunction<String, @Nullable String, PlanHistory.World> world) {
    this.world = Objects.requireNonNull(world);
  }

  private BooleanSupplier designEmpty = () -> false;

  /// @param empty whether the checked design declares no element
  public void designEmpty(BooleanSupplier empty) {
    designEmpty = Objects.requireNonNull(empty);
  }

  /// Where the pane learns which finished Apply holds a plan in the world now: the id of its
  /// receipt, or null for a plan no Apply holds, as one rolled back. The toolbar takes its Apply
  /// away by the same receipts ([CommandFlow.Facts#applied]).
  public void applied(Function<String, @Nullable String> receipt) {
    appliedBy = Objects.requireNonNull(receipt);
    updateActions();
  }

  /// Where the pane learns what to say of a staged plan an earlier Apply stopped partway through,
  /// which Apply can finish: null for any other plan.
  public void stoppedPartway(Function<String, @Nullable String> note) {
    partway = Objects.requireNonNull(note);
    updateActions();
  }

  /// Goes to what the selected plan changes of one element, or of none for null, in the 3D view.
  public void onShowElement(Consumer<@Nullable String> show) {
    elementShown = Objects.requireNonNull(show);
  }

  /// Says which elements of the plan on show can't be gone to in the 3D view, and why. `reason`
  /// takes a plan's ID and an element, and gives null for one that can.
  public void elementsUnavailable(
      BiFunction<@Nullable String, @Nullable String, @Nullable String> reason) {
    elementChanges.block(element -> reason.apply(selectedPlan, element));
  }

  private void showElement(@Nullable String element) {
    elementShown.accept(element);
  }

  private @Nullable String nextAction;
  private @Nullable String selectedPlan;
  private @Nullable ReceiptSummary receipt;
  private boolean receiptShowing;
  private boolean closed;
  private boolean plansListed;

  /// The applied-state label of the selected plan. Only the header reads it, in [#refreshHeader],
  /// so the chip follows what is on show.
  private @Nullable String stateLabel;

  public PlanPane(Path site, Consumer<String> renderRequested) {
    this.renderRequested = Objects.requireNonNull(renderRequested);
    renderReason = site == null ? "Open a local site to render this plan." : null;
    renders = new PlanRenders(site, this::renderDisplayedPlan);
    setLayout(new BorderLayout());
    var planView = new StudioPanel(new BorderLayout());
    planView.setOpaque(false);
    planView.add(lead, BorderLayout.NORTH);
    planView.add(planTabs);
    viewCards.setOpaque(false);
    viewCards.add(planView, PLAN_VIEW);
    viewCards.add(history(), HISTORY_VIEW);
    add(viewCards);
    planTabs.setName("planTabs");
    setName("selectedPlanPane");
    StudioTheme.bg(this, "surface-panel");

    int gap = StudioTheme.px("space-6");
    problemDetails.setOpaque(false);
    next.setName("selectedPlanNext");
    next.addActionListener(e -> {
      // Roll back is of the receipt that holds this plan, not of whichever one is selected.
      // recoveryAction offers this step only while someone listens for it.
      if ("server.rollback".equals(nextAction))
        Objects.requireNonNull(rollBackRequested).accept(selectedPlan);
      else if (actions != null && nextAction != null) MenuBars.dispatch(actions, nextAction);
    });
    date.setName("selectedPlanDate");
    var header = date;
    summary.setName("selectedPlanSummary");
    rolledBackLine.setName("selectedPlanRolledBack");
    rolledBackLine.setVisible(false);
    snapshotLine.setName("selectedPlanSnapshotLine");
    snapshotLine.setVisible(false);
    again.setName("selectedPlanAgain");
    again.addActionListener(e -> {
      if (actions != null && snapshotAction != null) MenuBars.dispatch(actions, snapshotAction);
    });
    againRow.setVisible(false);
    staging.setName("selectedPlanChangeStageLimit");
    staging.putClientProperty("studio.actionId", CommandFlow.STAGING);
    staging.addActionListener(e -> {
      if (actions != null) MenuBars.dispatch(actions, CommandFlow.STAGING);
    });
    stagingRow.setVisible(false);
    design.setName("selectedPlanDesign");
    details.setFocusable(false);
    inspectionRecord.setVisible(false);
    details.setName("selectedPlanDetails");
    configureAction(render, this::renderDisplayedPlan);
    // updateActions blocks the button while no one listens.
    configureAction(apply, () -> Objects.requireNonNull(applyRequested).accept(selectedPlan));
    // Showing a plan switches the preview to Plan mode, so the plan's own actions offer it rather
    // than the preview's Frame button, which only frames the selected element.
    configureAction(
        showInPreview,
        "showPlanInPreview",
        "Show selected plan in preview",
        () -> {
          if (actions != null) MenuBars.dispatch(actions, SHOW_PLAN);
        });
    showInPreview.putClientProperty("studio.actionId", SHOW_PLAN);
    configureComparisonOffer();
    actionsCard =
        new InspectorGroup(
            null, flush(Ui.column(0, Ui.row(gap, showInPreview, nextRow), comparisonRow)));
    actionsCard.setName("selectedPlanPreviewActions");
    countsCard = new InspectorGroup(null, Ui.stack(gap, figures, summary, rolledBackLine));
    countsCard.setName("selectedPlanCounts");
    elementsCard = new InspectorGroup(null, flush(elementChanges));
    elementsCard.setName("selectedPlanElementsCard");

    var detailFacts = Ui.column(gap, header, design, facts, details, inspectionRecord);
    // The toggle pads its own label, so the card holds the disclosure flush and the facts are
    // brought in to the card's text edge here.
    int factsEdge = StudioTheme.px("space-6");
    detailFacts.setBorder(Ui.pad(0, factsEdge, StudioTheme.px("space-2"), factsEdge));
    disclosure = new Disclosure("Details", "planDetailsDisclosure", detailFacts);
    disclosure.toggle().getAccessibleContext().setAccessibleName("Plan details");
    detailsCard = new InspectorGroup(null, flush(disclosure));
    installSummary();
    installEmptyState();
    clearPlan();
  }

  /// Marks a row of controls that pad their own text, so their labels line up with the text of the
  /// card above rather than sitting a control's padding further in.
  private static JComponent flush(JComponent row) {
    row.putClientProperty(InspectorGroup.FLUSH, Boolean.TRUE);
    return row;
  }

  private JPanel history() {
    var back = Buttons.quiet("Back to plan", Buttons.Height.COMPACT);
    back.setName("planHistoryBack");
    back.setIcon(Icons.get("chevron-left"));
    back.addActionListener(event -> {
      showPlanView();
      FocusReturn.request(planTabs);
    });
    int pad = StudioTheme.px("space-8");
    var title = Ui.heading("Applied changes");
    var about = Ui.small("What this site has changed in the world.", "text-secondary");
    // A quiet button brings its own padding. The text takes the same, so its icon and the words
    // under it share the pane title's edge.
    int lead = back.getInsets().left;
    for (var text : List.of(title, about)) text.setBorder(Ui.pad(0, lead, 0, 0));
    var head = Ui.column(StudioTheme.px("space-4"), Ui.row(0, back), title, about);
    int inset = PaneContent.inset();
    head.setBorder(Ui.pad(pad, inset - lead, pad, inset));
    var history = new StudioPanel(new BorderLayout());
    history.setName("planHistory");
    history.setOpaque(false);
    history.add(head, BorderLayout.NORTH);
    history.add(changes);
    return history;
  }

  private void showPlanView() {
    historyShowing = false;
    views.show(viewCards, PLAN_VIEW);
  }

  /// Says what a plan of the current design would change next, where Apply would send it.
  void lead(PlanLead.State state) {
    leadState = state;
    refreshHeader();
    showPlanCreation();
  }

  /// Says above the counts how the last Apply or Roll back ended, while the pane shows the plan it
  /// was about.
  ///
  /// @param last the result, or null when there is none to tell
  public void result(@Nullable WorldChangeResult last) {
    result = last;
    showResult();
  }

  /// Takes the plan whose comparison the 3D view has put away, or null for none, so that the pane
  /// can offer it again while that plan is open.
  public void comparisonPutAway(@Nullable String plan) {
    comparisonLeft = plan;
    showComparisonOffer();
  }

  private void configureComparisonOffer() {
    showComparison.setName("selectedPlanComparison");
    showComparison.setToolTipText(
        "Show comparison (" + Actions.get("scene.toggle-plan").keyText() + ")");
    showComparison.putClientProperty("studio.actionId", "scene.toggle-plan");
    showComparison.addActionListener(e -> {
      if (actions != null) MenuBars.dispatch(actions, "scene.toggle-plan");
    });
  }

  // Of the open plan alone, since a plan closed from the bar has no build result, and the last
  // result can be about another plan.
  private void showComparisonOffer() {
    comparisonRow.setVisible(
        !receiptShowing && selectedPlan != null && selectedPlan.equals(comparisonLeft));
  }

  private void showResult() {
    boolean shown = result != null && !receiptShowing && result.plan().equals(selectedPlan);
    resultRow.show(shown ? result : null, actions);
  }

  /// Titles the header for what is on show and whether it is the plan the current design would
  /// apply. An earlier plan says whether its own design has moved on, in place of the current
  /// design's sentence, since that one is about another plan.
  private void refreshHeader() {
    String current = leadState.currentId();
    boolean earlier =
        !receiptShowing && selectedPlan != null && current != null && !selectedPlan.equals(current);
    String full = shownId();
    String name =
        receiptShowing
            ? AppliedChanges.title(receipt == null ? null : receipt.recordedKind())
            : full == null ? noPlan() : "Plan " + CommandDefaults.shortId(full);
    String said =
        receiptShowing ? "" : earlier && !design.getText().isBlank() ? design.getText() : null;
    lead.show(
        leadState,
        new PlanLead.Shown(
            name,
            full == null ? name : full,
            said,
            earlier,
            receiptShowing,
            full == null && !receiptShowing));
    showChip(receiptShowing || selectedPlan == null ? null : stateLabel);
    planTabs.setEnabledAt(MATERIAL_TAB, !receiptShowing);
    showResult();
    showComparisonOffer();
  }

  /// Shows the applied-state chip for `label`, or none when null. A receipt or no plan has none.
  private void showChip(@Nullable String label) {
    boolean shown = badge.getComponentCount() > 0;
    if (label == null ? !shown : shown && label.equals(((JLabel) badge.getComponent(0)).getText()))
      return;
    badge.removeAll();
    if (label != null) {
      var chip = new Chip(label, Chip.Kind.PLAIN);
      chip.setName("selectedPlanState");
      badge.add(chip);
    }
    badge.setMaximumSize(badge.getPreferredSize());
    badge.revalidate();
    badge.repaint();
  }

  /// The full ID of the plan or receipt on show, or null when there is none.
  private @Nullable String shownId() {
    return receiptShowing ? (receipt == null ? null : receipt.selectedId()) : selectedPlan;
  }

  PlanLead planLead() {
    return lead;
  }

  private void installSummary() {
    var summaryBody =
        new SummaryBody(
            resultRow,
            countsCard,
            elementsCard,
            snapshotLine,
            againRow,
            stagingRow,
            actionsCard,
            problemDetails,
            renders,
            detailsCard);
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
    detailCards.add(PaneContent.fill(scroll), "plan");
    planTabs.addTab("Summary", detailCards);
    planTabs.addTab("Material", material);
    planTabs.getAccessibleContext().setAccessibleName("Plan information");
  }

  private void installEmptyState() {
    create.setName("selectedPlanCreate");
    create.addActionListener(e -> {
      if (actions != null)
        MenuBars.dispatch(actions, plansListed ? SHOW_CURRENT : "file.open-site");
    });
    emptyHint.setName("selectedPlanEmptyHint");
    detailCards.add(
        PaneContent.fill(new EmptyState("plan", emptyTitle, emptyHint, create)), "empty");
    showEmptyHint();
  }

  /// What the pane says when no plan is on show: there is none, or there is one to go back to.
  private void showEmptyHint() {
    emptyTitle.setText(noPlan());
    emptyHint.setText(plansListed ? PLANS_LISTED : NO_PLANS);
  }

  private String noPlan() {
    return plansListed ? "No plan open" : "No plan yet";
  }

  /// Follows the site's catalog: what was applied, and whether there is a plan to show.
  public void showCatalog(
      SiteArtifacts.Snapshot catalog, Map<String, ArtifactDate> dates, @Nullable String selected) {
    changes.show(catalog, dates, selected);
    boolean listed = !catalog.plans().isEmpty();
    if (listed == plansListed) return;
    plansListed = listed;
    showEmptyHint();
    updateActions();
    refreshHeader();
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

  static void exactText(JLabel value, @Nullable String display, @Nullable String full) {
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
    var captions = new ArrayList<JLabel>(rows.length);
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
    if (planTabs.getSelectedIndex() == MATERIAL_TAB) planTabs.setSelectedIndex(0);
    updateActions();
    refreshHeader();
    getAccessibleContext().setAccessibleName("Plan, applied change");
    cards.show(detailCards, "receipt");
  }

  boolean isReceiptShowing() {
    return receiptShowing;
  }

  public void attachActions(ActionContext actions) {
    this.actions = Objects.requireNonNull(actions);
    material.attachActions(actions);
    lead.attachActions(actions);
    updateActions();
  }

  /// These callbacks open the parent command confirmation; this pane never runs a command.
  public void onApply(Consumer<String> callback) {
    applyRequested = Objects.requireNonNull(callback);
    updateActions();
  }

  /// Opens the Roll back review of the receipt of the Apply that holds the plan.
  public void onRollBack(Consumer<String> callback) {
    rollBackRequested = Objects.requireNonNull(callback);
  }

  public void setActionAvailability(@Nullable String renderReason, @Nullable String applyReason) {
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
      String id, PlanInspection.Result result, Metadata metadata, @Nullable Instant modified) {
    if (id == null || !id.matches("p-[0-9a-f]{16}")) {
      throw new IllegalArgumentException("A full plan ID is required");
    }
    if (result.manifest() != null && !id.equals(result.manifest().planId())) {
      throw new IllegalArgumentException("The inspection belongs to another plan");
    }
    if (receiptShowing || !id.equals(selectedPlan)) {
      disclosure.setExpanded(false);
      snapshot("");
      // A plan chosen while Material was open starts on its summary; History stays open, since the
      // list may be what the person is working in.
      if (planTabs.getSelectedIndex() == MATERIAL_TAB) planTabs.setSelectedIndex(0);
    }
    selectedPlan = id;
    receiptShowing = false;
    cards.show(detailCards, "plan");
    getAccessibleContext().setAccessibleName("Plan");
    var evidence = PlanEvidence.inspect(result);
    var content = new PlanContents(evidence, result.version(), modified);
    contents.put(id, content);
    showCounts(evidence, PlanEvidence.counts(result.cells()));
    countsCard.setVisible(result.manifest() != null);
    var elementsChanged = PlanEvidence.elements(result.cells());
    elementChanges.show(elementsChanged);
    elementsCard.setVisible(!elementsChanged.isEmpty());
    updateMetadata(metadata);
    updateManifestFacts(result);
    inspectionRecord.setVisible(false);
    updateActions();
    refreshHeader();
    return CompletableFuture.allOf(material.showPlan(result.cells()), renders.showPlan(id));
  }

  /// Shows the counts as figures and the rest of the summary as text under them.
  private void showCounts(PlanEvidence evidence, PlanEvidence.@Nullable CellCounts counts) {
    String said = evidence.summary();
    figures.setVisible(counts != null);
    if (counts != null) {
      figures.show(counts);
      // The summary leads with the counts' sentence, which the figures now say.
      said = said.substring(Math.min(said.length(), counts.text().length())).strip();
    }
    summary.setText(said);
    summary.getAccessibleContext().setAccessibleName(said);
    summary.setVisible(!said.isEmpty());
  }

  private PlanEvidence evidence(@Nullable String id) {
    if (id == null) return PlanEvidence.UNREAD;
    var content = contents.get(id);
    return content == null ? PlanEvidence.UNREAD : evidence(id, content);
  }

  private PlanEvidence evidence(String id, PlanContents content) {
    return withFindings(id, content.version(), content.evidence());
  }

  private PlanEvidence withFindings(String id, @Nullable String version, PlanEvidence evidence) {
    return evidence.releases() || evidence.drawsNothing()
        ? evidence.withFindings(planFindings.apply(id, version))
        : evidence;
  }

  private @Nullable String version(@Nullable String id) {
    var content = id == null ? null : contents.get(id);
    return content == null ? null : content.version();
  }

  public @Nullable String inspectedReason(
      CommandForm form, String id, PlanInspection.Result result, @Nullable String commandReason) {
    var evidence = withFindings(id, result.version(), PlanEvidence.inspect(result));
    return switch (form) {
      case APPLY ->
          decision(id, result.version(), evidence).withCommandReason(commandReason).reason();
      case RENDER -> evidence.renderReason(commandReason);
      default -> commandReason;
    };
  }

  /// A catalog choice can use an earlier inspection only if both describe the same manifest.
  @Override
  public PlanUse catalogUse(@Nullable String id, @Nullable String version, boolean reading) {
    var content = id == null ? null : contents.get(id);
    return id != null && content != null && version != null && version.equals(content.version())
        ? new PlanUse(id, evidence(id, content), reading)
        : new PlanUse(id, null, reading);
  }

  private PlanEvidence.Decision decision(@Nullable String id) {
    return decision(id, version(id), evidence(id));
  }

  private PlanEvidence.Decision decision(
      @Nullable String id, @Nullable String version, PlanEvidence evidence) {
    var receipt = id == null ? null : appliedBy.apply(id);
    var snapshot =
        id != null && evidence.cells() == PlanEvidence.CellState.IN_WORLD
            ? world.apply(id, version)
            : PlanHistory.World.UNKNOWN;
    return evidence.apply(
        receipt,
        snapshot,
        evidence.cells() == PlanEvidence.CellState.EMPTY && designEmpty.getAsBoolean());
  }

  /// What is worth knowing before applying a plan that can be applied, or null: that an earlier
  /// Apply stopped partway, or what a rename does to cells already in place.
  private @Nullable String contentNote(@Nullable String id, PlanEvidence evidence) {
    var stopped = id == null ? null : partway.apply(id);
    if (stopped != null) return stopped;
    return evidence.renamed() ? PlanEvents.RENAMED : null;
  }

  /// Whether the pane has a readable inspection for this ID.
  boolean readWhole(String id) {
    var content = contents.get(id);
    return content != null && content.evidence().readProblem() == null;
  }

  void snapshot(String text) {
    snapshot(text, null);
  }

  /// @param action the command the text points to and that can run now, put under it as a button:
  ///   `plan.again` when it says to create a new plan, `go.newest-plan` when it offers the
  ///   preferred plan, `language.restart` when it says the engine is stopped, or null for no button
  void snapshot(String text, @Nullable String action) {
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

  void stagingPlan(@Nullable String id) {
    stagingPlan = id;
    showStaging();
  }

  void showInspectionRecord(String id, String record) {
    if (id.equals(selectedPlan) && !record.isEmpty()) {
      inspectionRecord.setText(record.strip());
      inspectionRecord.setCaretPosition(0);
      inspectionRecord.setVisible(!inspectionRecord.getText().isEmpty());
    }
  }

  private static String describe(PlanEvidence.CellCounts counts) {
    String saved = "These facts describe the saved plan, not the world now.";
    if (counts.inPlace() == 0) return saved;
    return String.format(
        Locale.ROOT,
        "%s The world snapshot already had %,d %s as the design sets %s.",
        saved,
        counts.inPlace(),
        counts.inPlace() == 1 ? "cell" : "cells",
        counts.inPlace() == 1 ? "it" : "them");
  }

  private void updateManifestFacts(PlanInspection.Result result) {
    var manifest = result.manifest();
    facts.setVisible(manifest != null);
    if (manifest != null) {
      var values = PlanBrowser.manifestFacts(manifest);
      var fields = List.of(elements, modelId, snapshot, engine);
      for (int i = 0; i < fields.size(); i++) {
        String value = values.get(i).value();
        exactText(fields.get(i), value, value);
      }
    }
    var counts = PlanEvidence.counts(result.cells());
    details.setText(counts != null ? describe(counts) : "");
    details.setVisible(counts != null);
    disclosure.setVisible(manifest != null);
    detailsCard.setVisible(manifest != null);
    problemDetails.removeAll();
    String diagnostic =
        manifest == null ? result.reason() : counts != null ? "" : result.cells().reason();
    problemDetails.setVisible(!diagnostic.isBlank());
    if (!diagnostic.isBlank())
      problemDetails.add(ProblemDetails.disclosure("selectedPlanProblemDetails", diagnostic));
  }

  public void updateMetadata(Metadata metadata) {
    Objects.requireNonNull(metadata);
    if (selectedPlan == null) return;
    date.setText(metadata.dateLabel());
    date.setToolTipText(date.getText());
    stateLabel = metadata.appliedState().label;
    design.setText(metadata.currentDesignStatus());
    refreshHeader();
    // What the world holds can change with no new plan: an Apply, a Roll back or a fetch.
    updateActions();
    rolledBackLine.setText(metadata.rolledBack());
    rolledBackLine.getAccessibleContext().setAccessibleName(metadata.rolledBack());
    rolledBackLine.setVisible(!metadata.rolledBack().isEmpty());
    rolledBackLine.revalidate();
  }

  public @Nullable String selectedPlanId() {
    return selectedPlan;
  }

  public boolean retryReadAvailable() {
    return !closed && !receiptShowing && selectedPlan != null && evidence(selectedPlan).retryRead();
  }

  /// Binds the material count and render commands, which act only while `displayed` says a plan is
  /// on show.
  public void bind(CommandBindings commands, BooleanSupplier displayed) {
    commands.bind(
        COPY_ID,
        this::copyPlanId,
        () -> shownPlanId() == null ? "Open a plan or an applied change first." : null);
    commands.bind(
        "plan.cancel-materials",
        () -> material().cancel(),
        () ->
            displayed.getAsBoolean() && material().canCancel()
                ? null
                : "No material count is running.");
    commands.bind(
        "plan.retry-materials",
        () -> material().retry(),
        () ->
            displayed.getAsBoolean() && material().canRetry()
                ? null
                : "There is no material count to retry.");
    commands.bind(
        "plan.retry-renders",
        this::refreshRenders,
        () ->
            displayed.getAsBoolean() && renders().canRetrySavedRenders()
                ? null
                : "There are no saved renders to retry.");
    commands.bind(
        "plan.stop-render",
        () -> renders().stopRender(),
        () ->
            displayed.getAsBoolean() && renders().canStopRender()
                ? null
                : "No render can be stopped for the selected plan.");
  }

  public PlanRenders renders() {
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
    summary.setText("");
    details.setText("");
    disclosure.setExpanded(false);
    material.clear();
    renders.clear();
    updateActions();
    refreshHeader();
  }

  /// The plan on show, or the one the applied change on show came from.
  private @Nullable String shownPlanId() {
    // showReceipt sets the card before it says a receipt is showing.
    return receiptShowing ? Objects.requireNonNull(receipt).planId() : selectedPlan;
  }

  private void copyPlanId() {
    try {
      Toolkit.getDefaultToolkit()
          .getSystemClipboard()
          .setContents(new StringSelection(shownPlanId()), null);
      Objects.requireNonNull(actions).status("Plan id copied.");
    } catch (HeadlessException | IllegalStateException unavailable) {
      Objects.requireNonNull(actions).status("The clipboard is unavailable.");
    }
  }

  /// Shows the summary of the plan or applied change on show.
  public void showSummary() {
    showPlanView();
    planTabs.setSelectedIndex(0);
  }

  /// Shows what was applied to the world, and puts the keyboard in the list.
  void showHistory() {
    historyShowing = true;
    views.show(viewCards, HISTORY_VIEW);
    changes.highlight(receiptShowing ? Objects.requireNonNull(receipt).selectedId() : null);
    changes.focusList();
  }

  boolean historyShowing() {
    return historyShowing;
  }

  /// Where the pane learns which applied change the person opened from History.
  public void onChangeChosen(Consumer<String> chosen) {
    changes.onChosen(id -> {
      showSummary();
      chosen.accept(id);
    });
  }

  public void showMaterial() {
    if (receiptShowing || selectedPlan == null) return;
    showPlanView();
    planTabs.setSelectedIndex(MATERIAL_TAB);
    material.focusContent();
  }

  public MaterialPanel material() {
    return material;
  }

  public void close() {
    closed = true;
    updateActions();
    material.clear();
    renders.clear();
  }

  private void updateActions() {
    var evidence = evidence(selectedPlan);
    renders.setRetryUnavailable(
        availability(render, renderRequested, evidence.renderReason(renderReason)));
    var decision =
        decision(selectedPlan, version(selectedPlan), evidence).withCommandReason(applyReason);
    String reason = decision.reason();
    availability(apply, applyRequested, reason);
    var said = reason != null ? reason : contentNote(selectedPlan, evidence);
    applyBlock.setText(said == null ? "" : said);
    applyBlock.getAccessibleContext().setAccessibleName(said);
    // The reason is about the plan, which an applied change on show covers.
    applyBlock.setVisible(said != null && !receiptShowing);
    showRecovery(decision.recovery());
    showPlanCreation();
    showStaging();
    lead.restyle();
    // Only the selection decides this here. Whether the plan is already shown changes with the
    // preview's mode, which this pane does not follow, so the command says that when pressed.
    Buttons.block(
        showInPreview,
        actions == null || closed || receiptShowing || selectedPlan == null
            ? "Open a plan first."
            : null);
  }

  private @Nullable String recoveryAction(PlanEvidence.Recovery recovery) {
    if (actions == null || closed || receiptShowing || selectedPlan == null) return null;
    return switch (recovery) {
      case NONE -> null;
      case ROLL_BACK -> rollBackRequested == null ? null : available("server.rollback");
      case RETRY_READ -> "plan.retry-read";
      case FINDINGS -> available("view.findings") != null ? "view.findings" : createPlanAction();
      case FETCH_WORLD -> available("server.fetch-world");
      case CREATE_PLAN -> createPlanAction();
    };
  }

  private @Nullable String available(String action) {
    // Both callers have checked for the window's actions.
    return Objects.requireNonNull(actions).unavailableReason(action) == null ? action : null;
  }

  private @Nullable String createPlanAction() {
    // A second Create plan button would duplicate the one under the snapshot warning.
    return !"plan.again".equals(snapshotAction)
            && Objects.requireNonNull(actions).primaryCommand("plan.again")
        ? "plan.again"
        : null;
  }

  private void showRecovery(PlanEvidence.Recovery recovery) {
    nextAction = recoveryAction(recovery);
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
  }

  private void showPlanCreation() {
    var offered = actions != null && !closed && !actions.demo() ? snapshotAction : null;
    if (offered != null) {
      again.setText(offered.equals("plan.again") ? "Create plan…" : Actions.get(offered).name());
      again.putClientProperty("studio.actionId", offered);
    }
    // After an apply the header leads with this command, so it is not offered twice.
    boolean offerAgain = offered != null && !(leadState.movedOn() && lead.offers(offered));
    if (againRow.isVisible() != offerAgain) {
      againRow.setVisible(offerAgain);
      againRow.revalidate();
    }
    // The header keeps the step in one place as plans come and go, so the empty state has none.
    create.setVisible(actions != null && !closed && (plansListed || actions.demo()));
    create.setText(plansListed ? Actions.get(SHOW_CURRENT).name() : "Open site…");
  }

  private void showStaging() {
    stagingRow.setVisible(
        stagingPlan != null
            && stagingPlan.equals(selectedPlan)
            && version(selectedPlan) != null
            && !receiptShowing
            && !closed
            && actions != null
            && available(CommandFlow.STAGING) != null);
  }

  /// Why Apply can't open for the displayed inspection.
  @Override
  public @Nullable String applyReason(String id, @Nullable String commandReason) {
    return decision(id).withCommandReason(commandReason).reason();
  }

  /// Use the evidence already matched to this catalog choice for the same Apply decision.
  @Override
  public @Nullable String applyReason(PlanUse plan, @Nullable String commandReason) {
    var evidence = Objects.requireNonNullElse(plan.inspection(), PlanEvidence.UNREAD);
    return decision(plan.id(), version(plan.id()), evidence)
        .withCommandReason(commandReason)
        .reason();
  }

  /// Blocks `button` for why it cannot open its command now, and returns that reason.
  private @Nullable String availability(
      JButton button, @Nullable Consumer<String> callback, @Nullable String reason) {
    String unavailable =
        closed
            ? "This plan pane is closed."
            : selectedPlan == null || receiptShowing
                ? plansListed ? "Open a plan first." : "Create a plan first."
                : reason != null ? reason : callback == null ? "The command is unavailable." : null;
    Buttons.block(button, unavailable);
    if (unavailable == null) button.setToolTipText("Open command confirmation for " + selectedPlan);
    return unavailable;
  }

  private void renderDisplayedPlan() {
    if (!closed && !receiptShowing && selectedPlan != null && Buttons.acts(render))
      renderRequested.accept(selectedPlan);
  }

  private void configureAction(JButton button, Runnable callback) {
    button.addActionListener(e -> {
      if (!closed && selectedPlan != null) callback.run();
    });
  }

  private void configureAction(
      JButton button, String name, String accessibleName, Runnable callback) {
    button.setName(name);
    button.getAccessibleContext().setAccessibleName(accessibleName);
    button.addActionListener(e -> {
      if (!closed && selectedPlan != null) callback.run();
    });
  }

  /// The entire summary scrolls as one piece; the render has no fixed-height slot to letterbox it.
  /// The result of the last world command, with its one next step.
  private static final class ResultRow extends StudioPanel {
    private @Nullable WorldChangeResult shown;
    private int widthHint;

    ResultRow() {
      super(new BorderLayout());
      setOpaque(false);
      setName("selectedPlanResult");
      setVisible(false);
    }

    void show(@Nullable WorldChangeResult result, @Nullable ActionContext actions) {
      if (Objects.equals(result, shown)) return;
      shown = result;
      removeAll();
      setVisible(result != null);
      if (result != null)
        add(
            new Banner(
                result.kind(),
                result.headline(),
                "",
                result.detail(),
                null,
                step(result, actions)));
      revalidate();
      repaint();
    }

    private JComponent[] step(WorldChangeResult shown, @Nullable ActionContext actions) {
      if (shown.action() == null || actions == null) return new JComponent[0];
      var id = shown.action();
      // A result with an action has its label.
      var button =
          Buttons.secondary(Objects.requireNonNull(shown.actionLabel()), Buttons.Height.COMPACT);
      button.setName("selectedPlanResultStep");
      button.putClientProperty("studio.actionId", id);
      button.addActionListener(event -> MenuBars.dispatch(actions, id));
      return new JComponent[] {button};
    }

    void setWidthHint(int width) {
      widthHint = width;
    }

    @Override
    public Dimension getPreferredSize() {
      return widthHint > 0 && getComponentCount() > 0
          ? ((Banner) getComponent(0)).preferredSizeForWidth(widthHint)
          : super.getPreferredSize();
    }
  }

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
      // Text inside a card wraps at the card's text edge, not the viewport's.
      int inCard = InspectorGroup.contentWidth(width);
      figures.setWidthHint(inCard);
      summary.setWidthHint(inCard);
      rolledBackLine.setWidthHint(inCard);
      snapshotLine.setWidthHint(width);
      inspectionRecord.setWidthHint(inCard);
      details.setWidthHint(inCard);
      design.setWidthHint(inCard);
      resultRow.setWidthHint(width);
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
