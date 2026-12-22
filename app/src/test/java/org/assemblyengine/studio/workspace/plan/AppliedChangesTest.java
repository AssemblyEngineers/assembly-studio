package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.swing.JList;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// What the Plan pane's history lists, how its rows read and what opens one.
class AppliedChangesTest {
  private static final String PLAN = "p-2946c3aafc6437e4";
  private static final String APPLY = "r-00000000000000a1";
  private static final String ROLLBACK = "r-00000000000000a2";
  private static final Instant WHEN = Instant.parse("2026-12-09T02:51:00Z");
  @TempDir Path site;

  @Test
  void plansThatWereNeverAppliedAreNotListed() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var changes = new AppliedChanges();
      var plans =
          List.of(
              new SiteArtifacts.Plan(PLAN, WHEN, false, true),
              new SiteArtifacts.Plan("p-929367e3bbbbbbbb", WHEN.plusSeconds(60), false, true));
      changes.show(new SiteArtifacts.Snapshot(plans, List.of()), Map.of(), PLAN);
      assertEquals(List.of(), ids(list(changes)));

      changes.show(
          new SiteArtifacts.Snapshot(plans, List.of(receipt(APPLY, "apply", "done", WHEN))),
          Map.of(),
          PLAN);
      assertEquals(List.of(APPLY), ids(list(changes)));
    });
  }

  /// A date Studio recorded for a change orders it in place of the file's time, since a receipt's
  /// file is written again when its Apply is rolled back.
  @Test
  void theNewestChangeComesFirstByTheDateItsRowShows() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var changes = new AppliedChanges();
      var catalog =
          new SiteArtifacts.Snapshot(
              List.of(),
              List.of(
                  receipt("r-old", "apply", "done", WHEN),
                  receipt("r-new", "apply", "done", WHEN.plusSeconds(120)),
                  receipt("r-middle", "rollback", "done", WHEN.plusSeconds(60))));
      changes.show(catalog, Map.of(), null);
      assertEquals(List.of("r-new", "r-middle", "r-old"), ids(list(changes)));

      var seen = CommandTestHooks.artifactDate(WHEN.plusSeconds(180), "Seen by Studio");
      changes.show(catalog, Map.of("r-old", seen), null);
      assertEquals(List.of("r-old", "r-new", "r-middle"), ids(list(changes)));
      var first = (AppliedChanges.Row) list(changes).getModel().getElementAt(0);
      assertEquals(ArtifactDate.label(Map.of("r-old", seen), "r-old", WHEN), first.date());
    });
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "apply    | done        | Applied to sandbox",
        "apply    | rolled_back | Applied to sandbox, then rolled back",
        "apply    | failed      | Apply to sandbox failed",
        "apply    | running     | Apply to sandbox may not have finished",
        "apply    | ''          | Apply to sandbox may not have finished",
        "rollback | done        | Rolled back on sandbox",
        "rollback | failed      | Rollback on sandbox failed",
        "rollback | restoring   | Rollback on sandbox may not have finished"
      })
  void aRowSaysWhatTheRunDidToTheWorld(String kind, String state, String words) {
    assertEquals(words, AppliedChanges.what(receipt(APPLY, kind, state, WHEN)));
  }

  @Test
  void aRowNamesNoServerWhenItsRecordHasNone() {
    var unnamed = new SiteArtifacts.Receipt(APPLY, PLAN, "apply", "done", "", WHEN);
    assertEquals("Applied", AppliedChanges.what(unnamed));
    var unrecorded = new SiteArtifacts.Receipt(APPLY, PLAN, "rollback", null, null, WHEN);
    assertEquals("Rollback may not have finished", AppliedChanges.what(unrecorded));
  }

  @Test
  void selectingARowOpensNothingWhileReturnAndAClickOpenIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var pane = new PlanPane(site, id -> {});
      try {
        var opened = new ArrayList<String>();
        pane.onChangeChosen(opened::add);
        pane.showCatalog(
            new SiteArtifacts.Snapshot(
                List.of(),
                List.of(
                    receipt(APPLY, "apply", "rolled_back", WHEN),
                    receipt(ROLLBACK, "rollback", "done", WHEN.plusSeconds(60)))),
            Map.of(),
            null);
        pane.showHistory();
        pane.setSize(320, 480);
        layout(pane);
        var list = (JList<?>) find(pane, "appliedChanges");

        list.setSelectedIndex(1);
        list.setSelectedIndex(0);
        assertEquals(List.of(), opened);
        assertTrue(pane.historyShowing());

        // Below the last row there is nothing to open.
        var last = list.getCellBounds(1, 1);
        click(list, new Point(last.x + 4, last.y + last.height + 20));
        assertEquals(List.of(), opened);
        assertTrue(pane.historyShowing());

        var cell = list.getCellBounds(0, 0);
        click(list, new Point(cell.x + 4, cell.y + 4));
        assertEquals(List.of(ROLLBACK), opened);
        assertFalse(pane.historyShowing(), "opening returns to the plan");

        pane.showHistory();
        list.setSelectedIndex(1);
        pressReturn(list);
        assertEquals(List.of(ROLLBACK, APPLY), opened);
        assertFalse(pane.historyShowing(), "opening returns to the plan");
      } finally {
        pane.close();
      }
    });
  }

  private static SiteArtifacts.Receipt receipt(String id, String kind, String state, Instant when) {
    return new SiteArtifacts.Receipt(id, PLAN, kind, state, "sandbox", when);
  }

  private static void click(JList<?> list, Point at) {
    list.dispatchEvent(
        new MouseEvent(
            list,
            MouseEvent.MOUSE_CLICKED,
            0,
            InputEvent.BUTTON1_DOWN_MASK,
            at.x,
            at.y,
            1,
            false,
            MouseEvent.BUTTON1));
  }

  private static void pressReturn(JList<?> list) {
    var key = list.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
    list.getActionMap()
        .get(key)
        .actionPerformed(new ActionEvent(list, ActionEvent.ACTION_PERFORMED, "open"));
  }

  private static List<String> ids(JList<?> list) {
    var ids = new ArrayList<String>();
    for (int i = 0; i < list.getModel().getSize(); i++)
      ids.add(PlanTestHooks.changeId(list.getModel().getElementAt(i)));
    return ids;
  }

  private static JList<?> list(Container root) {
    return (JList<?>) find(root, "appliedChanges");
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
