package org.assemblyengine.studio.workspace.plan;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.HeadlessException;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import javax.accessibility.AccessibleContext;
import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.ToolTipManager;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.forms.InspectorGroup;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.PlanEvidence.CellState;
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.assemblyengine.studio.workspace.command.PlanHistory.World;
import org.assemblyengine.studio.workspace.command.PlanOutOfDate;

/** Selection belongs to the Plan tab; refreshing the catalog must not navigate the preview. */
public final class PlanList extends StudioPanel {
  /// The row of a plan whose design is already in the world, short enough for a narrow pane.
  static final String IN_WORLD = "Already in place";

  record Row(
      String id,
      Instant modified,
      Instant time,
      String date,
      boolean receipt,
      String kind,
      String server,
      boolean applied,
      boolean unblocked,
      String version) {
    String description() {
      return (receipt ? "Receipt " : "Plan ")
          + id
          + (kind.isEmpty() ? "" : ", " + PlanHistory.kindName(kind))
          + ", "
          + date;
    }

    /// What follows a receipt's id in its row: its kind, then the server. The kind comes first so a
    /// narrow row cuts the server short.
    String receiptDetail() {
      String name = PlanHistory.kindName(kind);
      return name.isEmpty() || server.isEmpty() ? name + server : name + " · " + server;
    }
  }

  /// What a tooltip says of the kind as the receipt file records it, or null when it records none.
  static String kindRecorded(String kind) {
    return kind.isBlank() ? null : "Kind in the receipt: " + kind;
  }

  static final String ROLLED_BACK = "Rolled back";

  /// The row of a plan whose Apply was rolled back, that is not out of date and that Apply would
  /// open for now: the same plan id comes back when Create plan is run again on the same design and
  /// world snapshot, and it can be applied again. "Rolled back" alone read as a plan that was
  /// finished with.
  static final String ROLLED_BACK_AGAIN = "Rolled back, can reapply";

  /// The same, short enough for a narrow pane. The Roll back receipt's own row sits under it.
  static final String CAN_REAPPLY = "Can reapply";

  /// What the sentence of a rolled back plan that is not out of date ends with.
  static final String APPLY_AGAIN = "It can be applied again.";

  /// The row of a plan whose design was in the world snapshot it was made from, when an Apply or a
  /// Roll back has changed the world since that snapshot was fetched.
  static final String WORLD_CHANGED = "World changed";

  /// Says which receipt rolled the plan back and when, as a sentence.
  static String rolledBack(SiteArtifacts.Receipt rollback, Map<String, ArtifactDate> dates) {
    var when = ArtifactDate.label(dates, rollback.id(), rollback.modified());
    return ROLLED_BACK
        + " by receipt "
        + CommandDefaults.shortId(rollback.id())
        + ", "
        + Character.toLowerCase(when.charAt(0))
        + when.substring(1)
        + ".";
  }

  /// The same, followed by [#APPLY_AGAIN] when the plan can be applied again now: it is not out of
  /// date and Apply would open for it.
  static String rolledBack(
      SiteArtifacts.Receipt rollback, Map<String, ArtifactDate> dates, boolean applicable) {
    return rolledBack(rollback, dates) + (applicable ? " " + APPLY_AGAIN : "");
  }

  private record CellEvidence(Instant modified, String version, CellState state) {}

  /// The row may still be on display when a catalog publishes a same-ID replacement.
  private record Comparison(Instant modified, String version, PlanOutOfDate issue) {
    boolean describes(Row row) {
      return Objects.equals(modified, row.modified()) && Objects.equals(version, row.version());
    }
  }

  private final Map<String, CellEvidence> inspected = new HashMap<>();

  private final DefaultListModel<Row> model = new DefaultListModel<>();
  private final JList<Row> list =
      new JList<>(model) {
        @Override
        public boolean getScrollableTracksViewportWidth() {
          // Rows give priority to the date and ID over secondary details.
          return true;
        }

        @Override
        public String getToolTipText(MouseEvent event) {
          int index = locationToIndex(event.getPoint());
          if (index < 0 || !getCellBounds(index, index).contains(event.getPoint())) return null;
          var row = model.get(index);
          if (!row.receipt()) return planDescription(row);
          String recorded = kindRecorded(row.kind());
          return row.description() + (recorded == null ? "" : ". " + recorded);
        }
      };
  private java.util.function.Function<String, World> world = id -> World.UNKNOWN;
  private java.util.function.Predicate<String> applicable = id -> false;
  private Consumer<String> selectPlan;
  private Consumer<String> selectReceipt;
  private Consumer<Boolean> listsPlans = ignored -> {};
  private boolean refreshing;
  private ActionContext actions;
  static final String COPY_ID = "plan.copy-id";
  private SiteArtifacts.Snapshot shown;
  static final String OUT_OF_DATE = PlanOutOfDate.OUT_OF_DATE;

  // A comparison with no issue is itself evidence. Demo rows have no comparison to look up.
  private Map<String, Comparison> comparisons = Map.of();
  private PlanFreshness freshness;
  private boolean dirty;
  static final String APPLIED = "Applied";

  // The word each status chip shortens to in a pane too narrow for it whole, in place of a chip
  // cut short such as "Design match n…". The tooltip and the accessible name keep the whole words.
  private static final Map<String, String> SHORT =
      Map.of(
          "Plan needs attention",
          "Blocked",
          PlanOutOfDate.DESIGN_UNCHECKED,
          "Not checked",
          PlanOutOfDate.CHECKING_DESIGN,
          "Checking",
          "Has block changes",
          "Changes",
          "No block changes",
          "No changes",
          "Plan cells unavailable",
          "No cell data",
          "Cells not read",
          "Not read",
          IN_WORLD,
          "In place",
          ROLLED_BACK_AGAIN,
          CAN_REAPPLY);
  private Map<String, ArtifactDate> shownDates = Map.of();
  private final Map<String, SiteArtifacts.Receipt> rollbacks = new HashMap<>();

  private final InspectorGroup card;

  PlanList() {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setOpaque(false);
    int pad = StudioTheme.px("space-8");
    setBorder(Ui.pad(pad, pad, 0, pad));
    var heading = Ui.title("Plans");
    // The list fills the card, so its rows sit on the card's fill rather than the pane's.
    StudioTheme.bg(list, "inspector-group");
    ToolTipManager.sharedInstance().registerComponent(list);
    list.setName("planRecords");
    list.getAccessibleContext().setAccessibleName("Plans and receipts");
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setFixedCellHeight(StudioTheme.px("row-height"));
    list.setCellRenderer(this::render);
    list.addListSelectionListener(event -> {
      var row = list.getSelectedValue();
      list.getAccessibleContext().setAccessibleDescription(row == null ? null : row.description());
      if (!refreshing && !event.getValueIsAdjusting() && row != null) {
        var callback = row.receipt() ? selectReceipt : selectPlan;
        if (callback != null) callback.accept(row.id());
      }
    });
    installRowMenu();
    var scroll =
        new JScrollPane(
            list, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setBorder(null);
    StudioTheme.bg(scroll.getViewport(), "inspector-group");
    // Rows pad themselves and paint their selection across the card, so the list is held flush.
    scroll.putClientProperty(InspectorGroup.FLUSH, Boolean.TRUE);
    card = new InspectorGroup(heading, scroll);
    add(card);
    setVisible(false);
  }

  @Override
  public Dimension getPreferredSize() {
    var size = super.getPreferredSize();
    var parent = getParent();
    if (parent != null && parent.getHeight() > 0) {
      int headingAndOneRow =
          getInsets().top
              + getInsets().bottom
              + StudioTheme.px("header-height")
              + StudioTheme.px("row-height");
      // The third is the list's own share, so the card's padding comes on top of it rather than
      // out of the rows.
      var edge = card.getInsets();
      int chrome = edge.top + edge.bottom + ((BorderLayout) card.getLayout()).getVgap();
      size.height =
          Math.min(size.height, chrome + Math.max(headingAndOneRow, parent.getHeight() / 3));
    }
    return size;
  }

  /// Where the list learns whether the world still holds a plan whose cells were all in place.
  void world(java.util.function.Function<String, World> world) {
    this.world = Objects.requireNonNull(world);
    list.repaint();
  }

  /// Resolve comparisons on publication so measurement, paint, hover and accessibility only look up
  /// a result. Selection and cell reads cannot change what was learned about the design.
  void showFreshness(PlanFreshness next, boolean dirty) {
    if (next.equals(freshness) && this.dirty == dirty) return;
    freshness = next;
    this.dirty = dirty;
    var updated = new HashMap<String, Comparison>();
    if (next.facts().newestPlan() != null)
      for (var plan : next.catalog().plans())
        updated.put(
            plan.id(),
            new Comparison(plan.modified(), version(plan), next.compareSavedPlan(plan, dirty)));
    if (updated.equals(comparisons)) return;
    comparisons = Map.copyOf(updated);
    rowsChanged();
  }

  /// Where the list learns whether Apply would open for a plan now, by the rule the Plan pane's
  /// Apply and the toolbar's follow. A rolled back plan says it can be applied again only then: it
  /// said so beside a disabled Apply while Studio was still looking for the engine.
  public void applicable(java.util.function.Predicate<String> applicable) {
    this.applicable = Objects.requireNonNull(applicable);
    list.repaint();
  }

  /// Lets the row menu check and run the window's commands.
  void attachActions(ActionContext window) {
    actions = Objects.requireNonNull(window);
  }

  /// The plan of the selected row: the plan itself, or the plan a receipt applied or rolled back.
  /// Null when nothing is selected or the receipt names no plan.
  String selectedPlanId() {
    var row = list.getSelectedValue();
    if (row == null) return null;
    if (!row.receipt()) return row.id();
    if (shown == null) return null;
    return shown.receipts().stream()
        .filter(receipt -> receipt.id().equals(row.id()))
        .map(SiteArtifacts.Receipt::planId)
        .filter(id -> id != null && !id.isBlank())
        .findFirst()
        .orElse(null);
  }

  /// Copies the selected row's plan id.
  void copySelectedPlanId() {
    var id = selectedPlanId();
    if (id == null || actions == null) return;
    try {
      Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(id), null);
      actions.status("Plan id copied.");
    } catch (HeadlessException | IllegalStateException unavailable) {
      actions.status("The clipboard is unavailable.");
    }
  }

  /// The menu of `row`. Selecting a row opens its plan or receipt, so the window's commands act on
  /// the row. Apply and Roll back stay in the pane, where their confirmation starts.
  JPopupMenu menuFor(Row row) {
    if (actions == null || row == null) return null;
    var groups =
        row.receipt()
            ? List.of(List.of("server.check"), List.of(COPY_ID))
            : List.of(
                List.of("plan.show-in-preview"),
                List.of("plan.compare", "plan.render"),
                List.of(COPY_ID));
    return ContextMenus.build("Actions for " + row.description(), actions, list, groups);
  }

  /// The menu of the selected row, as a right click or Shift+F10 opens it, or null when no row is
  /// selected.
  public JPopupMenu menuForSelected() {
    return menuFor(list.getSelectedValue());
  }

  private void showMenu(int index, int x, int y) {
    if (index < 0 || index >= model.size()) return;
    list.requestFocusInWindow();
    if (list.getSelectedIndex() != index) list.setSelectedIndex(index);
    var menu = menuForSelected();
    if (menu != null) menu.show(list, x, y);
  }

  private void installRowMenu() {
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent event) {
            menuAt(event);
          }

          @Override
          public void mouseReleased(MouseEvent event) {
            menuAt(event);
          }

          private void menuAt(MouseEvent event) {
            if (!event.isPopupTrigger()) return;
            int index = list.locationToIndex(event.getPoint());
            var bounds = index < 0 ? null : list.getCellBounds(index, index);
            if (bounds != null && bounds.contains(event.getPoint()))
              showMenu(index, event.getX(), event.getY());
          }
        });
    ContextMenus.installKeys(
        list,
        () -> {
          int index = list.getSelectedIndex();
          return index < 0 ? null : list.getCellBounds(index, index);
        },
        (x, y) -> showMenu(list.getSelectedIndex(), x, y));
  }

  public void onSelection(Consumer<String> plan, Consumer<String> receipt) {
    selectPlan = plan;
    selectReceipt = receipt;
  }

  /// Tells `listener` whether the list shows at least one plan, each time the rows are replaced.
  void onListed(Consumer<Boolean> listener) {
    listsPlans = listener;
    listener.accept(shown != null && !shown.plans().isEmpty());
  }

  public void showRecords(
      SiteArtifacts.Snapshot catalog, Map<String, ArtifactDate> dates, String selected) {
    if (catalog.equals(shown) && dates.equals(shownDates)) return;
    replaceRows(catalog, dates, selected);
    listsPlans.accept(!catalog.plans().isEmpty());
  }

  private void replaceRows(
      SiteArtifacts.Snapshot catalog, Map<String, ArtifactDate> dates, String selected) {
    shownDates = dates;
    shown = catalog;
    refreshing = true;
    try {
      model.clear();
      rollbacks.clear();
      for (var plan : catalog.plans()) {
        var rollback = PlanHistory.rollbackOf(catalog, plan.id());
        if (rollback != null) rollbacks.put(plan.id(), rollback);
      }
      var nested = new HashMap<String, List<SiteArtifacts.Receipt>>();
      for (var receipt : catalog.receipts())
        nested.computeIfAbsent(receipt.planId(), ignored -> new ArrayList<>()).add(receipt);
      var plans = catalog.plans();
      if (!dates.isEmpty())
        plans =
            plans.stream()
                .sorted(
                    java.util.Comparator.comparing(
                            (SiteArtifacts.Plan p) -> {
                              var known = dates.get(p.id());
                              return known == null ? p.modified() : known.time();
                            })
                        .reversed())
                .toList();
      for (var plan : plans) {
        model.addElement(
            new Row(
                plan.id(),
                plan.modified(),
                time(dates, plan.id(), plan.modified()),
                ArtifactDate.label(dates, plan.id(), plan.modified()),
                false,
                "",
                "",
                plan.applied(),
                plan.clearOfBlockingFindings(),
                version(plan)));
        var children = nested.remove(plan.id());
        if (children != null) children.forEach(this::receipt);
      }
      // A missing plan must not hide the receipt that helps recover the world.
      for (var receipt : catalog.receipts())
        if (nested.containsKey(receipt.planId())) receipt(receipt);
      list.setVisibleRowCount(Math.min(5, Math.max(1, model.size())));
      setVisible(!model.isEmpty());
      highlight(selected);
    } finally {
      refreshing = false;
    }
    revalidate();
  }

  private void receipt(SiteArtifacts.Receipt r) {
    model.addElement(
        new Row(
            r.id(),
            r.modified(),
            time(shownDates, r.id(), r.modified()),
            ArtifactDate.label(shownDates, r.id(), r.modified()),
            true,
            r.kind(),
            r.server(),
            false,
            true,
            null));
  }

  private static Instant time(Map<String, ArtifactDate> dates, String id, Instant modified) {
    var date = dates.get(id);
    return date == null ? modified : date.time();
  }

  private static String version(SiteArtifacts.Plan plan) {
    return plan.designInputs() == null ? null : plan.designInputs().manifestFingerprint();
  }

  void recordCells(String id, CellState state, Instant modified, String version) {
    if (modified == null) {
      for (int i = 0; i < model.size(); i++) {
        var row = model.get(i);
        if (!row.receipt() && row.id().equals(id)) {
          modified = row.modified();
          break;
        }
      }
    }
    if (modified != null) {
      var evidence = new CellEvidence(modified, version, state);
      if (!evidence.equals(inspected.put(id, evidence))) rowsChanged();
    }
  }

  /// A plan's status as its tooltip and its accessible name give it: the chip's words, or the
  /// sentence a short chip stands for.
  private String planDescription(Row row) {
    var comparison = comparison(row);
    var issue = comparison == null ? null : comparison.issue();
    return row.description() + statusInFull(row, planStatus(row, issue, comparison != null), issue);
  }

  private String statusInFull(Row row, String status, PlanOutOfDate issue) {
    var rollback = rollbacks.get(row.id());
    if (issue != null && !row.applied())
      return (status.equals(OUT_OF_DATE) || status.equals(PlanOutOfDate.DESIGN.row())
              ? ", " + status + ". "
              : ". ")
          + issue.sentence()
          + (rollback == null ? "" : " " + rolledBack(rollback, shownDates));
    if (status.equals(ROLLED_BACK_AGAIN)) return ". " + rolledBack(rollback, shownDates, true);
    if (status.equals(ROLLED_BACK)) return ". " + rolledBack(rollback, shownDates);
    if (status.equals(WORLD_CHANGED))
      return ", " + WORLD_CHANGED + ". " + world.apply(row.id()).changed();
    if (status.equals(OUT_OF_DATE))
      return ", "
          + OUT_OF_DATE
          + ". "
          + "This plan was made from another world snapshot than the site uses now.";
    return ", " + status;
  }

  private Comparison comparison(Row row) {
    var comparison = comparisons.get(row.id());
    return comparison != null && comparison.describes(row) ? comparison : null;
  }

  /// Recorded actions and stale inputs take precedence over the plan's cell evidence.
  private String planStatus(Row row, PlanOutOfDate issue, boolean compared) {
    if (row.applied()) return CommandDefaults.APPLY_RECORDED;
    if (issue != null) return issue.row();
    if (rollbacks.containsKey(row.id()))
      return applicable.test(row.id()) && row.unblocked() ? ROLLED_BACK_AGAIN : ROLLED_BACK;
    if (!row.unblocked()) return "Plan needs attention";
    return cellStatus(row, compared);
  }

  /// A replacement can preserve the manifest date while changing the files it names.
  private String cellStatus(Row row, boolean compared) {
    var evidence = inspected.get(row.id());
    boolean known =
        evidence != null
            && evidence.modified().equals(row.modified())
            && Objects.equals(evidence.version(), row.version());
    if (known && evidence.state() == CellState.EMPTY) return "No cells";
    if (known && evidence.state() == CellState.IN_WORLD) return snapshotStatus(row.id());
    if (!compared) return PlanOutOfDate.DESIGN_UNCHECKED;
    if (!known) return "Cells not read";
    return switch (evidence.state()) {
      case NO_BLOCK_CHANGES -> "No block changes";
      case UNKNOWN -> "Plan cells unavailable";
      case CHANGES -> "Has block changes";
      case EMPTY, IN_WORLD -> throw new AssertionError("Plan without cells handled above");
    };
  }

  /// An empty plan only confirms cells are in place while its snapshot still applies.
  private String snapshotStatus(String id) {
    return switch (world.apply(id).kind()) {
      case CURRENT -> IN_WORLD;
      case CHANGED -> WORLD_CHANGED;
      case OTHER_SNAPSHOT -> OUT_OF_DATE;
      case UNKNOWN, NO_SNAPSHOT -> "No cells";
    };
  }

  /// Repaints the rows' words, which follow what the world holds as well as what the list holds.
  public void refreshStatus() {
    list.repaint();
  }

  private void rowsChanged() {
    refreshStatus();
    list.getAccessibleContext()
        .firePropertyChange(AccessibleContext.ACCESSIBLE_VISIBLE_DATA_PROPERTY, null, null);
  }

  void highlight(String id) {
    boolean previous = refreshing;
    refreshing = true;
    try {
      for (int i = 0; i < model.size(); i++)
        if (model.get(i).id().equals(id)) {
          list.setSelectedIndex(i);
          list.ensureIndexIsVisible(i);
          return;
        }
      list.clearSelection();
    } finally {
      refreshing = previous;
    }
  }

  private Component render(
      JList<? extends Row> owner, Row row, int index, boolean selected, boolean focus) {
    var gap = StudioTheme.px("space-4");
    var cell =
        new StudioPanel(new BorderLayout(gap, 0)) {
          @Override
          protected void paintComponent(java.awt.Graphics g) {
            super.paintComponent(g);
            if (selected)
              ListRows.paintSelection(g, getWidth(), getHeight(), focus || owner.hasFocus());
          }

          @Override
          protected void paintChildren(java.awt.Graphics g) {
            doLayout();
            var trailing = ((BorderLayout) getLayout()).getLayoutComponent(BorderLayout.EAST);
            int height = trailing.getPreferredSize().height;
            trailing.setBounds(
                trailing.getX(), (getHeight() - height) / 2, trailing.getWidth(), height);
            super.paintChildren(g);
          }
        };
    cell.setOpaque(false);
    cell.setBorder(
        Ui.pad(
            0,
            StudioTheme.px(row.receipt() ? "space-24" : "space-4"),
            0,
            StudioTheme.px("space-4")));
    boolean hasDate = row.time() != null && !row.time().equals(Instant.EPOCH);
    var date = Ui.small(hasDate ? Dates.format(row.time()) : row.date(), "text-primary");
    var id = Ui.small(CommandDefaults.shortId(row.id()), "text-primary");
    id.setFont(StudioTheme.font("code-small"));
    cell.add(date, BorderLayout.WEST);
    cell.add(id, BorderLayout.CENTER);
    var comparison = row.receipt() ? null : comparison(row);
    var issue = comparison == null ? null : comparison.issue();
    var status = row.receipt() ? row.receiptDetail() : planStatus(row, issue, comparison != null);
    JLabel detail =
        row.receipt() ? Ui.small(status, "text-secondary") : new Chip(status, Chip.Kind.PLAIN);
    cell.add(detail, BorderLayout.EAST);
    fitRow(cell, owner.getWidth(), row, date, detail, hasDate, issue);
    cell.getAccessibleContext()
        .setAccessibleName(
            row.description()
                + (row.receipt() ? ", " + row.server() : statusInFull(row, status, issue)));
    return cell;
  }

  /// Shortens the date and plan marker before clipping the label, keeping the full accessible text.
  private void fitRow(
      StudioPanel cell,
      int width,
      Row row,
      JLabel date,
      JLabel detail,
      boolean hasDate,
      PlanOutOfDate issue) {
    if (width <= 0) return;
    if (hasDate && cell.getPreferredSize().width > width) date.setText(Dates.day(row.time()));
    if (!row.receipt()) shortenPlanMarker(cell, width, issue, detail);
    int overflow = cell.getPreferredSize().width - width;
    if (overflow > 0) {
      var size = detail.getPreferredSize();
      detail.setPreferredSize(new Dimension(Math.max(0, size.width - overflow), size.height));
    }
  }

  /// Prefer a shorter accurate marker when the full explanation will only fit in the tooltip.
  private void shortenPlanMarker(StudioPanel cell, int width, PlanOutOfDate issue, JLabel detail) {
    if (issue != null
        && detail.getText().equals(issue.row())
        && !issue.design()
        && cell.getPreferredSize().width > width) detail.setText(OUT_OF_DATE);
    if (detail.getText().equals(CommandDefaults.APPLY_RECORDED)
        && cell.getPreferredSize().width > width) detail.setText(APPLIED);
    var shortMarker = SHORT.get(detail.getText());
    if (shortMarker != null && cell.getPreferredSize().width > width) detail.setText(shortMarker);
  }
}
