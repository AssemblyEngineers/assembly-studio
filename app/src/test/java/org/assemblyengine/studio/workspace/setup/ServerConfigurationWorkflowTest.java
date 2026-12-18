package org.assemblyengine.studio.workspace.setup;

import static org.assemblyengine.studio.WorkspaceTestSupport.component;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.ListDataEvent;
import javax.swing.event.ListDataListener;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.assemblyengine.studio.contracts.ServerKey;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.ServerChoices;
import org.assemblyengine.studio.workspace.command.ServerInputs;
import org.assemblyengine.studio.workspace.command.SiteServerChoice;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServerConfigurationWorkflowTest {
  @TempDir Path temp;

  private record ProposedEdit(ServersFile.Plan plan, Runnable onWritten) {}

  private record OfferedServer(Path file, String name) {}

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void addingFirstServerOffersItOnlyAfterTheReviewedFileIsWrittenAndReloaded() throws Exception {
    Path root = temp.toRealPath();
    Path site = Files.createDirectory(root.resolve("site"));
    Path settings = Files.createDirectory(root.resolve("settings"));
    Path file = settings.resolve("servers.json");
    var proposed = new CompletableFuture<ProposedEdit>();
    var offered = new CompletableFuture<OfferedServer>();
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      var form = new ServerConfigurationPanel(null);
      panel.set(form);
      form.onUsed(
          site,
          (path, server, answer) -> {
            offered.complete(new OfferedServer(path, server.name()));
            answer.accept(SiteServerChoice.Outcome.USED);
          });
      form.editing((parent, source, mode, selected, newSite, written) -> {
        assertEquals(ServerEditPanel.Mode.ADD_SERVER, mode);
        assertEquals(file, source.path());
        assertEquals(site.toString(), newSite);
        proposed.complete(
            new ProposedEdit(
                source.add(
                    new Server("sandbox", 25565, true, List.of(newSite), new ServerKey("a"))),
                written));
        return null;
      });
      form.recover(new ServerInputs.Recovery(null, ServerChoices.Trouble.NO_FILE), site, settings);
    });
    try {
      var review = proposed.get(5, TimeUnit.SECONDS);
      assertTrue(review.plan().valid(), () -> review.plan().problems().toString());
      assertFalse(Files.exists(file));
      assertFalse(offered.isDone());

      review.plan().write();
      SwingUtilities.invokeAndWait(review.onWritten());

      assertEquals(new OfferedServer(file, "sandbox"), offered.get(5, TimeUnit.SECONDS));
      assertEquals(
          List.of(site.toString()), ServerConfiguration.read(file).servers().getFirst().sites());
    } finally {
      SwingUtilities.invokeAndWait(panel.get()::close);
    }
  }

  @Test
  void aCancelledReadCannotReplaceTheNewerLoadedPathOrServer() throws Exception {
    Path root = temp.toRealPath();
    Path oldFile = Files.writeString(root.resolve("old.json"), "{}");
    Path newFile = Files.writeString(root.resolve("new.json"), "{}");
    var reading = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var oldFinished = new CountDownLatch(1);
    var loaded = new CountDownLatch(1);
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      var form =
          new ServerConfigurationPanel(
              path -> {
                if (path.equals(oldFile)) {
                  reading.countDown();
                  awaitDespiteCancellation(release);
                  oldFinished.countDown();
                  return configuration("old");
                }
                assertEquals(newFile, path);
                return configuration("current");
              },
              null,
              null);
      panel.set(form);
      watchForServer(form, "current", loaded);
      form.inspect(oldFile);
    });
    try {
      assertTrue(reading.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> panel.get().inspect(newFile));
      assertTrue(loaded.await(5, TimeUnit.SECONDS));
      release.countDown();
      assertTrue(oldFinished.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(newFile.toString(), component(panel.get(), JTextField.class).getText());
        var model = component(panel.get(), JList.class).getModel();
        assertEquals(1, model.getSize());
        assertEquals("current", ((Server) model.getElementAt(0)).name());
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(panel.get()::close);
    }
  }

  private static void watchForServer(
      ServerConfigurationPanel panel, String name, CountDownLatch loaded) {
    var model = component(panel, JList.class).getModel();
    model.addListDataListener(
        new ListDataListener() {
          public void intervalAdded(ListDataEvent event) {
            var added = (Server) model.getElementAt(event.getIndex0());
            if (added.name().equals(name)) loaded.countDown();
          }

          public void intervalRemoved(ListDataEvent event) {}

          public void contentsChanged(ListDataEvent event) {}
        });
  }

  private static ServerConfiguration configuration(String name) {
    return new ServerConfiguration(
        List.of(new Server(name, 25565, true, List.of("/site"), new ServerKey("a"))));
  }

  private static void awaitDespiteCancellation(CountDownLatch release) {
    boolean interrupted = false;
    while (true) {
      try {
        assertTrue(release.await(5, TimeUnit.SECONDS));
        break;
      } catch (InterruptedException e) {
        interrupted = true;
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
  }
}
