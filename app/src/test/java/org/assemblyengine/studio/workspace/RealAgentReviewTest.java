package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// An agent's edit to `grade.ae` on the Earthworks fixture, through the proposal path the agent
/// uses and the real engine: the review lists the change by address however the site stood before.
class RealAgentReviewTest {
  private static final Path GRADE = Path.of("grade.ae");
  private static final Dimension WINDOW = new Dimension(1440, 900);

  private enum ReviewScenario {
    SOLVED(10, "solved", "Area 1 moved 1 block east (min 4 → 5, max 10 → 11)"),
    NEEDS_SOLVE(11, "needs-solve", "Area 1 moved 1 block east (min 4 → 5, max 11 → 12)"),
    CONFLICT(11, "conflict", "Area 1 moved 1 block east (min 4 → 5, max 11 → 12)");

    final int initialEast;
    final String screenshot;
    final String addressChange;

    ReviewScenario(int initialEast, String screenshot, String addressChange) {
      this.initialEast = initialEast;
      this.screenshot = screenshot;
      this.addressChange = addressChange;
    }

    String initialSource(String source) {
      return source.replace("max = [10, -56, 10]", maxAt(initialEast));
    }

    String agentEdit(String source) {
      return source
          .replace("min = [4, -64, 4]", "min = [5, -64, 4]")
          .replace(maxAt(initialEast), maxAt(initialEast + 1));
    }

    private static String maxAt(int east) {
      return "max = [" + east + ", -56, 10]";
    }
  }

  @TempDir Path temporary;

  private interface Condition {
    boolean ready() throws Exception;
  }

  private static void await(Condition condition, Supplier<String> message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.get());
      Thread.sleep(20);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void anAgentsMoveOfTheAreaIsListedByAddressOnASiteThatNeedsASolve(Theme theme) throws Exception {
    review(theme, ReviewScenario.NEEDS_SOLVE);
  }

  @Test
  void anAgentsMoveOfTheAreaIsListedByAddressOnASolvedSite() throws Exception {
    review(Theme.DARK, ReviewScenario.SOLVED);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aConflictComparesTheAgentsSavedGeometryRatherThanTheBuildersOpenGeometry(Theme theme)
      throws Exception {
    review(theme, ReviewScenario.CONFLICT);
  }

  private static String changedFilesCheck(Component root) {
    String text =
        root instanceof JTextComponent field
            ? field.getText()
            : root instanceof JLabel label ? label.getText() : null;
    if (root.isVisible() && text != null && text.contains("in the changed files")) return text;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = changedFilesCheck(child);
        if (found != null) return found;
      }
    return null;
  }

  private void review(Theme theme, ReviewScenario scenario) throws Exception {
    var fixture = EarthworksSite.copyTo(temporary.resolve("site"));
    var grade = fixture.site().resolve(GRADE);
    var original = scenario.initialSource(Files.readString(grade));
    if (scenario != ReviewScenario.SOLVED) Files.writeString(grade, original);

    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var preferences = fixture.preferences(temporary.resolve("state"));
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          return WorkspaceView.of(model).changeTheme(t -> {}).preferences(preferences).build();
        });
    try {
      openGradeForAgent(view, engine);
      // A turn goes ahead after four seconds without the addresses this test compares.
      SwingUtilities.invokeAndWait(
          () -> proposals(view.proposals()).addressCaptureLimitForTest(Duration.ofMinutes(1)));
      var turn = edt(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
      var builderEdit = original.replace("min = [4, -64, 4]", "min = [7, -64, 4]");
      // Prepare the turn first so only the later builder edit conflicts with the agent's write.
      if (scenario == ReviewScenario.CONFLICT)
        SwingUtilities.invokeAndWait(
            () -> ExtensionUiFixture.currentEditor(view.editorPanel()).setText(builderEdit));
      var agentEdit = scenario.agentEdit(original);
      Files.writeString(grade, agentEdit);
      edt(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);

      assertAddressComparison(view, engine, scenario);
      if (scenario == ReviewScenario.CONFLICT) {
        assertConflictHoldsDecisions(view, grade, builderEdit, agentEdit);
      } else {
        if (scenario == ReviewScenario.NEEDS_SOLVE) assertPendingSolveIsNotAFinding(view);
        await(
            () -> edt(() -> named(view, "agentCellResult").isVisible()),
            () -> "Review did not identify the pending solve: " + engine.diagnostics());
      }
      captureComparison(view, theme, scenario);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void openGradeForAgent(WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    await(
        () ->
            engine.elements().stream().anyMatch(e -> e.name().equals("grade"))
                && engine.elementsSnapshot().isPresent()
                && !engine.checkingDesign(),
        () -> "The engine did not publish grade: " + engine.state() + engine.diagnostics());
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(GRADE, 1, 1));
    await(
        () -> engine.elementsSnapshot().isPresent() && !engine.checkingDesign(),
        () -> "The engine did not settle with the file open");
    SwingTestSignals.awaitState(
        () -> proposals(view.proposals()).agentTurnUnavailableReason() == null,
        "the workspace to allow an agent turn",
        60);
  }

  private static void assertAddressComparison(
      WorkspaceView view, LanguageServerSession engine, ReviewScenario scenario) throws Exception {
    await(
        () -> !edt(() -> proposals(view.proposals()).addressChangesForTest()).isEmpty(),
        () ->
            "No address lines: current="
                + engine.designCurrent()
                + " check="
                + engine.completedDesignCheck()
                + " elementVersions="
                + engine.elementVersions()
                + " fileVersions="
                + engine.fileVersions()
                + " stale="
                + engine.elementsStale()
                + " checking="
                + engine.checkingDesign()
                + " state="
                + engine.state()
                + " snapshot="
                + engine.elementsSnapshot()
                + " diagnostics="
                + engine.diagnostics());
    var sentences =
        edt(() -> proposals(view.proposals()).addressChangesForTest()).stream()
            .map(change -> change.sentence())
            .toList();
    var pane = view.view3dPane();
    await(
        () -> edt(() -> pane.comparisonShowing() && !pane.reviewMarksForTest(true).isEmpty()),
        () -> "The review carries no outlines");
    var was = edt(() -> pane.reviewMarksForTest(true));
    var is = edt(() -> pane.reviewMarksForTest(false));
    assertEquals(4, was.getFirst().min().x(), "dashed outline where the area was");
    assertEquals(5, is.getFirst().min().x(), "solid outline where the area is");
    assertEquals(
        "Area 1",
        edt(() -> named(pane, "reviewCanvas").getAccessibleContext().getAccessibleDescription()));
    assertEquals(List.of(scenario.addressChange), sentences);
  }

  private static void assertConflictHoldsDecisions(
      WorkspaceView view, Path grade, String builderEdit, String agentEdit) throws Exception {
    assertEquals(builderEdit, edt(() -> view.editorPanel().currentText()));
    assertEquals(agentEdit, Files.readString(grade));
    var note = (JTextComponent) edt(() -> named(view, "agentEditConflict"));
    assertTrue(
        edt(() ->
            note.isVisible()
                && note.getText().startsWith("You changed grade.ae while the agent was working.")));
    for (String action :
        List.of(
            "proposal.accept-file", "proposal.reject-file", "proposal.accept", "proposal.reject")) {
      assertEquals(
          "Resolve the file with both your edits and the agent’s changes first.",
          edt(() -> view.unavailableReason(action)));
    }
    assertFalse(edt(() -> named(view, "agentCellResult").isVisible()));
  }

  private static void assertPendingSolveIsNotAFinding(WorkspaceView view) throws Exception {
    // The change leaves the solve pending. The review counts that as a step, not a finding.
    await(
        () -> edt(() -> changedFilesCheck(view)) != null,
        () -> "The review never said what the check found in the changed files");
    assertEquals(
        "1 element needs a solve in the changed files.", edt(() -> changedFilesCheck(view)));
    assertEquals(
        "Findings",
        edt(() -> ((JTabbedPane) named(view, "reviewTabs")).getTitleAt(2)),
        "a pending solve is listed on the tab but not counted as a finding");
  }

  private static void captureComparison(WorkspaceView view, Theme theme, ReviewScenario scenario)
      throws Exception {
    var pane = view.view3dPane();
    // The comparison draws when painted. Warm it up before capturing the two views.
    ReviewScreenshotTest.shoot("agent-review-real-warmup", theme, view, WINDOW);
    SwingTestSignals.awaitState(
        () -> {
          view.repaint();
          return pane.comparisonDrawn();
        },
        "both views to draw",
        60);
    var cells =
        scenario == ReviewScenario.CONFLICT
            ? "Cell counts are not known yet"
            : "Cells pending a solve";
    SwingTestSignals.awaitState(
        () -> cells.equals(((JLabel) named(pane, "reviewCellResult")).getText()), cells, 60);
    ReviewScreenshotTest.shoot("agent-review-real-" + scenario.screenshot, theme, view, WINDOW);
    edt(() -> {
      var address = named(view, "agentAddressSection");
      var checkpoint = named(view, "agentApplied");
      assertTrue(
          DockAreaTest.boundsIn(address, view).getMaxY()
              <= DockAreaTest.boundsIn(checkpoint, view).getMinY(),
          "the address precedes checkpoint housekeeping");
      assertEquals(cells, ((JLabel) named(pane, "reviewCellResult")).getText());
      return null;
    });
  }
}
