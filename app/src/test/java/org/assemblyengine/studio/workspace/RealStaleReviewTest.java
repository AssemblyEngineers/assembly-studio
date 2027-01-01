package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Reviews of what has gone stale, on the real engine. A site folder replaced at the same path by a
/// fresh copy, after an earlier session left a review and an unfinished restore for the old files:
/// Studio writes none of what it remembers into the new files, closes the old review and says so
/// once. And the review of solves that were out of date, whose design edits it shows and accepts.
class RealStaleReviewTest {
  private static final String CLOSED =
      "This site’s files changed outside Studio; earlier reviews for it were closed.";
  @TempDir Path temporary;

  @Test
  void aFreshCopyAtTheSamePathIsNeverGivenTheOldSessionsFiles() throws Exception {
    var fixture = EarthworksSite.copyTo(temporary.resolve("journey-site"));
    var site = fixture.site();
    var state = Files.createDirectories(temporary.resolve("state"));
    var closedPreferences = new StudioPreferences(state.resolve("preferences.properties"));
    var model = EarthworksWorkspaceFixture.world(fixture);
    var world = model.world().orElseThrow().format();
    var grade = site.resolve("bay/grade.ae");
    var pristine = Files.readString(grade);

    // An earlier session: the area was at 5 to 11 when the review began, the agent moved it again,
    // and the undo that put 5 to 11 back was cut short by a crash.
    Files.writeString(
        grade,
        pristine.replace("min = [4, -64, 4]", "min = [5, -64, 4]").replace("[10, -56", "[11, -56"));
    var store =
        CheckpointStore.open(closedPreferences.checkpointsDirectory(), world, crashingWrites());
    var checkpoint = store.create(Optional.empty());
    Files.writeString(grade, Files.readString(grade).replace("[5, -64, 4]", "[6, -64, 4]"));
    try {
      store.restore();
      Assertions.fail("The restore was meant to crash.");
    } catch (IOException crash) {
      // As a killed process leaves it: the journal stays.
    }
    Files.writeString(
        store.directory().resolve("proposal.json"),
        "{\"open\":true,\"checkpoint\":"
            + checkpoint.id()
            + ",\"undo\":false,\"prior_undo\":false,\"accepted_solve\":[],\"manual\":false,"
            + "\"agent\":true,\"decisions\":{}}\n");
    assertTrue(Files.exists(store.directory().resolve("restore.json")));

    // The folder is replaced by a pristine copy at the same path.
    Files.writeString(grade, pristine);
    var preferences = fixture.preferences(state);
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model).changeTheme(t -> {}).preferences(preferences).build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (!edt(() -> statusText(view)).contains(CLOSED)) {
        if (System.nanoTime() > deadline)
          fail("Studio didn’t say the review was closed: " + edt(() -> statusText(view)));
        Thread.sleep(20);
      }
      assertEquals(pristine, Files.readString(grade), "nothing remembered was written");
      assertFalse(Files.exists(store.directory().resolve("restore.json")));
      assertFalse(edt(() -> view.proposals().isOpen()), "the old review is closed");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
    // A second window on the same files says nothing more.
    var again =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(DemoSite.openWorld(model.world().orElseThrow()))
              .changeTheme(t -> {})
              .preferences(preferences)
              .build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(again);
      Thread.sleep(500);
      assertFalse(edt(() -> statusText(again)).contains(CLOSED), "it is said once");
      assertEquals(pristine, Files.readString(grade));
    } finally {
      SwingUtilities.invokeAndWait(again::dispose);
    }
  }

  // Plants: a review set of `ae solve --stale` leaves the protection one of its solves asks for
  // out of the review, or out of what accepting writes.
  @Test
  void anOutOfDateSolvesProtectionIsShownWithItsElementAndAcceptedWithItsSolvedFile()
      throws Exception {
    var ae = LinkSite.runtime().resolve("ae").toAbsolutePath().normalize();
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var original = "test_link a {\n  guard = { min = [10, 4, 2] max = [14, 6, 5] }\n}\n";
    var site = LinkSite.create(temporary.resolve("guarded"), original);
    var links = site.resolve("bay/links.ae");
    var solved = site.resolve("bay/data/solved/a.solution");

    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("fixture.test")).substring(7) + ".decision"),
        "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    WorldServeFixture.convert(ae, site);
    var model = DemoSite.openWorld(WorldServeFixture.scope(ae, site).inspection());
    var engine = (LanguageServerSession) model.lsp();
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model).changeTheme(t -> {}).preferences(preferences).build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      await(
          "start the engine",
          () ->
              engine.state() == LanguageServer.State.READY
                  || engine.state() == LanguageServer.State.PAUSED);
      engine
          .setContext(
              LanguageContext.Change.select(LinkSite.SNAPSHOT.substring(0, 12)),
              LanguageContext.Change.select(LinkSite.REGISTRY.substring(0, 12)))
          .get(60, TimeUnit.SECONDS);
      await(
          "list the link as out of date",
          () ->
              engine.diagnostics().stream().anyMatch(d -> SolveStanding.of(d).needed())
                  && edt(() -> view.unavailableReason("solve.out-of-date")) == null);
      SwingUtilities.invokeAndWait(() -> view.run("solve.out-of-date"));
      SolvePreviewSteps.start(view);
      await(
          "open the set for review",
          () -> edt(() -> view.unavailableReason("proposal.accept")) == null);

      var shown = edt(() -> texts(proposals(view.proposals()).pane().component()));
      assertTrue(shown.contains("1. bay.a\n"), shown);
      assertTrue(shown.contains("protection a_guard {"), shown);
      var boxes = edt(() -> view.view3dPane().proposedBoxesForTest());
      assertTrue(
          boxes.primitives().stream()
              .anyMatch(each ->
                  each instanceof Viewport.Label label
                      && label.text().equals("protection a_guard")),
          boxes.toString());
      assertEquals(original, Files.readString(links), "a review writes nothing");
      assertFalse(Files.exists(solved));

      SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
      await("accept the set", () -> edt(() -> statusText(view)).contains("Solve accepted."));
      assertTrue(Files.isRegularFile(solved));
      assertTrue(Files.readString(links).contains("protection a_guard {"));
      assertNull(edt(() -> view.view3dPane().proposedBoxesForTest()), "the review ended");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private interface Condition {
    boolean holds() throws Exception;
  }

  private static void await(String stage, Condition condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (!condition.holds()) {
      if (System.nanoTime() > deadline) fail("Timed out waiting to " + stage + ".");
      Thread.sleep(20);
    }
  }

  /// The labels of the review, and the text each of its design comparisons shows as proposed.
  private static String texts(Component root) {
    var text = new StringBuilder();
    if (root instanceof JLabel label && label.getText() != null)
      text.append(label.getText()).append('\n');
    if (root instanceof DiffView diff)
      for (var row : diff.diff().rows())
        if (row.afterNumber() > 0) text.append(row.text()).append('\n');
    if (root instanceof Container container)
      for (var child : container.getComponents()) text.append(texts(child));
    return text.toString();
  }

  private static FileWrites crashingWrites() {
    return new FileWrites() {
      @Override
      public void put(SitePath.Observation source, Path target) throws IOException {
        throw new IOException("crash");
      }

      @Override
      public void delete(Path target) throws IOException {
        throw new IOException("crash");
      }
    };
  }

  private static String statusText(WorkspaceView view) {
    var text = new StringBuilder();
    texts(view.statusBar(), text);
    return text.toString();
  }

  private static void texts(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null) text.append(label.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) texts(child, text);
  }
}
