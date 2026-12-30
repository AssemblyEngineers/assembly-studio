package org.assemblyengine.studio.workspace.plan;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.JPanel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.PlanEvidence.ElementChanges;
import org.jspecify.annotations.Nullable;

/// What a plan changes, one row for each element, the most changed first. Choosing a row goes to
/// that element's changes in the 3D view.
///
/// A plan of many elements shows the first [#SHORT] until the rest are asked for, so the pane's
/// next steps stay in sight.
final class PlanElementChanges extends StudioPanel {
  static final int SHORT = 8;

  private final Consumer<@Nullable String> chosen;
  // One column whose rows all take the card's width, so the counts share its far edge.
  private final JPanel rows = new StudioPanel(new GridLayout(0, 1));
  private final JButton more = Buttons.quiet("", Buttons.Height.COMPACT);
  private List<ElementChanges> changes = List.of();
  // Why a row's element can't be gone to, or null.
  private Function<@Nullable String, @Nullable String> unavailable = element -> null;

  /// @param chosen takes the element of the row that was chosen, or null for the cells of none
  PlanElementChanges(Consumer<@Nullable String> chosen) {
    super(new BorderLayout());
    this.chosen = chosen;
    setName("selectedPlanElementChanges");
    setOpaque(false);
    more.setName("selectedPlanMoreElements");
    more.addActionListener(event -> list(changes.size()));
    rows.setOpaque(false);
    add(rows, BorderLayout.CENTER);
    add(Ui.row(0, more), BorderLayout.SOUTH);
  }

  void show(List<ElementChanges> next) {
    changes = List.copyOf(next);
    list(SHORT);
  }

  /// Blocks the rows of the elements `reason` says can't be gone to, and frees the others.
  void block(Function<@Nullable String, @Nullable String> reason) {
    unavailable = reason;
    var listed = rows.getComponents();
    for (int i = 0; i < listed.length; i++)
      Buttons.block((JButton) listed[i], unavailable.apply(changes.get(i).element()));
  }

  private void list(int most) {
    rows.removeAll();
    changes.stream().limit(most).forEach(change -> rows.add(row(change)));
    more.setVisible(changes.size() > most);
    more.setText("Show all " + changes.size() + " elements");
    revalidate();
    repaint();
  }

  private JButton row(ElementChanges change) {
    String name = change.element() == null ? "No element" : change.element();
    // The words are labels in the button, since a button's own text would run under the counts
    // where the name needs cutting short.
    var row = Buttons.quiet("", Buttons.Height.COMPACT);
    row.setName("planElementChange");
    row.setToolTipText("Go to these changes in 3D");
    row.getAccessibleContext().setAccessibleName(name + ", " + change.text());
    row.getAccessibleContext().setAccessibleDescription("Goes to these changes in the 3D view.");
    row.setLayout(new BorderLayout(StudioTheme.px("space-12"), 0));
    row.add(Ui.label(name, "text-primary"), BorderLayout.CENTER);
    row.add(Ui.small(change.text(), "text-secondary"), BorderLayout.EAST);
    row.addActionListener(event -> chosen.accept(change.element()));
    Buttons.block(row, unavailable.apply(change.element()));
    return row;
  }
}
