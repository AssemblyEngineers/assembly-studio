package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.ToolTipManager;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/** Selection belongs to the Plan tab; refreshing the catalog must not navigate the preview. */
final class PlanList extends StudioPanel {
  /// The row of a plan whose design is already in the world, short enough for a narrow pane.
  static final String IN_WORLD = "In the world";

  enum CellState {
    EMPTY,
    /// A plan with no cells of a design that has elements and leaves none: every cell the design
    /// sets already holds its block in the world snapshot.
    IN_WORLD,
    NO_BLOCK_CHANGES,
    UNKNOWN,
    CHANGES
  }

  record Row(
      String id,
      Instant modified,
      Instant time,
      String date,
      boolean receipt,
      String kind,
      String server,
      boolean applied,
      boolean unblocked) {
    String description() {
      return (receipt ? "Receipt " : "Plan ")
          + id
          + (kind.isEmpty() ? "" : ", " + kindName(kind))
          + ", "
          + date;
    }

    /// What follows a receipt's id in its row: its kind, then the server. The kind comes first so a
    /// narrow row cuts the server short.
    String receiptDetail() {
      String name = kindName(kind);
      return name.isEmpty() || server.isEmpty() ? name + server : name + " · " + server;
    }
  }

  /// A receipt's kind in the name its command has in Studio. A kind Studio has no name for is shown
  /// as the engine wrote it.
  static String kindName(String kind) {
    return switch (kind) {
      case "apply" -> "Apply";
      case "rollback" -> "Roll back";
      default -> kind;
    };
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

  /// Why a plan is out of date, as its row says it: a few words and the sentence they stand for.
  ///
  /// @param row the row's words, such as "Older snapshot" or "Out of date"
  /// @param sentence the same in full, as the render and the summary give it
  record Late(String row, String sentence) {}

  /// The row of a plan whose design was in the world snapshot it was made from, when an Apply or a
  /// Roll back has changed the world since that snapshot was fetched.
  static final String WORLD_CHANGED = "World changed";

  /// What is known of whether the world still holds a plan whose cells were all in place in the
  /// world snapshot it was made from. Each part comes from files that stay as they are, so the same
  /// site says the same after a restart: the snapshot the plan was made from, the one the site
  /// uses, the tick in that snapshot and the tick by which each receipt's run finished.
  ///
  /// @param receipt for [Kind#CHANGED], the receipt whose run changed the world after the snapshot
  record World(Kind kind, SiteArtifacts.Receipt receipt) {
    enum Kind {
      /// The site uses the snapshot, and no run has written to the world since it was fetched.
      CURRENT,
      /// The site uses another world snapshot than the one the plan was made from.
      OTHER_SNAPSHOT,
      /// An Apply or a Roll back wrote to the world after the snapshot was fetched.
      CHANGED,
      /// Studio can't tell, as when the snapshot's file is gone.
      UNKNOWN,
      /// The site uses no world snapshot, as when the saved one was refused and none is chosen.
      NO_SNAPSHOT
    }

    static final World UNKNOWN = new World(Kind.UNKNOWN, null);

    static final World NO_SNAPSHOT = new World(Kind.NO_SNAPSHOT, null);

    /// A refused selection leaves no chosen snapshot for the Inspector to assess.
    static final String NO_SNAPSHOT_CHOSEN =
        "No world snapshot is chosen, so Studio can't tell whether these cells are in place.";

    /// What the Inspector says, for [Kind#UNKNOWN], in place of the engine's word that an element's
    /// cells are already in place, as the Plan pane withholds "in world" then.
    static final String UNREAD_SNAPSHOT =
        "Studio can't read when the site's world snapshot was fetched, so it can't tell whether"
            + " these cells are in place now.";

    /// @param made what the plan was made from
    /// @param used what the site uses now
    /// @param snapshot the tick and dimension of the snapshot the plan was made from, or null when
    ///   they aren't known
    /// @param server the server Studio fetches the world from, or null when it names none
    static World of(
        SiteArtifacts.Snapshot catalog,
        CommandFlow.Inputs made,
        CommandFlow.Inputs used,
        SiteArtifacts.SnapshotFacts snapshot,
        String server) {
      if (made.snapshot() == null) return UNKNOWN;
      if (made.otherSnapshot(used)) return new World(Kind.OTHER_SNAPSHOT, null);
      if (snapshot == null) return UNKNOWN;
      long tick = snapshot.tick();
      SiteArtifacts.Receipt latest = null;
      for (var receipt : catalog.receipts())
        if (receipt.changedTick() != null
            && sameWorld(catalog, receipt, snapshot.dimension(), server)
            && receipt.changedTick() > tick
            && (latest == null || receipt.changedTick() > latest.changedTick())) latest = receipt;
      return latest == null ? new World(Kind.CURRENT, null) : new World(Kind.CHANGED, latest);
    }

    /// Whether the receipt's run wrote to the world the snapshot was read from: the same server and
    /// dimension. Ticks of other servers or dimensions can't be compared. What isn't known is
    /// counted, since a run wrongly counted only asks for a fetch, while one wrongly left out lets
    /// the plan say the world holds what it may not.
    ///
    /// @param server the server Studio fetches the world from, or null when it names none
    private static boolean sameWorld(
        SiteArtifacts.Snapshot catalog,
        SiteArtifacts.Receipt receipt,
        String dimension,
        String server) {
      if (server != null && !receipt.server().isEmpty() && !receipt.server().equals(server))
        return false;
      // A receipt names its dimension only when it records no run; a run's is its plan's.
      var written = receipt.dimension();
      if (written == null)
        for (var plan : catalog.plans())
          if (plan.id().equals(receipt.planId())) written = plan.dimension();
      return written == null || dimension == null || written.equals(dimension);
    }

    /// Why the plan can no longer say its design is in the world, for [Kind#CHANGED].
    String changed() {
      var name = kindName(receipt.kind()) + " " + CommandDefaults.shortId(receipt.id());
      return (receipt.changedTick() == Long.MAX_VALUE
              ? name + " hasn't finished, so the world may have changed"
              : name + " changed the world")
          + " after this plan's world snapshot was fetched. Fetch the world again to see what it"
          + " holds now.";
    }

    /// What the Inspector says, for [Kind#CHANGED], in place of the engine's word that an element's
    /// cells are already in place: that word was read from the site's world snapshot, which is
    /// older than the run.
    String olderSnapshot() {
      var name = kindName(receipt.kind()) + " " + CommandDefaults.shortId(receipt.id());
      return receipt.changedTick() == Long.MAX_VALUE
          ? name
              + " hasn't finished, so the world snapshot may be older than what it wrote. Studio"
              + " can't tell whether these cells are in place now."
          : "The world snapshot is older than "
              + name
              + ", so Studio can't tell whether these cells are in place now.";
    }
  }

  /// The id of the receipt of the Apply that holds a plan in the world on the server the catalog
  /// was read for, or null. It is the rule that makes [SiteArtifacts.Plan#applied] true, so the
  /// Plan pane and the toolbar, which reads that, agree.
  static String applyOf(SiteArtifacts.Snapshot catalog, String plan) {
    for (var saved : catalog.plans())
      if (saved.id().equals(plan))
        return SiteArtifacts.holdingApply(
            catalog.receipts(), plan, saved.stages(), catalog.server());
    return null;
  }

  /// What to know before applying a staged plan an earlier Apply stopped partway through on the
  /// server the catalog was read for, or null. Apply sends the stages that are not applied.
  static String stoppedPartway(SiteArtifacts.Snapshot catalog, String plan) {
    for (var saved : catalog.plans()) {
      if (!saved.id().equals(plan) || saved.applied() || saved.stages() == null) continue;
      int stages = saved.stages();
      int applied = SiteArtifacts.stagesApplied(catalog.receipts(), plan, stages, catalog.server());
      if (applied == 0 || stages == 0) return null;
      return "An earlier Apply stopped partway: "
          + applied
          + " of "
          + stages
          + " stages are applied"
          + (catalog.server() == null ? "" : " on " + catalog.server())
          + ". Apply sends the rest.";
    }
    return null;
  }

  /// The newest finished roll back of a plan that no finished Apply holds now, or null. Without it
  /// a plan whose Apply was undone would read as one never applied, and say nothing of the undo.
  static SiteArtifacts.Receipt rollbackOf(SiteArtifacts.Snapshot catalog, String plan) {
    for (var saved : catalog.plans()) if (saved.id().equals(plan) && saved.applied()) return null;
    SiteArtifacts.Receipt newest = null;
    for (var receipt : catalog.receipts())
      if (receipt.planId().equals(plan)
          && (catalog.server() == null || catalog.server().equals(receipt.server()))
          && receipt.kind().equals("rollback")
          && receipt.state().equals("done")
          && (newest == null || receipt.id().compareTo(newest.id()) > 0)) newest = receipt;
    return newest;
  }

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

  private record CellEvidence(Instant modified, CellState state) {}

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
          if (!row.receipt()) return row.description() + statusInFull(row);
          String recorded = kindRecorded(row.kind());
          return row.description() + (recorded == null ? "" : ". " + recorded);
        }
      };
  private java.util.function.Function<String, World> world = id -> World.UNKNOWN;
  private java.util.function.Function<String, Late> outOfDate = id -> null;
  private java.util.function.Predicate<String> applicable = id -> false;
  private Consumer<String> selectPlan;
  private Consumer<String> selectReceipt;
  private boolean refreshing;
  private SiteArtifacts.Snapshot shown;
  private String shownCurrent;
  private String otherInputsPlan;
  private String otherInputsStatus = "";
  private String otherInputsSentence = "";
  static final String OUT_OF_DATE = "Out of date";
  static final String APPLIED = "Applied";

  // The word each status chip shortens to in a pane too narrow for it whole, in place of a chip
  // cut short such as "Design match n…". The tooltip and the accessible name keep the whole words.
  private static final Map<String, String> SHORT =
      Map.of(
          "Plan needs attention",
          "Blocked",
          "Design match not checked",
          "Not checked",
          "Has block changes",
          "Changes",
          "No block changes",
          "No changes",
          "Plan cells unavailable",
          "No cell data",
          "Cells not read",
          "Not read",
          ROLLED_BACK_AGAIN,
          CAN_REAPPLY);
  private Map<String, ArtifactDate> shownDates = Map.of();
  private final Map<String, SiteArtifacts.Receipt> rollbacks = new HashMap<>();

  PlanList() {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setOpaque(false);
    int pad = StudioTheme.px("space-8");
    setBorder(Ui.pad(pad, pad, 0, pad));
    var heading = Ui.title("Plans");
    heading.setBorder(Ui.pad(0, StudioTheme.px("space-4"), 0, 0));
    add(heading, BorderLayout.NORTH);
    StudioTheme.bg(list, "surface-panel");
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
    var scroll =
        new JScrollPane(
            list, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setBorder(null);
    add(scroll);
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
      size.height = Math.min(size.height, Math.max(headingAndOneRow, parent.getHeight() / 3));
    }
    return size;
  }

  /// Where the list learns whether the world still holds a plan whose cells were all in place.
  void world(java.util.function.Function<String, World> world) {
    this.world = java.util.Objects.requireNonNull(world);
    list.repaint();
  }

  /// Where the list learns why each plan is out of date, or null when it is not: the same rule the
  /// summary and the render follow ([PlanOutOfDate]). It takes priority over every other word of a
  /// plan not applied, as a plan rolled back and made again said "Rolled back" after an edit.
  void outOfDate(java.util.function.Function<String, Late> outOfDate) {
    this.outOfDate = java.util.Objects.requireNonNull(outOfDate);
    list.repaint();
  }

  /// Where the list learns whether Apply would open for a plan now, by the rule the Plan pane's
  /// Apply and the toolbar's follow. A rolled back plan says it can be applied again only then: it
  /// said so beside a disabled Apply while Studio was still looking for the engine.
  void applicable(java.util.function.Predicate<String> applicable) {
    this.applicable = java.util.Objects.requireNonNull(applicable);
    list.repaint();
  }

  void onSelection(Consumer<String> plan, Consumer<String> receipt) {
    selectPlan = plan;
    selectReceipt = receipt;
  }

  void showRecords(
      SiteArtifacts.Snapshot catalog,
      Map<String, ArtifactDate> dates,
      String current,
      String selected) {
    if (shown == catalog && dates == shownDates && java.util.Objects.equals(current, shownCurrent))
      return;
    shownDates = dates;
    shown = catalog;
    shownCurrent = current;
    refreshing = true;
    try {
      model.clear();
      rollbacks.clear();
      for (var plan : catalog.plans()) {
        var rollback = rollbackOf(catalog, plan.id());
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
                plan.clearOfBlockingFindings()));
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
            true));
  }

  private static Instant time(Map<String, ArtifactDate> dates, String id, Instant modified) {
    var date = dates.get(id);
    return date == null ? modified : date.time();
  }

  void recordCells(String id, CellState state, Instant modified) {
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
      inspected.put(id, new CellEvidence(modified, state));
      list.repaint();
    }
  }

  /// Names the plan whose design still matches but whose world snapshot or block list is not the
  /// one the site uses, with the words its row shows for that. Without them the row would say only
  /// that the design match is not checked, which is not what is wrong with the plan.
  ///
  /// @param id the plan, or null when no plan is in that state
  /// @param status what its row says, such as "Older snapshot", short enough for a narrow pane
  /// @param sentence the same in full, for the row's tooltip and its accessible name
  void otherInputs(String id, String status, String sentence) {
    if (java.util.Objects.equals(id, otherInputsPlan)
        && status.equals(otherInputsStatus)
        && sentence.equals(otherInputsSentence)) return;
    otherInputsPlan = id;
    otherInputsStatus = status;
    otherInputsSentence = sentence;
    list.repaint();
  }

  /// A plan's status as its tooltip and its accessible name give it: the chip's words, or the
  /// sentence a short chip stands for.
  private String statusInFull(Row row) {
    String status = planStatus(row);
    var rollback = rollbacks.get(row.id());
    var late = late(row.id());
    if (late != null && status.equals(late.row()))
      // A sentence follows a full stop, and a status of a few words a comma. "Out of date" is said
      // as words, since it says nothing of the reason the sentence gives.
      return (status.equals(OUT_OF_DATE) ? ", " + OUT_OF_DATE + ". " : ". ")
          + late.sentence()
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

  /// Why the plan is out of date, or null. What the site says of its newest plan comes first: it
  /// names the design as well when that changed too, as the summary and the render do.
  private Late late(String id) {
    if (id.equals(otherInputsPlan)) return new Late(otherInputsStatus, otherInputsSentence);
    return outOfDate.apply(id);
  }

  /// Recorded actions and stale inputs take precedence over the plan's cell evidence.
  private String planStatus(Row row) {
    if (row.applied()) return CommandDefaults.APPLY_RECORDED;
    var late = late(row.id());
    if (late != null) return late.row();
    if (rollbacks.containsKey(row.id()))
      return applicable.test(row.id()) && row.unblocked() ? ROLLED_BACK_AGAIN : ROLLED_BACK;
    if (!row.unblocked()) return "Plan needs attention";
    return cellStatus(row);
  }

  /// Cell evidence belongs to one version of the plan files, identified by their modified time.
  private String cellStatus(Row row) {
    var evidence = inspected.get(row.id());
    boolean known = evidence != null && evidence.modified().equals(row.modified());
    if (known && evidence.state() == CellState.EMPTY) return "No cells";
    if (known && evidence.state() == CellState.IN_WORLD) return snapshotStatus(row.id());
    if (!row.id().equals(shownCurrent)) return "Design match not checked";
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
  void refreshStatus() {
    list.repaint();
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
    JLabel detail =
        row.receipt()
            ? Ui.small(row.receiptDetail(), "text-secondary")
            : new Chip(planStatus(row), Chip.Kind.PLAIN);
    cell.add(detail, BorderLayout.EAST);
    fitRow(cell, owner.getWidth(), row, date, detail, hasDate);
    cell.getAccessibleContext()
        .setAccessibleName(
            row.description() + (row.receipt() ? ", " + row.server() : statusInFull(row)));
    return cell;
  }

  /// Shortens the date and plan marker before clipping the label, keeping the full accessible text.
  private void fitRow(
      StudioPanel cell, int width, Row row, JLabel date, JLabel detail, boolean hasDate) {
    if (width <= 0) return;
    if (hasDate && cell.getPreferredSize().width > width) date.setText(Dates.day(row.time()));
    if (!row.receipt()) shortenPlanMarker(cell, width, row.id(), detail);
    int overflow = cell.getPreferredSize().width - width;
    if (overflow > 0) {
      var size = detail.getPreferredSize();
      detail.setPreferredSize(new Dimension(Math.max(0, size.width - overflow), size.height));
    }
  }

  /// Prefer a shorter accurate marker when the full explanation will only fit in the tooltip.
  private void shortenPlanMarker(StudioPanel cell, int width, String id, JLabel detail) {
    var late = late(id);
    if (late != null
        && detail.getText().equals(late.row())
        && cell.getPreferredSize().width > width) detail.setText(OUT_OF_DATE);
    if (detail.getText().equals(CommandDefaults.APPLY_RECORDED)
        && cell.getPreferredSize().width > width) detail.setText(APPLIED);
    var shortMarker = SHORT.get(detail.getText());
    if (shortMarker != null && cell.getPreferredSize().width > width) detail.setText(shortMarker);
  }
}
