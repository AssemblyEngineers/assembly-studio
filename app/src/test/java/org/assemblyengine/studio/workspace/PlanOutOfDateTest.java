package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// The list, render and summary share one explanation when both inputs and design changed.
class PlanOutOfDateTest {
  private static final String PLAN = "p-2946c3aafc6437e4";
  private static final String OLDER =
      "This plan was made from an older world snapshot than the site uses now.";

  @Test
  void aPlanOfAnotherDesignAndAnOlderSnapshotSaysBothTheDesignFirst() {
    var both = PlanOutOfDate.of(true, "Older world snapshot", OLDER, "Older snapshot");
    assertEquals(PlanDesignMatch.CHANGED.note() + " " + OLDER, both.sentence());
    assertEquals("Design differs · Older world snapshot", both.brief());
    assertEquals(PlanList.OUT_OF_DATE, both.row());

    // One reason alone is said alone.
    var snapshot = PlanOutOfDate.of(false, "Older world snapshot", OLDER, "Older snapshot");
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
    assertEquals("Newer files", PlanDesignMatch.NEWER_FILES.issue().row());
    assertEquals("Checking design", PlanDesignMatch.CHECKING.issue().row());
    assertEquals("Design match not checked", PlanDesignMatch.UNKNOWN.issue().row());
  }

  /// The row's chip says "Out of date" and its tooltip and accessible name give the same sentence
  /// as the render, where before it said only that the snapshot differed.
  @Test
  void theRowGivesTheSameSentenceAsTheRender() throws Exception {
    var both = PlanOutOfDate.of(true, "Older world snapshot", OLDER, "Older snapshot");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var list = new PlanList();
      list.outOfDate(id -> PLAN.equals(id) ? both : null);
      list.showRecords(
          new SiteArtifacts.Snapshot(
              List.of(
                  new SiteArtifacts.Plan(PLAN, Instant.parse("2026-12-10T20:36:00Z"), false, true)),
              List.of()),
          java.util.Map.of(),
          null,
          PLAN);
      var owner = (JList<?>) find(list);
      @SuppressWarnings("unchecked")
      var rows = (JList<Object>) owner;
      var row =
          rows.getCellRenderer()
              .getListCellRendererComponent(rows, rows.getModel().getElementAt(0), 0, false, false);
      String name = row.getAccessibleContext().getAccessibleName();
      assertTrue(name.endsWith(", " + PlanList.OUT_OF_DATE + ". " + both.sentence()), name);
    });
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
