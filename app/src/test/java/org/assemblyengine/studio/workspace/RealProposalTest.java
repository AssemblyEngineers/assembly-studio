package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A proposal against the pinned Engine and the test extension. The checkpoint keeps the Engine's
/// design cells, a saved edit shows the changed cells, and rejecting it restores the file.
class RealProposalTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path RUNTIME = TestEngine.earthworksRuntime();
  private static final Path AE = RUNTIME.resolve("ae");
  private static final Path SITE = ROOT.resolve("fixtures/test-extension/site");

  @TempDir Path temp;

  private static String copyInput(Path site, String directory) throws Exception {
    var source = FixtureSite.store(EarthworksSite.source()).resolve(directory);
    assertTrue(
        Files.isDirectory(source),
        "Build the Earthworks fixture with ./gradlew build fixtureSite: " + source);
    var input = EarthworksSite.inputFile(source);
    var target = Files.createDirectories(site.resolve(".ae").resolve(directory));
    Files.copy(input, target.resolve(input.getFileName()));
    return input.getFileName().toString().substring(0, 64);
  }

  @Test
  void anEditToThePieceShowsAsChangedCellsAndARejectPutsTheFileBack() throws Exception {
    var fixture = copyPieceSite(null);
    var piece = fixture.root().resolve("bay/piece.ae");
    var original = Files.readString(piece, StandardCharsets.UTF_8);
    var local = DemoSite.openWorld(WorldServeFixture.scope(AE, fixture.root()).inspection());
    var session = (LanguageServerSession) local.lsp();
    var view = openWorkspace(local);
    try {
      connectAndLower(session, fixture);
      awaitState(() -> proposals(view.proposals()).proposal() != null, "the proposal", 90);
      SwingUtilities.invokeAndWait(() -> view.run("checkpoint.save"));
      awaitState(
          () -> proposals(view.proposals()).proposal().manualCheckpoint(),
          "the checkpoint to save",
          90);

      // Extending the box adds two rows of five cells.
      var edited = original.replace("max = [6, 3, 8]", "max = [6, 3, 10]");
      assertFalse(original.equals(edited), "the fixture contains the original box");
      Files.writeString(piece, edited);
      SwingUtilities.invokeAndWait(() -> view.run("proposal.review"));
      awaitState(() -> refreshUntilCellsAreShown(view), "the changed cells", 90);
      assertChangedCells(view);

      SwingUtilities.invokeAndWait(() -> view.run("proposal.reject"));
      awaitState(() -> !view.proposals().isOpen(), "the reject", 90);
      assertEquals(original, Files.readString(piece, StandardCharsets.UTF_8));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  // Plants: a protection the solver asks for is left out of the review, or of what accepting
  // writes, or Undo Accept puts back only the solved file.
  @Test
  void aSolvesProtectionIsShownAndAcceptedWithItsSolvedFile() throws Exception {
    var original = "test_link a {\n  guard = { min = [10, 4, 2] max = [14, 6, 5] }\n}\n";
    var fixture = copyPieceSite(original);
    var links = fixture.root().resolve("bay/links.ae");
    var solved = fixture.root().resolve("bay/data/solved/a.solution");
    var local = DemoSite.openWorld(WorldServeFixture.scope(AE, fixture.root()).inspection());
    var session = (LanguageServerSession) local.lsp();
    var view = openWorkspace(local);
    try {
      connectAndLower(session, fixture);
      awaitState(() -> proposals(view.proposals()).proposal() != null, "the proposal", 90);
      var job = link(view, session);
      awaitState(() -> view.unavailableReason("job.preview-result") == null, "the preview", 90);
      SwingUtilities.invokeAndWait(() -> {
        proposals(view.proposals()).jobChoiceForTest(suggested -> Optional.of(job));
        view.run("job.preview-result");
      });
      awaitState(() -> view.unavailableReason("proposal.accept") == null, "the solve review", 90);

      var shown = onEdt(() -> designTexts(proposals(view.proposals()).pane().component()));
      assertTrue(shown.contains("protection a_guard {"), shown);
      assertTrue(shown.contains("allows = [a]"), shown);
      var boxes = onEdt(() -> view.view3dPane().proposedBoxesForTest());
      var outline = (Viewport.Outline) boxes.primitives().getFirst();
      assertEquals(new Workspace.Point(10, 4, 2), outline.minimum());
      assertEquals(new Workspace.Point(15, 7, 6), outline.maximum());
      assertEquals(original, Files.readString(links), "a review writes nothing");
      assertFalse(Files.exists(solved));

      SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
      awaitState(
          () -> Files.exists(solved) && view.unavailableReason("proposal.undo-accept") == null,
          "the accept",
          90);
      var accepted = Files.readString(links);
      assertTrue(accepted.startsWith(original), "the protection is added after the link");
      assertTrue(accepted.contains("protection a_guard {"), accepted);
      assertNull(onEdt(() -> view.view3dPane().proposedBoxesForTest()), "the review ended");

      SwingUtilities.invokeAndWait(() -> view.run("proposal.undo-accept"));
      awaitState(() -> !Files.exists(solved) && read(links).equals(original), "the undo", 90);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Solves link `a` with a job on `ae serve`, and waits for it to end.
  private static String link(WorkspaceView view, LanguageServerSession session) throws Exception {
    var jobs = new JobClient(ServeChannel.over(session));
    var target = new Target("bay/links.ae", new WorkspaceEdit.Position(0, 0), Optional.empty());
    var started = jobs.startForReview("fixture.test", "link", target).get(120, TimeUnit.SECONDS);
    var job = started.started().job();
    SwingUtilities.invokeAndWait(
        () -> view.proposals().jobStarted(job, "fixture.test", started.binding()));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (true) {
      try {
        jobs.result(job).get(30, TimeUnit.SECONDS);
        return job;
      } catch (ExecutionException running) {
        if (System.nanoTime() > deadline) throw running;
        Thread.sleep(50);
      }
    }
  }

  /// The text each design comparison of the review shows as the proposed file.
  private static String designTexts(Component root) {
    var text = new StringBuilder();
    if (root instanceof DiffView diff)
      for (var row : diff.diff().rows())
        if (row.afterNumber() > 0) text.append(row.text()).append('\n');
    if (root instanceof Container container)
      for (var child : container.getComponents()) text.append(designTexts(child));
    return text.toString();
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private record PieceSite(Path root, String snapshot, String registry) {}

  private PieceSite copyPieceSite(String links) throws Exception {
    assertTrue(Files.isExecutable(AE), "Build the pinned Engine runtime at " + AE);
    assertTrue(
        Files.isRegularFile(SITE.resolve("ae.lock")),
        "Build the test extension fixture at " + SITE);
    var site = temp.resolve("test-extension-site");
    var copy =
        new ProcessBuilder("cp", "-cR", SITE.toString(), site.toString()).inheritIO().start();
    assertEquals(0, copy.waitFor(), "cp -cR");
    var real = site.toRealPath();
    var snapshot = copyInput(real, "snapshots");
    var registry = copyInput(real, "registry");
    if (links != null) Files.writeString(real.resolve("links.ae"), links);
    return new PieceSite(WorldServeFixture.convert(AE, real), snapshot, registry);
  }

  private WorkspaceView openWorkspace(DemoSite local) throws Exception {
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    // The test supplies the service, so the workspace must not start one as well.
    preferences.setSiteTrust(local.root(), false);
    preferences.setEnginePath(AE);
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var view = WorkspaceView.of(local).changeTheme(theme -> {}).preferences(preferences).build();
      proposals(view.proposals()).confirmationForTest((plan, unsaved) -> true);
      proposals(view.proposals()).noticeForTest(text -> {});
      return view;
    });
  }

  private static void connectAndLower(LanguageServerSession session, PieceSite fixture)
      throws Exception {
    WorldServeFixture.scope(AE, fixture.root()).connect(session, Engine.of(AE));
    awaitState(
        () ->
            session.state() == LanguageServer.State.READY
                || session.state() == LanguageServer.State.PAUSED,
        "the service",
        90);
    session
        .setContext(
            LanguageContext.Change.select(fixture.snapshot()),
            LanguageContext.Change.select(fixture.registry()))
        .get(120, TimeUnit.SECONDS);

    var scene = new SceneClient(ServeChannel.over(session));
    var everything =
        new Span(
            new Point(-30_000_000L, -64, -30_000_000L), new Point(30_000_000L, 319, 30_000_000L));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    // A snapshot can be published before the engine can return its design cells. Keep the
    // potentially blocking service call off the event thread during that interval.
    ExecutionException latestFailure = null;
    while (System.nanoTime() < deadline) {
      awaitState(
          () -> session.elementsSnapshot().isPresent(),
          "the design to lower (element snapshot)",
          remainingSeconds(deadline));
      var snapshot = session.elementsSnapshot();
      if (snapshot.isEmpty()) continue;
      try {
        scene.designCells(snapshot.orElseThrow(), everything).get(30, TimeUnit.SECONDS);
        return;
      } catch (ExecutionException notYet) {
        latestFailure = notYet;
        Thread.sleep(25);
      }
    }
    throw new AssertionError("Timed out waiting for the design to lower", latestFailure);
  }

  private static int remainingSeconds(long deadline) {
    return (int) Math.max(1, TimeUnit.NANOSECONDS.toSeconds(deadline - System.nanoTime()));
  }

  private static boolean refreshUntilCellsAreShown(WorkspaceView view) {
    var review = proposals(view.proposals()).review();
    if (review != null && review.design().map(d -> !d.isEmpty()).orElse(false)) return true;
    if (view.unavailableReason("proposal.refresh") == null) view.run("proposal.refresh");
    return false;
  }

  private static void assertChangedCells(WorkspaceView view) throws Exception {
    var review = onEdt(() -> proposals(view.proposals()).review());
    var checkpoint = onEdt(() -> proposals(view.proposals()).proposal().checkpoint()).orElseThrow();
    assertTrue(checkpoint.hasDesignCells(), "the Engine's design cells were kept");
    assertFalse(checkpoint.designCells().orElseThrow().runs().isEmpty());
    assertEquals(List.of("bay/piece.ae"), review.files().stream().map(f -> f.path()).toList());
    var changed = review.design().orElseThrow().elements();
    assertEquals(List.of("bay.sample"), changed.stream().map(e -> e.name()).toList());
    assertEquals(10, changed.getFirst().cellsAdded());
  }
}
