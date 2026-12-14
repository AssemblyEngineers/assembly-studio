package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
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
  private static final Path EARTHWORKS =
      Path.of(
          System.getenv()
              .getOrDefault(
                  "AE_EARTHWORKS_FIXTURE",
                  ROOT.resolve("../assembly-earthworks/build/fixture").toString()));

  @TempDir Path temp;

  private static String copyInput(Path site, String directory) throws Exception {
    var source = EARTHWORKS.resolve(".ae").resolve(directory);
    assertTrue(
        Files.isDirectory(source),
        "Build the Earthworks fixture with ./gradlew build fixtureSite: " + source);
    try (var files = Files.list(source)) {
      var inputs =
          files.filter(p -> p.getFileName().toString().matches("[0-9a-f]{64}\\.json")).toList();
      assertEquals(1, inputs.size(), "Expected one " + directory + " input");
      var target = Files.createDirectories(site.resolve(".ae").resolve(directory));
      Files.copy(inputs.getFirst(), target.resolve(inputs.getFirst().getFileName()));
      return inputs.getFirst().getFileName().toString().substring(0, 64);
    }
  }

  @Test
  void anEditToThePieceShowsAsChangedCellsAndARejectPutsTheFileBack() throws Exception {
    var fixture = copyPieceSite();
    var piece = fixture.root().resolve("piece.ae");
    var original = Files.readString(piece, StandardCharsets.UTF_8);
    var local = DemoSite.openLocal(fixture.root());
    var session = (LanguageServerSession) local.lsp();
    var view = openWorkspace(local);
    try {
      connectAndLower(session, fixture);
      awaitState(() -> view.proposals().proposal() != null, "the proposal", 90);
      SwingUtilities.invokeAndWait(() -> view.run("checkpoint.save"));
      awaitState(
          () -> view.proposals().proposal().manualCheckpoint(), "the checkpoint to save", 90);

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

  private record PieceSite(Path root, String snapshot, String registry) {}

  private PieceSite copyPieceSite() throws Exception {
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
    return new PieceSite(real, snapshot, registry);
  }

  private WorkspaceView openWorkspace(DemoSite local) throws Exception {
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    // The test supplies the service, so the workspace must not start one as well.
    preferences.setSiteTrust(local.root(), false);
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(local, path -> {}, theme -> {}, null, preferences);
      view.proposals().confirmationForTest((plan, unsaved) -> true);
      view.proposals().noticeForTest(text -> {});
      return view;
    });
  }

  private static void connectAndLower(LanguageServerSession session, PieceSite fixture)
      throws Exception {
    session.connect(List.of(AE.toString(), "serve"), fixture.root());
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
    var review = view.proposals().review();
    if (review != null && review.design().map(d -> !d.isEmpty()).orElse(false)) return true;
    if (view.unavailableReason("proposal.refresh") == null) view.run("proposal.refresh");
    return false;
  }

  private static void assertChangedCells(WorkspaceView view) throws Exception {
    var review = onEdt(() -> view.proposals().review());
    var checkpoint = onEdt(() -> view.proposals().proposal().checkpoint()).orElseThrow();
    assertTrue(checkpoint.hasDesignCells(), "the Engine's design cells were kept");
    assertFalse(checkpoint.designCells().orElseThrow().runs().isEmpty());
    assertEquals(List.of("piece.ae"), review.files().stream().map(f -> f.path()).toList());
    var changed = review.design().orElseThrow().elements();
    assertEquals(List.of("sample"), changed.stream().map(e -> e.name()).toList());
    assertEquals(10, changed.getFirst().cellsAdded());
  }
}
