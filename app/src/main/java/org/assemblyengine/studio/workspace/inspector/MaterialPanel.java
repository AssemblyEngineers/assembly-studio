package org.assemblyengine.studio.workspace.inspector;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FontMetrics;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableCellRenderer;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanMaterials;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/** Read-only counts from the complete selected historical plan, independent of canvas filters. */
public final class MaterialPanel extends StudioPanel {
  private final JTextArea text = new JTextArea();
  private final JTable blocks = new JTable();
  private final JPanel tableBox = new StudioPanel(new BorderLayout());
  private final JPanel diagnostic = new StudioPanel(new BorderLayout());
  private final org.assemblyengine.studio.ui.Prose caveat =
      org.assemblyengine.studio.ui.Prose.small(
          "These totals describe the saved plan, grouped by block ID. Block properties are ignored. Counts are cells, not item requirements or current world state. Preview filters do not change these totals.",
          "text-secondary");
  private final Function<PlanCells.Result, PlanMaterials.Summary> summarize;
  private SwingWorker<PlanMaterials.Summary, Void> pending;
  private PlanCells.Result selectedCells;
  private Runnable stateChanged = () -> {};
  private org.assemblyengine.studio.actions.ActionContext actions;
  private final javax.swing.JButton plan =
      Buttons.secondary("Create plan…", Buttons.Height.COMPACT);
  private final javax.swing.JButton countAction = Buttons.secondary("", Buttons.Height.COMPACT);
  private String countActionId;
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
            Ui.small("Choose a plan to see its materials.", "text-secondary"),
            null),
        "empty");
    add(PaneContent.fill(content), BorderLayout.CENTER);
    add(createActionsBar(), BorderLayout.SOUTH);
    clear();
  }

  private JScrollPane createCountsView() {
    text.setName("recordedMaterialCounts");
    text.setEditable(false);
    text.setLineWrap(true);
    text.setWrapStyleWord(true);
    text.setFont(StudioTheme.font("ui-body"));
    text.getAccessibleContext().setAccessibleName("Plan materials");
    StudioTheme.bg(text, "surface-panel");
    StudioTheme.fg(text, "text-primary");
    content.setOpaque(false);
    blocks.setName("planMaterialBlocks");
    blocks.setRowHeight(StudioTheme.px("row-height"));
    blocks.setFont(StudioTheme.font("code-small"));
    blocks.setDefaultRenderer(String.class, new BlockIdRenderer());
    blocks.getAccessibleContext().setAccessibleName("Blocks and cells to write");
    tableBox.setOpaque(false);
    tableBox.add(blocks.getTableHeader(), BorderLayout.NORTH);
    tableBox.add(blocks);
    diagnostic.setOpaque(false);
    var rows =
        Ui.column(
            StudioTheme.px("space-6"),
            Ui.title("Plan materials"),
            text,
            diagnostic,
            tableBox,
            caveat);
    var scroll =
        new JScrollPane(PaneContent.top(rows)) {
          private int measured;

          @Override
          public void doLayout() {
            int width =
                Math.max(
                    1,
                    getWidth()
                        - 2 * PaneContent.inset()
                        - getVerticalScrollBar().getPreferredSize().width);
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
    return scroll;
  }

  private PaneContent createActionsBar() {
    plan.setName("materialCreatePlan");
    plan.setVisible(false);
    plan.addActionListener(
        e -> org.assemblyengine.studio.actions.MenuBars.dispatch(actions, "plan.again"));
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
        actions != null
            && actions.primaryCommand("plan.again")
            && cells.status() != PlanCells.Status.AVAILABLE);
    return count();
  }

  public void onStateChanged(Runnable listener) {
    stateChanged = listener;
  }

  private CompletableFuture<Void> count() {
    var cells = selectedCells;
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
              showDetails(e.getCause().toString());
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

  private void countAction(String id, String label) {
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
    setText("Select a plan to see its materials.");
    stateChanged.run();
  }

  public void focusContent() {
    if (!needsSelection) text.requestFocusInWindow();
  }

  String text() {
    var value = new StringBuilder(text.getText());
    if (tableBox.isVisible()) {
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
    tableBox.setVisible(false);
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
    tableBox.setVisible(true);
    caveat.setVisible(true);
  }
}
