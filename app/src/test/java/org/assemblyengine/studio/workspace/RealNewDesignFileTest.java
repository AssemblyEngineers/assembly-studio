package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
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
  private String kept;
  @TempDir Path root;
  private final StandIns standIns = new StandIns();

  private static final Path SITE_FILE = Path.of("bay/assembly.ae");
  private static final Path DESIGN_FILE = Path.of("bay/platform.ae");

  @Test
  void aBlockRefusedInSiteAeMovesToANewDesignFileTheRunningEngineReads() throws Exception {
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    root = root.toRealPath();
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    Files.writeString(root.resolve("site.ae"), SITE);
    WorldServeFixture.convert(AE, root);
    kept = "# Built in stone\n" + Files.readString(root.resolve(SITE_FILE));
    var site = DemoSite.openWorld(WorldServeFixture.scope(AE, root).inspection());
    var session = (LanguageServerSession) site.lsp();
    var operations = new SessionOperations();
    var view = openWorkspace(site, operations);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      WorldServeFixture.scope(AE, root)
          .connect(session, org.assemblyengine.studio.cli.Engine.of(AE));
      typeBlockInSiteFile(view);
      EngineWaits.await(
          session,
          () ->
              session.diagnostics().stream()
                  .anyMatch(
                      d -> d.code().equals("AE2002") && d.file().equals(SITE_FILE.toString())),
          "the engine to refuse the block in site.ae");
      var refused =
          session.diagnostics().stream()
              .filter(d -> d.code().equals("AE2002") && d.file().equals(SITE_FILE.toString()))
              .findFirst()
              .orElseThrow();
      assertEquals("not_accepted", refused.cause());
      long connection = session.connectionGeneration();

      moveBlockFromFinding(view);
      awaitState(() -> view.caretPlace().startsWith("bay/platform.ae:"), "the new design tab", 20);
      DesignEditUndoTest.awaitIdle(operations);
      assertSavedMove(view);
      EngineWaits.await(
          session,
          () ->
              session.diagnostics().isEmpty()
                  && session.elements().stream()
                      .anyMatch(element ->
                          element.name().equals("bay.platform")
                              && element.path().equals("bay/platform.ae")),
          "the running engine to read platform in the new file");
      assertEquals(connection, session.connectionGeneration(), "the engine was not restarted");
      assertTrue(session.connected());

      undoMove(view);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void editingTheDestinationWhileTheMoveDialogIsOpenRequiresFreshApproval() throws Exception {
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    root = root.toRealPath();
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    Files.writeString(root.resolve("site.ae"), SITE);
    String initialDestination = "# Destination\n";
    String lateTyping = "# Typed after the dialog opened\n";
    Files.writeString(root.resolve("platform.ae"), initialDestination);
    WorldServeFixture.convert(AE, root);
    kept = "# Built in stone\n" + Files.readString(root.resolve(SITE_FILE));
    var site = DemoSite.openWorld(WorldServeFixture.scope(AE, root).inspection());
    var session = (LanguageServerSession) site.lsp();
    var operations = new SessionOperations();
    var view = openWorkspace(site, operations);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      WorldServeFixture.scope(AE, root)
          .connect(session, org.assemblyengine.studio.cli.Engine.of(AE));
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(DESIGN_FILE));
      awaitState(() -> view.caretPlace().startsWith("bay/platform.ae:"), "the destination tab", 20);
      var destination = onEdt(() -> view.editorPanel().selectedEditor().area());
      typeBlockInSiteFile(view);
      var first =
          submitExistingMove(
              view, "bay/assembly.ae has unsaved edits.", () -> destination.append(lateTyping));
      var problem = (Prose) ExtensionUiFixture.named(first, "moveBlockProblem");
      awaitState(() -> first.dismissed() || problem.isVisible(), "the move to answer", 20);
      DesignEditUndoTest.awaitIdle(operations);
      assertEquals(initialDestination, Files.readString(root.resolve(DESIGN_FILE)));
      assertEquals(
          kept.substring("# Built in stone\n".length()), Files.readString(root.resolve(SITE_FILE)));
      assertEquals(initialDestination + lateTyping, onEdt(destination::getText));
      assertEquals(
          kept + "\n" + PLATFORM,
          onEdt(() -> view.editorPanel().openDesignText(SITE_FILE).orElseThrow()));
      assertTrue(onEdt(problem::getText).contains("review the current edits"));

      SwingUtilities.invokeAndWait(first::dismiss);
      var fresh =
          submitExistingMove(
              view, "bay/assembly.ae and bay/platform.ae have unsaved edits.", () -> {});
      awaitState(fresh::dismissed, "the confirmed move to finish", 20);
      DesignEditUndoTest.awaitIdle(operations);
      assertEquals(
          initialDestination + lateTyping + "\n" + PLATFORM,
          Files.readString(root.resolve(DESIGN_FILE)));
      assertEquals(kept, Files.readString(root.resolve(SITE_FILE)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private DialogScaffold submitExistingMove(
      WorkspaceView view, String warning, Runnable beforeClick) throws Exception {
    awaitState(
        () -> moveAction(view) != null && Buttons.acts(moveAction(view)),
        "the preview's Move block action",
        20);
    return onEdt(() -> {
      var prompt = new AtomicReference<DialogScaffold>();
      standIns.moveBlock.set((request, blocked, io, mover) -> {
        assertEquals(DESIGN_FILE, request.existing());
        assertTrue(request.unsaved().startsWith(warning));
        var dialog =
            NewDesignFileDialog.moveScaffold(
                root,
                request.suggested(),
                request.existing(),
                request.unsaved(),
                request.problem(),
                blocked,
                io,
                mover);
        prompt.set(dialog);
        beforeClick.run();
        dialog.primaryButton().doClick(0);
      });
      assertEquals("Move block", moveAction(view).getText());
      moveAction(view).doClick(0);
      return prompt.get();
    });
  }

  private WorkspaceView openWorkspace(DemoSite site, SessionOperations operations)
      throws Exception {
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var runs = new MutationRuns();
      return WorkspaceView.of(site)
          .changeTheme(theme -> {})
          .mutationRuns(runs)
          .operations(operations)
          .prompts(standIns.prompts())
          .deliveries(standIns.deliveries())
          .build();
    });
  }

  private static void typeBlockInSiteFile(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(SITE_FILE));
    awaitState(
        () -> view.caretPlace().startsWith("bay/assembly.ae:"), "the site.ae editor tab", 20);
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      area.insert("# Built in stone\n", 0);
      area.append("\n" + PLATFORM);
    });
  }

  private void moveBlockFromFinding(WorkspaceView view) throws Exception {
    awaitState(
        () -> moveAction(view) != null && Buttons.acts(moveAction(view)),
        "the preview's Move block action",
        20);
    SwingUtilities.invokeAndWait(() -> {
      standIns.moveBlock.set((request, blocked, io, mover) -> {
        assertEquals("platform.ae", request.suggested());
        assertEquals(
            "bay/assembly.ae has unsaved edits. Moving the block saves both files, so those"
                + " edits are saved too.",
            request.unsaved());
        assertFalse(Files.exists(root.resolve(DESIGN_FILE)), "the choice precedes file creation");
        var dialog =
            NewDesignFileDialog.moveScaffold(
                root,
                request.suggested(),
                request.existing(),
                request.unsaved(),
                request.problem(),
                blocked,
                io,
                mover);
        assertEquals("Save and move", dialog.primaryButton().getText());
        dialog.primaryButton().doClick(0);
      });
      view.doLayout();
      var repair = moveAction(view);
      assertEquals("Move block…", repair.getText());
      repair.doClick(0);
    });
  }

  private static JButton moveAction(WorkspaceView view) {
    return (JButton) ExtensionUiFixture.named(view.view3dPane(), "designMessageAction");
  }

  private void assertSavedMove(WorkspaceView view) throws Exception {
    assertEquals(PLATFORM, Files.readString(root.resolve(DESIGN_FILE)));
    assertEquals(
        kept, Files.readString(root.resolve(SITE_FILE)), "site.ae is saved, with the edit");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          kept,
          view.editorPanel().openDesignText(SITE_FILE).orElseThrow(),
          "the block left site.ae, in its tab, where the move can be undone");
      assertFalse(view.editorPanel().hasUnsavedDesignFiles(), "no tab is unsaved");
    });
  }

  private void undoMove(WorkspaceView view) throws Exception {
    var undone = onEdt(() -> view.editorPanel().replayDesign(false));
    assertEquals(Optional.empty(), undone.get(20, TimeUnit.SECONDS));
    assertFalse(Files.exists(root.resolve(DESIGN_FILE)), "the new file goes with the move");
    assertEquals(
        kept + "\n" + PLATFORM,
        onEdt(() -> view.editorPanel().openDesignText(SITE_FILE).orElseThrow()));
  }
}
