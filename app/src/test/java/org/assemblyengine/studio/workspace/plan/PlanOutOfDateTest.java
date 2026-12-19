package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.command.PlanOutOfDate;
import org.junit.jupiter.api.Test;

/// The list, render and summary share one explanation when both inputs and design changed.
class PlanOutOfDateTest {
  private static final String PLAN = "p-2946c3aafc6437e4";
  private static final String OLDER =
      "This plan was made from an older world snapshot than the site uses now.";

  @Test
  void aPlanOfAnotherDesignAndAnOlderSnapshotSaysBothTheDesignFirst() {
    var both = CommandTestHooks.outOfDate(true, "Older world snapshot", OLDER, "Older snapshot");
    assertEquals(PlanDesignMatch.CHANGED.note() + " " + OLDER, both.sentence());
    assertEquals("Design differs · Older world snapshot", both.brief());
    assertEquals("Design differs", both.row());

    // One reason alone is said alone.
    var snapshot =
        CommandTestHooks.outOfDate(false, "Older world snapshot", OLDER, "Older snapshot");
    assertEquals(OLDER, snapshot.sentence());
    assertEquals("Older snapshot", snapshot.row());
    assertEquals(PlanDesignMatch.CHANGED.note(), PlanOutOfDate.DESIGN.sentence());
  }

  @Test
  void newerFilesAndUncertainDesignMatchesKeepTheirOwnLabelsAndReasons() {
    for (var match :
        List.of(PlanDesignMatch.NEWER_FILES, PlanDesignMatch.CHECKING, PlanDesignMatch.UNKNOWN)) {
      var issue = match.issue();
      var combined = PlanOutOfDate.of(issue, "Older world snapshot", OLDER, "Older snapshot");
      assertEquals(issue.row(), combined.row());
      assertEquals(match.note() + " " + OLDER, combined.sentence());
    }
    assertEquals(PlanOutOfDate.DESIGN_MAY_DIFFER, PlanDesignMatch.NEWER_FILES.issue().row());
    assertFalse(PlanDesignMatch.NEWER_FILES.issue().row().contains("Newer"));
    assertEquals("Checking design", PlanDesignMatch.CHECKING.issue().row());
    assertEquals("Design match not checked", PlanDesignMatch.UNKNOWN.issue().row());
  }

  /// The row's chip says "Design differs" and its tooltip and accessible name give the same
  /// sentence as the render, where before it said only that the snapshot differed.
  @Test
  void theRowGivesTheSameSentenceAsTheRender() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var list = new PlanList();
      var catalog =
          new SiteArtifacts.Snapshot(
              List.of(
                  new SiteArtifacts.Plan(PLAN, Instant.parse("2026-12-10T20:36:00Z"), false, true)),
              List.of());
      list.showRecords(catalog, Map.of(), PLAN);
      list.showFreshness(withOlderSnapshot(catalog, PLAN, PlanDesignMatch.CHANGED), false);
      var owner = (JList<?>) find(list);
      @SuppressWarnings("unchecked")
      var rows = (JList<Object>) owner;
      var row =
          rows.getCellRenderer()
              .getListCellRendererComponent(rows, rows.getModel().getElementAt(0), 0, false, false);
      String name = row.getAccessibleContext().getAccessibleName();
      assertTrue(
          name.endsWith(", Design differs. " + PlanDesignMatch.CHANGED.note() + " " + OLDER), name);
    });
  }

  static PlanFreshness withOlderSnapshot(
      SiteArtifacts.Snapshot catalog, String plan, PlanDesignMatch design) {
    var before = CommandTestHooks.stored("a".repeat(64), "manifest", Instant.EPOCH.plusSeconds(60));
    var after = CommandTestHooks.stored("b".repeat(64), "manifest", Instant.EPOCH.plusSeconds(120));
    var facts =
        new CommandFlow.Facts(
            List.of(before, after),
            false,
            plan,
            false,
            new CommandFlow.Inputs(before.digest(), null),
            Map.of(plan, design));
    return new PlanFreshness(facts, catalog, null, new CommandFlow.Inputs(after.digest(), null));
  }

  private static java.awt.Component find(java.awt.Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof JList<?>) return child;
      if (child instanceof java.awt.Container nested) {
        var found = find(nested);
        if (found != null) return found;
      }
    }
    return null;
  }
}
