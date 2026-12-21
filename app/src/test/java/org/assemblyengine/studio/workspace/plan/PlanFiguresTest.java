package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import javax.accessibility.AccessibleRole;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.junit.jupiter.api.Test;

class PlanFiguresTest {
  @Test
  void readsAsTheSummarySentenceAndWarnsOnlyForConflicts() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var figures = new PlanFigures();
      var counts = new PlanEvidence.CellCounts(397, 140, 72, 35);
      figures.show(counts);
      var spoken = figures.getAccessibleContext();
      assertEquals(AccessibleRole.LABEL, spoken.getAccessibleRole());
      assertEquals(counts.text(), spoken.getAccessibleName());
      assertEquals("397 writes, 140 clears, 72 confirmations, 35 conflicts", counts.text());
      assertEquals(
          List.of("writes", "clears", "confirmations", "conflicts"),
          figures.figures().stream().map(PlanFigures.Figure::label).toList());
      assertTrue(figures.figures().get(3).warns());
      assertEquals(0, spoken.getAccessibleChildrenCount(), "one label, not eight fragments");

      figures.show(new PlanEvidence.CellCounts(4, 0, 0, 0));
      assertFalse(figures.figures().stream().anyMatch(PlanFigures.Figure::warns));
      assertEquals("4 writes, 0 clears", spoken.getAccessibleName());
    });
  }

  @Test
  void takesTwoRowsAtThePaneWidthAndOneWhenEachFigureFits() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var figures = new PlanFigures();
      figures.show(new PlanEvidence.CellCounts(1_234, 56, 7, 0));
      figures.setWidthHint(StudioTheme.px("space-32") * 8);
      int narrow = figures.getPreferredSize().height;
      assertEquals(2, figures.columns(StudioTheme.px("space-32") * 8));
      figures.setWidthHint(StudioTheme.px("space-32") * 20);
      assertEquals(4, figures.columns(StudioTheme.px("space-32") * 20));
      assertTrue(figures.getPreferredSize().height < narrow, "one row is shorter than two");
    });
  }
}
