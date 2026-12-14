package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The first-use journey against the pinned engine: a block typed into `site.ae` is refused before
/// any save, the finding moves it to the design file the engine names, saving the typed edits with
/// it once the builder agrees, and the engine reads the new file while it keeps running.
class RealNewDesignFileTest {
  private static final Path AE = TestEngine.runtime().resolve("ae");
  private static final String SITE =
      """
      site sample {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [790, 60, 790]
          max = [850, 80, 850]
        }
        uses = []
      }
      """;
  private static final String PLATFORM =
      """
      cells platform {
        box = {
          min = [800, 64, 800]
          max = [808, 64, 808]
        }
        block = "minecraft:stone"
      }
      """;
  // site.ae as the builder left it: their own edit kept, the block gone.
  private static final String KEPT = "# Built in stone\n" + SITE;
  @TempDir Path root;

  @Test
  void aBlockRefusedInSiteAeMovesToANewDesignFileTheRunningEngineReads() throws Exception {
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    root = root.toRealPath();
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    Files.writeString(root.resolve("site.ae"), SITE);
    var site = DemoSite.openLocal(root);
    var session = (LanguageServerSession) site.lsp();
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new WorkspaceView(site);
    });
    try {
      WorkspaceTestSupport.awaitLoaded(view[0]);
      session.connect(List.of(AE.toString(), "serve"), root);
      // The builder types the block into site.ae and has not saved it.
      SwingUtilities.invokeAndWait(() -> view[0].editorPanel().open(Path.of("site.ae")));
      long opened = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
      var tab = new String[1];
      do {
        Thread.sleep(20);
        SwingUtilities.invokeAndWait(() -> tab[0] = view[0].caretPlace());
      } while (!tab[0].startsWith("site.ae:") && System.nanoTime() < opened);
      SwingUtilities.invokeAndWait(() -> {
        var area = view[0].editorPanel().selectedEditor().area();
        area.insert("# Built in stone\n", 0);
        area.append("\n" + PLATFORM);
      });
      await(
          session,
          () ->
              session.diagnostics().stream()
                  .anyMatch(d -> d.code().equals("AE2002") && d.file().equals("site.ae")));
      var refused =
          session.diagnostics().stream()
              .filter(d -> d.code().equals("AE2002"))
              .findFirst()
              .orElseThrow();
      assertEquals("not_accepted", refused.cause());
      long connection = session.connectionGeneration();

      // The finding's own repair names the file and moves the block there, as its step says.
      SwingUtilities.invokeAndWait(() -> {
        view[0].moveBlockAskForTest((request, blocked, io, mover) -> {
          assertEquals("platform.ae", request.suggested());
          // The dialog says the edits are saved with the move, and nothing is made yet.
          assertEquals(
              "site.ae has unsaved edits. Moving the block saves both files, so those"
                  + " edits are saved too.",
              request.unsaved());
          assertFalse(Files.exists(root.resolve("platform.ae")));
          var dialog =
              NewDesignFileDialog.moveScaffold(
                  site.root(),
                  request.suggested(),
                  request.existing(),
                  request.unsaved(),
                  request.problem(),
                  blocked,
                  io,
                  mover);
          assertEquals("Save and move", dialog.primaryButton().getText());
          dialog.primaryButton().doClick();
        });
        view[0].doLayout();
        var repair =
            (javax.swing.JButton)
                ExtensionUiFixture.named(view[0].view3dPane(), "designMessageAction");
        assertEquals("Move block…", repair.getText());
        repair.doClick();
      });
      // The file is made on the editor's worker and the move reads files off the event thread, so
      // the move and the new tab arrive a little later.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
      var place = new String[1];
      do {
        Thread.sleep(20);
        SwingUtilities.invokeAndWait(() -> place[0] = view[0].caretPlace());
      } while ((!place[0].startsWith("platform.ae:")
              || !PLATFORM.equals(Files.readString(root.resolve("platform.ae"))))
          && System.nanoTime() < deadline);
      WorkspaceTestSupport.awaitLoaded(view[0]);
      assertEquals(PLATFORM, Files.readString(root.resolve("platform.ae")));
      SwingUtilities.invokeAndWait(() ->
          assertEquals(
              KEPT,
              view[0].editorPanel().openDesignText(Path.of("site.ae")).orElseThrow(),
              "the block left site.ae, in its tab, where the move can be undone"));
      // Both files are saved as one step, so the engine outside Studio reads the block once.
      long saved = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
      while (!KEPT.equals(Files.readString(root.resolve("site.ae"))) && System.nanoTime() < saved)
        Thread.sleep(20);
      assertEquals(
          KEPT, Files.readString(root.resolve("site.ae")), "site.ae is saved, with the edit");
      SwingUtilities.invokeAndWait(
          () -> assertFalse(view[0].editorPanel().hasUnsavedDesignFiles(), "no tab is unsaved"));
      await(
          session,
          () ->
              session.diagnostics().isEmpty()
                  && session.elements().stream()
                      .anyMatch(element ->
                          element.name().equals("platform")
                              && element.path().equals("platform.ae")));
      assertEquals(connection, session.connectionGeneration(), "the engine was not restarted");
      assertTrue(session.connected());

      // The move is one step: Undo takes the new file away and puts the block back in its tab.
      var undone =
          new java.util.concurrent.atomic.AtomicReference<
              CompletableFuture<java.util.Optional<String>>>();
      SwingUtilities.invokeAndWait(() -> undone.set(view[0].editorPanel().replayDesign(false)));
      assertEquals(java.util.Optional.empty(), undone.get().get(20, TimeUnit.SECONDS));
      assertFalse(Files.exists(root.resolve("platform.ae")), "the new file goes with the move");
      SwingUtilities.invokeAndWait(() ->
          assertEquals(
              KEPT + "\n" + PLATFORM,
              view[0].editorPanel().openDesignText(Path.of("site.ae")).orElseThrow()));
    } finally {
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }

  private static void await(LanguageServerSession session, BooleanSupplier reached)
      throws Exception {
    var done = new CompletableFuture<Void>();
    var unsubscribe =
        session.onChange(() -> {
          if (reached.getAsBoolean()) done.complete(null);
        });
    try {
      if (reached.getAsBoolean()) done.complete(null);
      done.get(60, TimeUnit.SECONDS);
    } finally {
      unsubscribe.run();
    }
  }
}
