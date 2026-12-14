package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A site folder replaced at the same path by a fresh copy, after an earlier session left a review
/// and an unfinished restore for the old files, on the real engine: Studio writes none of what it
/// remembers into the new files, closes the old review and says so once.
class RealStaleReviewTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String CLOSED =
      "This site's files changed outside Studio; earlier reviews for it were closed.";
  @TempDir Path temporary;

  @Test
  void aFreshCopyAtTheSamePathIsNeverGivenTheOldSessionsFiles() throws Exception {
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
        "Build the Earthworks fixture using its pinned engine to open a site");
    var folder = temporary.resolve("journey-site");
    var state = Files.createDirectories(temporary.resolve("state"));
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    copy(fixture, folder);
    final var site = folder.toRealPath();
    var grade = site.resolve("grade.ae");
    var pristine = Files.readString(grade);

    // An earlier session: the area was at 5 to 11 when the review began, the agent moved it again,
    // and the undo that put 5 to 11 back was cut short by a crash.
    Files.writeString(
        grade,
        pristine.replace("min = [4, -64, 4]", "min = [5, -64, 4]").replace("[10, -56", "[11, -56"));
    var store = CheckpointStore.open(preferences.checkpointsDirectory(), site, crashingWrites());
    var checkpoint = store.create(Optional.empty());
    Files.writeString(grade, Files.readString(grade).replace("[5, -64, 4]", "[6, -64, 4]"));
    try {
      store.restore();
      org.junit.jupiter.api.Assertions.fail("The restore was meant to crash.");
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
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    var model = DemoSite.openLocal(site);
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (!edt(() -> statusText(view)).contains(CLOSED)) {
        if (System.nanoTime() > deadline)
          fail("Studio did not say the review was closed: " + edt(() -> statusText(view)));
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
          return new WorkspaceView(
              DemoSite.openLocal(site), path -> {}, t -> {}, null, preferences);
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

  private static void copy(Path from, Path to) throws IOException {
    try (var files = Files.walk(from)) {
      for (var file : files.toList()) {
        var relative = from.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = to.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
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
