package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.awt.Component;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The one-line row over Top and Side that says where the cells come from, with the remedy it
/// offers and Cell details for a selected planned cell.
///
/// The row shows a single scan line; the complete source, caveat and refusal stay in its accessible
/// description, its tooltip and the details dialog. It hides when it has neither text nor a cell.
final class PlanSourceBar {
  private final JLabel planState = Ui.small("", "text-secondary");
  private View3dPane.SliceNotice sliceNotice = View3dPane.SliceNotice.DETAILS;
  private final JButton sourceAction =
      Buttons.quiet(Icons.get("info"), "Preview details", Buttons.Height.COMPACT);
  private final JButton cellDetails = Buttons.quiet("Cell details", Buttons.Height.COMPACT);
  private final JPanel sourceRow = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
  private final PaneContent planStateBar =
      StudioTheme.bg(PaneContent.bar(sourceRow), "surface-header");
  private final Supplier<PlanCells.Cell> shownCell;

  /// @param dialogOwner where the details dialog opens
  /// @param shownCell the planned cell selected in Top or Side, or null
  /// @param planAgain dispatches Create plan, or returns false when there is no action context, in
  ///   which case the row shows its details instead
  /// @param showCellDetails opens the selected cell's details
  PlanSourceBar(
      Component dialogOwner,
      Supplier<PlanCells.Cell> shownCell,
      BooleanSupplier planAgain,
      Runnable showCellDetails) {
    this.shownCell = shownCell;
    sourceRow.setOpaque(false);
    planState.setName("previewSourceState");
    planState.putClientProperty("html.disable", true);
    sourceAction.setFocusable(true);
    sourceAction.addActionListener(event -> {
      if (sliceNotice == View3dPane.SliceNotice.PLAN_AGAIN && planAgain.getAsBoolean()) return;
      Messages.inform(
          dialogOwner,
          "Preview details",
          planState.getAccessibleContext().getAccessibleDescription());
    });
    sourceRow.add(planState, BorderLayout.CENTER);
    cellDetails.setVisible(false);
    cellDetails.putClientProperty("studio.actionId", "scene.plan-cell-details");
    cellDetails.addActionListener(event -> showCellDetails.run());
    sourceRow.add(Ui.row(StudioTheme.px("space-4"), sourceAction, cellDetails), BorderLayout.EAST);
    planStateBar.setVisible(false);
  }

  JComponent component() {
    return planStateBar;
  }

  /// Shows `summary` with `detail` behind it and the remedy the row offers. An identical update
  /// changes nothing.
  void show(String summary, String detail, View3dPane.SliceNotice remedy) {
    if (remedy == sliceNotice
        && planState.getText().equals(summary)
        && detail.equals(planState.getAccessibleContext().getAccessibleDescription())) return;
    sliceNotice = remedy;
    boolean plan = remedy == View3dPane.SliceNotice.PLAN_AGAIN;
    String actionName = plan ? "Create plan…" : "Preview details";
    sourceAction.setIcon(Icons.get(plan ? "plan-again" : "info"));
    sourceAction.getAccessibleContext().setAccessibleName(actionName);
    sourceAction.getAccessibleContext().setAccessibleDescription(detail);
    sourceAction.setToolTipText(actionName);
    planState.setText(summary);
    planState.setToolTipText("<html>" + Html.escape(detail).replace("\n", "<br>") + "</html>");
    planState.getAccessibleContext().setAccessibleName(summary);
    planState.getAccessibleContext().setAccessibleDescription(detail);
    refresh();
  }

  /// Shows the row while it has text or a selected planned cell.
  void refresh() {
    sourceAction.setVisible(!planState.getText().isBlank());
    cellDetails.setVisible(shownCell.get() != null);
    planStateBar.setVisible(sourceAction.isVisible() || cellDetails.isVisible());
    planStateBar.revalidate();
  }
}
