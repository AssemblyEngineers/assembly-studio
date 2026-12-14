package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// An agent's edit to `grade.ae` on the Earthworks fixture, through the proposal path the agent
/// uses and the real engine: the review lists the change by address however the site stood before.
class RealAgentReviewTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  @TempDir Path temporary;

  private interface Condition {
    boolean ready() throws Exception;
  }

  private static void await(Condition condition, java.util.function.Supplier<String> message)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.get());
      Thread.sleep(20);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void anAgentsMoveOfTheAreaIsListedByAddressOnASiteThatNeedsASolve(Theme theme) throws Exception {
    review(theme, true, false);
  }

  @Test
  void anAgentsMoveOfTheAreaIsListedByAddressOnASolvedSite() throws Exception {
    review(Theme.DARK, false, false);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aConflictComparesTheAgentsSavedGeometryRatherThanTheBuildersOpenGeometry(Theme theme)
      throws Exception {
    review(theme, true, true);
  }

  private static String changedFilesCheck(java.awt.Component root) {
    String text =
        root instanceof javax.swing.text.JTextComponent field
            ? field.getText()
            : root instanceof javax.swing.JLabel label ? label.getText() : null;
    if (root.isVisible() && text != null && text.contains("in the changed files")) return text;
    if (root instanceof java.awt.Container container)
      for (var child : container.getComponents()) {
        var found = changedFilesCheck(child);
        if (found != null) return found;
      }
    return null;
  }

  private void review(Theme theme, boolean needsSolveFirst, boolean conflict) throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to review an agent's change");
    var site = temporary.resolve("site");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    site = site.toRealPath();
    var grade = site.resolve("grade.ae");
    String text = Files.readString(grade);
    if (needsSolveFirst) {
      text = text.replace("max = [10, -56, 10]", "max = [11, -56, 10]");
      Files.writeString(grade, text);
    }
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var model = DemoSite.openLocal(site);
    var engine = (LanguageServerSession) model.lsp();
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          return new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      await(
          () ->
              engine.elements().stream().anyMatch(e -> e.name().equals("grade"))
                  && engine.elementsSnapshot().isPresent()
                  && !engine.checkingDesign(),
          () -> "The engine did not publish grade: " + engine.state() + engine.diagnostics());
      // The file is open in the editor, as it is when a builder asks an agent to change it.
      edt(() -> {
        view.editorPanel().open(Path.of("grade.ae"), 1, 1);
        return null;
      });
      await(
          () -> engine.elementsSnapshot().isPresent() && !engine.checkingDesign(),
          () -> "The engine did not settle with the file open");
      await(
          () -> edt(() -> view.proposals().agentTurnUnavailableReason()) == null,
          () -> "The workspace never allowed an agent turn");
      var turn = edt(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
      String ownEdits = text.replace("min = [4, -64, 4]", "min = [7, -64, 4]");
      if (conflict)
        SwingUtilities.invokeAndWait(
            () -> ExtensionUiFixture.currentEditor(view.editorPanel()).setText(ownEdits));
      // The agent writes the file itself, as the real one does.
      String savedByAgent =
          text.replace("min = [4, -64, 4]", "min = [5, -64, 4]")
              .replace(
                  needsSolveFirst ? "max = [11, -56, 10]" : "max = [10, -56, 10]",
                  needsSolveFirst ? "max = [12, -56, 10]" : "max = [11, -56, 10]");
      Files.writeString(grade, savedByAgent);
      edt(() -> view.proposals().finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
      await(
          () -> !edt(() -> view.proposals().addressChangesForTest()).isEmpty(),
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
          edt(() -> view.proposals().addressChangesForTest()).stream()
              .map(change -> change.sentence())
              .toList();
      var pane = view.view3dPane();
      await(
          () -> edt(() -> pane.comparisonShowing() && !pane.reviewMarksForTest(true).isEmpty()),
          () -> "The review's two views carry no outlines");
      var was = edt(() -> pane.reviewMarksForTest(true));
      var is = edt(() -> pane.reviewMarksForTest(false));
      assertEquals(4, was.getFirst().min().x(), "dashed outline where the area was");
      assertEquals(5, is.getFirst().min().x(), "solid outline where the area is");
      for (String side : List.of("reviewBeforeCanvas", "reviewAfterCanvas")) {
        assertEquals(
            "Area 1",
            edt(() -> named(pane, side).getAccessibleContext().getAccessibleDescription()));
      }
      assertEquals(
          List.of(
              needsSolveFirst
                  ? "Area 1 moved 1 block east (min 4 → 5, max 11 → 12)"
                  : "Area 1 moved 1 block east (min 4 → 5, max 10 → 11)"),
          sentences);
      if (conflict) {
        assertEquals(ownEdits, edt(() -> view.editorPanel().currentText()));
        assertEquals(savedByAgent, Files.readString(grade));
        var note = (javax.swing.text.JTextComponent) edt(() -> named(view, "agentEditConflict"));
        assertTrue(
            edt(() ->
                note.isVisible()
                    && note.getText()
                        .startsWith("You changed grade.ae while the agent was working.")));
        for (String action :
            List.of(
                "proposal.accept-file",
                "proposal.reject-file",
                "proposal.accept",
                "proposal.reject")) {
          assertEquals(
              "Resolve the file with both your edits and the agent’s changes first.",
              edt(() -> view.unavailableReason(action)));
        }
        assertFalse(edt(() -> named(view, "agentCellResult").isVisible()));
      } else if (needsSolveFirst) {
        // The change leaves the solve pending. The review counts that as a step, not a finding.
        await(
            () -> edt(() -> changedFilesCheck(view)) != null,
            () -> "The review never said what the check found in the changed files");
        assertEquals("1 needs solve in the changed files.", edt(() -> changedFilesCheck(view)));
        assertEquals(
            "Findings",
            edt(() ->
                ((javax.swing.JTabbedPane) ExtensionUiFixture.named(view, "reviewTabs"))
                    .getTitleAt(2)),
            "a pending solve is listed on the tab but not counted as a finding");
      }
      if (!conflict)
        await(
            () -> edt(() -> named(view, "agentCellResult").isVisible()),
            () -> "Review did not identify the pending solve: " + engine.diagnostics());
      // The views draw when painted, so a first picture starts them and the second shows them.
      var size = new java.awt.Dimension(1440, 900);
      ReviewScreenshotTest.shoot("agent-review-real-warmup", theme, view, size);
      await(
          () -> {
            edt(() -> {
              view.repaint();
              return null;
            });
            return edt(pane::comparisonDrawn);
          },
          () -> "The two views never drew");
      ReviewScreenshotTest.shoot(
          "agent-review-real-"
              + (conflict ? "conflict" : needsSolveFirst ? "needs-solve" : "solved"),
          theme,
          view,
          size);
      edt(() -> {
        var address = named(view, "agentAddressSection");
        var checkpoint = named(view, "agentApplied");
        assertTrue(
            DockAreaTest.boundsIn(address, view).getMaxY()
                <= DockAreaTest.boundsIn(checkpoint, view).getMinY(),
            "the address precedes checkpoint housekeeping");
        assertEquals(
            conflict ? "Cell counts are not known yet" : "Cells pending a solve",
            ((javax.swing.JLabel) named(pane, "reviewCellResult")).getText());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }
}
