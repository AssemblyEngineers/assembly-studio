package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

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
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A site folder replaced at the same path by a fresh copy, after an earlier session left a review
/// and an unfinished restore for the old files, on the real engine: Studio writes none of what it
/// remembers into the new files, closes the old review and says so once.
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
    var grade = site.resolve("grade.ae");
    var pristine = Files.readString(grade);

    // An earlier session: the area was at 5 to 11 when the review began, the agent moved it again,
    // and the undo that put 5 to 11 back was cut short by a crash.
    Files.writeString(
        grade,
        pristine.replace("min = [4, -64, 4]", "min = [5, -64, 4]").replace("[10, -56", "[11, -56"));
    var store =
        CheckpointStore.open(closedPreferences.checkpointsDirectory(), site, crashingWrites());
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
    var model = DemoSite.openLocal(site);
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
          return WorkspaceView.of(DemoSite.openLocal(site))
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
