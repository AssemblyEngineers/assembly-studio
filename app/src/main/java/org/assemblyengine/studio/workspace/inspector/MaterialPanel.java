package org.assemblyengine.studio.workspace.inspector;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingWorker;
import javax.swing.border.Border;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanMaterials;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.InspectorGroup;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/** Read-only counts from the complete selected historical plan, independent of canvas filters. */
public final class MaterialPanel extends StudioPanel {
  private final JTextArea text = new JTextArea();
  private final JTable blocks = new JTable();

  // createCountsView, which the constructor calls, sets this.
  @SuppressWarnings("NullAway.Init")
  private InspectorGroup blocksCard;

  private final JPanel diagnostic = new StudioPanel(new BorderLayout());
  private final Prose caveat =
      Prose.small(
          "These totals describe the saved plan, grouped by block ID. Block properties are ignored. Counts are cells, not item requirements or current world state. Preview filters do not change these totals.",
          "text-secondary");
  private final Function<PlanCells.Result, PlanMaterials.Summary> summarize;
  private @Nullable SwingWorker<PlanMaterials.Summary, Void> pending;
  private PlanCells.@Nullable Result selectedCells;
  private Runnable stateChanged = () -> {};
  private org.assemblyengine.studio.actions.@Nullable ActionContext actions;
  private final javax.swing.JButton plan =
      Buttons.secondary("Create plan…", Buttons.Height.COMPACT);
  private final javax.swing.JButton countAction = Buttons.secondary("", Buttons.Height.COMPACT);
  private @Nullable String countActionId;
  private final java.awt.CardLayout cards = new java.awt.CardLayout();
  private final JPanel content = new StudioPanel(cards);
  private boolean needsSelection = true;

  public MaterialPanel() {
    this(PlanMaterials::summarize);
  }

  MaterialPanel(Function<PlanCells.Result, PlanMaterials.Summary> summarize) {
    super(new BorderLayout());
    this.summarize = summarize;
    var counts = createCountsView();
    content.add(counts, "counts");
    content.add(
        new EmptyState(
            "block-pack",
            Ui.heading("No plan selected"),
            Ui.small("Open a plan to see its materials.", "text-secondary"),
            null),
        "empty");
    add(PaneContent.fill(content), BorderLayout.CENTER);
    add(createActionsBar(), BorderLayout.SOUTH);
    clear();
  }

  /// The counts and the blocks each sit in a quiet card, as the Element tab's settings and the
  /// Summary tab's figures do, and the note on what the totals mean sits under them as help text.
  private JScrollPane createCountsView() {
    text.setName("recordedMaterialCounts");
    text.setEditable(false);
    text.setLineWrap(true);
    text.setWrapStyleWord(true);
    text.setOpaque(false);
    text.setBorder(null);
    text.setFont(StudioTheme.font("ui-body"));
    text.getAccessibleContext().setAccessibleName("Plan materials");
    StudioTheme.fg(text, "text-primary");
    content.setOpaque(false);
    diagnostic.setOpaque(false);
    var counts =
        new InspectorGroup(
            Ui.title("Cells"), Ui.stack(StudioTheme.px("space-4"), text, diagnostic));
    counts.setName("materialCountsCard");
    // A table paints its rows from its own origin and ignores a border, so the group's text inset
    // goes on a holder around it, and on one around its header to keep the columns aligned.
    blocksCard = new InspectorGroup(holder(blocksHeader()), holder(styledBlocks()));
    blocksCard.setName("materialBlocksCard");
    var rows = Ui.stack(StudioTheme.px("space-6"), counts, blocksCard, caveat);
    var top = new StudioPanel(new BorderLayout());
    top.setOpaque(false);
    top.add(rows, BorderLayout.NORTH);
    var scroll =
        new JScrollPane(top) {
          private int measured;

          @Override
          public void doLayout() {
            int width = Math.max(1, getWidth() - getVerticalScrollBar().getPreferredSize().width);
            if (width != measured) {
              measured = width;
              caveat.setWidthHint(width);
              rows.invalidate();
            }
            super.doLayout();
          }
        };
    scroll.setBorder(null);
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    StudioTheme.bg(scroll.getViewport(), "surface-panel");
    return scroll;
  }

  private static JPanel holder(JComponent child) {
    var holder = new StudioPanel(new BorderLayout());
    holder.setOpaque(false);
    holder.add(child);
    return holder;
  }

  /// The table sits on the card's fill. Its rows take the fill as their ground, so a row that is
  /// not selected shows no band of the pane's color inside the card.
  private JTable styledBlocks() {
    blocks.setName("planMaterialBlocks");
    blocks.setRowHeight(StudioTheme.px("row-height"));
    blocks.setFont(StudioTheme.font("code-small"));
    blocks.setDefaultRenderer(String.class, new BlockIdRenderer());
    blocks.setDefaultRenderer(Long.class, new CountRenderer());
    blocks.setShowGrid(false);
    blocks.setIntercellSpacing(new Dimension(0, 0));
    blocks.setFillsViewportHeight(false);
    StudioTheme.bg(blocks, "inspector-group");
    StudioTheme.fg(blocks, "text-primary");
    blocks.getAccessibleContext().setAccessibleName("Blocks and cells to write");
    return blocks;
  }

  /// The column names are the card's header row, in the quiet style of a caption above values.
  private JTableHeader blocksHeader() {
    var header = blocks.getTableHeader();
    header.setDefaultRenderer(new ColumnNameRenderer());
    header.setReorderingAllowed(false);
    header.setResizingAllowed(false);
    header.setBorder(null);
    StudioTheme.bg(header, "inspector-group");
    return header;
  }

  /// A column name in small secondary text, aligned with the values beneath it: block IDs lead and
  /// counts end at the right edge.
  private static final class ColumnNameRenderer extends DefaultTableCellRenderer {
    @Override
    public Component getTableCellRendererComponent(
        JTable table, Object value, boolean selected, boolean focus, int row, int column) {
      super.getTableCellRendererComponent(table, value, false, false, row, column);
      setFont(StudioTheme.font("ui-small"));
      setForeground(StudioTheme.color("text-secondary"));
      setOpaque(false);
      setBorder(columnEdge(column));
      setHorizontalAlignment(column == 0 ? LEADING : TRAILING);
      return this;
    }
  }

  /// A count, ending at the card's text edge.
  private static final class CountRenderer extends DefaultTableCellRenderer {
    @Override
    public Component getTableCellRendererComponent(
        JTable table, Object value, boolean selected, boolean focus, int row, int column) {
      super.getTableCellRendererComponent(table, value, selected, focus, row, column);
      setBorder(columnEdge(column));
      setHorizontalAlignment(TRAILING);
      return this;
    }
  }

  /// Room between the two columns only: the block ID starts on the card's text edge, as the card's
  /// title does, and the count ends on the opposite one.
  private static Border columnEdge(int column) {
    int gap = StudioTheme.px("space-4");
    return column == 0 ? Ui.pad(0, 0, 0, gap) : Ui.pad(0, gap, 0, 0);
  }

  /// Gives the count column the width of its name and the block IDs the rest, so long IDs keep as
  /// much of their name as the card allows.
  private void fitCountColumn() {
    var columns = blocks.getColumnModel();
    if (columns.getColumnCount() < 2) return;
    var renderer = blocks.getTableHeader().getDefaultRenderer();
    int count =
        renderer
            .getTableCellRendererComponent(
                blocks, columns.getColumn(1).getHeaderValue(), false, false, -1, 1)
            .getPreferredSize()
            .width;
    columns.getColumn(1).setPreferredWidth(count);
    columns.getColumn(1).setMaxWidth(count);
  }

  private PaneContent createActionsBar() {
    plan.setName("materialCreatePlan");
    plan.setVisible(false);
    plan.addActionListener(
        // The button shows only once actions are attached.
        e ->
            org.assemblyengine.studio.actions.MenuBars.dispatch(
                Objects.requireNonNull(actions), "plan.again"));
    countAction.setName("materialCountAction");
    countAction.addActionListener(event -> {
      if (countActionId == null) return;
      if (actions != null)
        org.assemblyengine.studio.actions.MenuBars.dispatch(actions, countActionId);
      else if (canCancel()) cancel();
      else retry();
    });
    return PaneContent.bar(Ui.row(StudioTheme.px("space-6"), plan, countAction));
  }

  private static final class BlockIdRenderer extends DefaultTableCellRenderer {
    @Override
    public Component getTableCellRendererComponent(
        JTable table, Object value, boolean selected, boolean focus, int row, int column) {
      var label =
          (JLabel) super.getTableCellRendererComponent(table, value, selected, focus, row, column);
      label.setBorder(columnEdge(column));
      var id = (String) value;
      var insets = label.getInsets();
      int width =
          table.getColumnModel().getColumn(column).getWidth()
              - table.getIntercellSpacing().width
              - insets.left
              - insets.right;
      label.setText(fitId(id, label.getFontMetrics(label.getFont()), width));
      label.setToolTipText(id);
      label.getAccessibleContext().setAccessibleName(id);
      return label;
    }

    private static String fitId(String id, FontMetrics metrics, int width) {
      if (metrics.stringWidth(id) <= width) return id;
      // Keep the name at the end of the ID and leave the full value available in the tooltip.
      int start = id.length();
      int remaining = width - metrics.charWidth('…');
      while (start > 0) {
        int codePoint = id.codePointBefore(start);
        remaining -= metrics.charWidth(codePoint);
        if (remaining < 0) break;
        start -= Character.charCount(codePoint);
      }
      return "…" + id.substring(start);
    }
  }

  public void attachActions(org.assemblyengine.studio.actions.ActionContext actions) {
    this.actions = java.util.Objects.requireNonNull(actions);
  }

  public CompletableFuture<Void> showPlan(PlanCells.Result cells) {
    clear();
    selectedCells = cells;
    needsSelection = false;
    cards.show(content, "counts");
    plan.setVisible(
        actions != null && actions.primaryCommand("plan.again") && cells.tally() == null);
    return count();
  }

  public void onStateChanged(Runnable listener) {
    stateChanged = listener;
  }

  private CompletableFuture<Void> count() {
    // A count starts only for a plan that is selected.
    var cells = Objects.requireNonNull(selectedCells);
    setText("Counting cells in the saved plan");
    countAction("plan.cancel-materials", "Cancel");
    var completed = new CompletableFuture<Void>();
    pending =
        new SwingWorker<>() {
          protected PlanMaterials.Summary doInBackground() {
            return summarize.apply(cells);
          }

          protected void done() {
            try {
              if (pending != this || isCancelled()) return;
              display(get());
              countAction(null, "");
            } catch (java.util.concurrent.ExecutionException e) {
              setText("Studio couldn’t count the cells in this plan.");
              showDetails(Objects.requireNonNull(e.getCause()).toString());
              countAction("plan.retry-materials", "Retry");
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            } finally {
              completed.complete(null);
              if (pending == this) {
                pending = null;
                stateChanged.run();
              }
            }
          }
        };
    pending.execute();
    stateChanged.run();
    return completed;
  }

  public boolean canCancel() {
    return pending != null;
  }

  public boolean canRetry() {
    return selectedCells != null && pending == null && "plan.retry-materials".equals(countActionId);
  }

  public void cancel() {
    var previous = pending;
    pending = null;
    if (previous == null) return;
    previous.cancel(true);
    setText("Stopped counting cells in this plan.");
    countAction("plan.retry-materials", "Retry");
    stateChanged.run();
  }

  public void retry() {
    if (canRetry()) count();
  }

  private void countAction(@Nullable String id, String label) {
    countActionId = id;
    countAction.setVisible(id != null);
    countAction.setActionCommand(id);
    countAction.setText(label);
    countAction
        .getAccessibleContext()
        .setAccessibleName(id == null ? null : label + " counting materials");
  }

  public void clear() {
    needsSelection = true;
    selectedCells = null;
    countAction(null, "");
    plan.setVisible(false);
    cards.show(content, "empty");
    var previous = pending;
    pending = null;
    if (previous != null) previous.cancel(true);
    setText("Open a plan to see its materials.");
    stateChanged.run();
  }

  public void focusContent() {
    if (!needsSelection) text.requestFocusInWindow();
  }

  String text() {
    var value = new StringBuilder(text.getText());
    if (blocksCard.isVisible()) {
      for (int i = 0; i < blocks.getRowCount(); i++)
        value
            .append('\n')
            .append(blocks.getValueAt(i, 0))
            .append(": ")
            .append(blocks.getValueAt(i, 1));
      value.append('\n').append(caveat.getText());
    }
    return value.toString();
  }

  private void setText(String value) {
    blocksCard.setVisible(false);
    caveat.setVisible(false);
    diagnostic.removeAll();
    diagnostic.setVisible(false);
    text.setText(value);
    text.setCaretPosition(0);
  }

  private void showDetails(String detail) {
    if (detail.isBlank()) return;
    diagnostic.add(ProblemDetails.disclosure("materialProblemDetails", detail));
    diagnostic.setVisible(true);
    diagnostic.revalidate();
  }

  private void display(PlanMaterials.Summary summary) {
    if (summary.status() != PlanCells.Status.AVAILABLE) {
      setText(
          switch (summary.status()) {
            case LIMIT_EXCEEDED -> "This plan has more cells than Studio can count here.";
            case UNSUPPORTED_COORDINATE ->
                "Some cells in this plan are outside the range Studio can show.";
            default -> "Studio couldn’t show the material counts for this plan.";
          });
      if (summary.status() == PlanCells.Status.UNAVAILABLE) showDetails(summary.reason());
      return;
    }
    setText(
        "Cells to write: "
            + summary.writes()
            + "\nCells to clear: "
            + summary.clears()
            + "\nCells to confirm: "
            + summary.confirms()
            + "\nConflicting cells: "
            + summary.conflicts()
            + (summary.truncated()
                ? "\n" + summary.omittedBlockIds() + " more block IDs not shown."
                : ""));
    blocks.setModel(
        new javax.swing.table.AbstractTableModel() {
          public int getRowCount() {
            return summary.rows().size();
          }

          public int getColumnCount() {
            return 2;
          }

          public String getColumnName(int column) {
            return column == 0 ? "Block ID" : "Cells to write";
          }

          public Class<?> getColumnClass(int column) {
            return column == 0 ? String.class : Long.class;
          }

          public Object getValueAt(int row, int column) {
            var r = summary.rows().get(row);
            return column == 0 ? r.block() : r.count();
          }
        });
    fitCountColumn();
    blocksCard.setVisible(true);
    caveat.setVisible(true);
  }
}
