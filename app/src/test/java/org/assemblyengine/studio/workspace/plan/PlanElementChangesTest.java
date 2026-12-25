package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanCells.Cell;
import org.assemblyengine.studio.artifacts.PlanCells.Kind;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.assemblyengine.studio.workspace.command.PlanEvidence.ElementChanges;
import org.junit.jupiter.api.Test;

class PlanElementChangesTest {
  private static PlanCells.Content block(String name) {
    return new PlanCells.Content(name, Map.of(), null);
  }

  private static Cell cell(int x, Kind kind, String element, String from, String to) {
    return new Cell(
        x,
        64,
        0,
        kind,
        element == null ? null : new PlanCells.Owner(element, "write"),
        List.of(),
        List.of(),
        block(from),
        to == null ? null : block(to));
  }

  @Test
  void countsEachElementsChangesAndLeavesOutCellsAlreadyInPlace() {
    var changes =
        PlanEvidence.elements(
            new PlanCells.Result(
                PlanCells.Status.AVAILABLE,
                "",
                List.of(
                    cell(0, Kind.WRITE, "deck", "minecraft:air", "minecraft:stone"),
                    cell(1, Kind.WRITE, "wall", "minecraft:cave_air", "minecraft:stone"),
                    cell(2, Kind.WRITE, "wall", "minecraft:dirt", "minecraft:stone"),
                    cell(3, Kind.CLEAR, "wall", "minecraft:dirt", null),
                    cell(4, Kind.CONFIRM, "path", "minecraft:stone", "minecraft:stone"),
                    cell(5, Kind.CONFLICT, "path", "minecraft:dirt", "minecraft:stone"))));

    assertEquals(
        List.of(new ElementChanges("wall", 1, 1, 1), new ElementChanges("deck", 1, 0, 0)), changes);
    assertEquals("1 added, 1 replaced, 1 removed", changes.getFirst().text());
    assertEquals("1 added", changes.getLast().text());
  }

  private static List<JButton> buttons(Component part, String name) {
    var found = new ArrayList<JButton>();
    if (part instanceof JButton button && name.equals(button.getName())) found.add(button);
    if (part instanceof Container container)
      Arrays.stream(container.getComponents()).forEach(child -> found.addAll(buttons(child, name)));
    return found;
  }

  @Test
  void choosingARowGoesToItsElementAndALongListWaitsToBeAskedFor() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var chosen = new ArrayList<String>();
      var list = new PlanElementChanges(chosen::add);
      list.show(
          IntStream.range(0, PlanElementChanges.SHORT + 2)
              .mapToObj(i -> new ElementChanges("part_" + i, 2, 0, 1))
              .toList());

      assertEquals(PlanElementChanges.SHORT, buttons(list, "planElementChange").size());
      var more = buttons(list, "selectedPlanMoreElements").getFirst();
      assertEquals("Show all 10 elements", more.getText());
      more.doClick();
      var rows = buttons(list, "planElementChange");
      assertEquals(10, rows.size());
      assertEquals(
          "part_9, 2 added, 1 removed", rows.getLast().getAccessibleContext().getAccessibleName());
      rows.getLast().doClick();
      assertEquals(List.of("part_9"), chosen);

      list.block(element -> element.equals("part_9") ? "Not drawn." : null);
      assertEquals("Not drawn.", rows.getLast().getToolTipText());
      rows.getLast().doClick();
      rows.getFirst().doClick();
      assertEquals(List.of("part_9", "part_0"), chosen);
      // A list shown again, or in full, keeps what it was told.
      list.show(List.of(new ElementChanges("part_9", 2, 0, 1)));
      assertTrue(Buttons.isBlocked(buttons(list, "planElementChange").getFirst()));
      list.block(element -> null);
      assertEquals(
          "Go to these changes in 3D",
          buttons(list, "planElementChange").getFirst().getToolTipText());
    });
  }
}
