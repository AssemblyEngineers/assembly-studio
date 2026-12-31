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
import org.assemblyengine.studio.documents.NewDesignFile;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The first-use journey against the pinned engine: a block typed into the assembly header is
/// refused before any save, the finding moves it to the design file the engine names, saving the
/// typed edits with it once the builder agrees, and the engine reads the new file while it keeps
/// running.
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
  // The assembly header as the builder left it: their own edit kept, the block gone.
  private String kept;
  @TempDir Path root;
  @TempDir Path state;
  private final StandIns standIns = new StandIns();

  private Path header = Path.of("bay/assembly.ae");
  private static final Path DESIGN_FILE = Path.of("bay/platform.ae");

  @ParameterizedTest
  @ValueSource(strings = {"world.ae", "bay/assembly.ae"})
  void aBlockRefusedInAHeaderMovesToANewDesignFileTheRunningEngineReads(String file)
      throws Exception {
    header = Path.of(file);
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    root = root.toRealPath();
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    Files.writeString(root.resolve("site.ae"), SITE);
    WorldServeFixture.convert(AE, root);
    kept = "# Built in stone\n" + Files.readString(root.resolve(header));
    var site = DemoSite.openWorld(WorldServeFixture.scope(AE, root).inspection());
    var session = (LanguageServerSession) site.lsp();
    var operations = new SessionOperations();
    var view = openWorkspace(site, operations);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      EngineWaits.awaitReady(session);
      typeBlockInSiteFile(view);
      EngineWaits.await(
          session,
          () ->
              session.diagnostics().stream()
                  .anyMatch(d -> d.code().equals("AE2002") && d.file().equals(header.toString())),
          "the engine to refuse the block in the assembly header");
      var refused =
          session.diagnostics().stream()
              .filter(d -> d.code().equals("AE2002") && d.file().equals(header.toString()))
              .findFirst()
              .orElseThrow();
      assertEquals("not_accepted", refused.cause());
      long connection = session.connectionGeneration();

      var dialog = moveBlockFromFinding(view, site);
      var problem = (Prose) ExtensionUiFixture.named(dialog, "moveBlockProblem");
      awaitState(() -> dialog.dismissed() || problem.isVisible(), "the move to answer", 20);
      assertTrue(onEdt(dialog::dismissed), () -> problem.getText() + " " + refused);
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

      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(header));
      awaitState(() -> view.caretPlace().startsWith(header + ":"), "the repaired header", 20);
      assertTrue(onEdt(() -> view.editorPanel().closeCurrent()));
      var blocked = onEdt(() -> view.editorPanel().replayDesign(false));
      assertEquals(
          Optional.of("Reopen " + header + " before undoing the move."),
          blocked.get(20, TimeUnit.SECONDS));
      assertEquals(PLATFORM, Files.readString(root.resolve(DESIGN_FILE)));
      assertEquals(kept, Files.readString(root.resolve(header)));
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(header));
      awaitState(() -> view.caretPlace().startsWith(header + ":"), "the reopened header", 20);
      undoMove(view);
      var redone = onEdt(() -> view.editorPanel().replayDesign(true));
      assertEquals(Optional.empty(), redone.get(20, TimeUnit.SECONDS));
      assertEquals(PLATFORM, Files.readString(root.resolve(DESIGN_FILE)));
      assertEquals(kept, onEdt(() -> view.editorPanel().openDesignText(header).orElseThrow()));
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
    kept = "# Built in stone\n" + Files.readString(root.resolve(header));
    var site = DemoSite.openWorld(WorldServeFixture.scope(AE, root).inspection());
    var session = (LanguageServerSession) site.lsp();
    var operations = new SessionOperations();
    var view = openWorkspace(site, operations);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      EngineWaits.awaitReady(session);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(DESIGN_FILE));
      awaitState(() -> view.caretPlace().startsWith("bay/platform.ae:"), "the destination tab", 20);
      var destination = onEdt(() -> view.editorPanel().selectedEditor().area());
      typeBlockInSiteFile(view);
      var first =
          submitExistingMove(
              view,
              site,
              "bay/assembly.ae has unsaved edits.",
              () -> destination.append(lateTyping));
      var problem = (Prose) ExtensionUiFixture.named(first, "moveBlockProblem");
      awaitState(() -> first.dismissed() || problem.isVisible(), "the move to answer", 20);
      DesignEditUndoTest.awaitIdle(operations);
      assertEquals(initialDestination, Files.readString(root.resolve(DESIGN_FILE)));
      assertEquals(
          kept.substring("# Built in stone\n".length()), Files.readString(root.resolve(header)));
      assertEquals(initialDestination + lateTyping, onEdt(destination::getText));
      assertEquals(
          kept + "\n" + PLATFORM,
          onEdt(() -> view.editorPanel().openDesignText(header).orElseThrow()));
      assertTrue(onEdt(problem::getText).contains("review the current edits"), problem::getText);

      SwingUtilities.invokeAndWait(first::dismiss);
      var fresh =
          submitExistingMove(
              view, site, "bay/assembly.ae and bay/platform.ae have unsaved edits.", () -> {});
      var freshProblem = (Prose) ExtensionUiFixture.named(fresh, "moveBlockProblem");
      awaitState(
          () -> fresh.dismissed() || freshProblem.isVisible(), "the confirmed move to finish", 20);
      assertTrue(onEdt(fresh::dismissed), freshProblem::getText);
      DesignEditUndoTest.awaitIdle(operations);
      assertEquals(
          initialDestination + lateTyping + "\n" + PLATFORM,
          Files.readString(root.resolve(DESIGN_FILE)));
      assertEquals(kept, Files.readString(root.resolve(header)));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aSecondAssemblyPreventsSavingAnAlreadyMovedBlockInADirtyTab() throws Exception {
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    root = root.toRealPath();
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    Files.writeString(root.resolve("site.ae"), SITE);
    var saved = "# Destination\n";
    Files.writeString(root.resolve("platform.ae"), saved);
    WorldServeFixture.convert(AE, root);
    var original = Files.readString(root.resolve(header));
    var site = DemoSite.openWorld(WorldServeFixture.scope(AE, root).inspection());
    var operations = new SessionOperations();
    var view = openWorkspace(site, operations);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      EngineWaits.awaitReady((LanguageServerSession) site.lsp());
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(DESIGN_FILE));
      awaitState(() -> view.caretPlace().startsWith("bay/platform.ae:"), "the destination tab", 20);
      SwingUtilities.invokeAndWait(
          () -> view.editorPanel().selectedEditor().area().append(PLATFORM));
      typeBlockInSiteFile(view);
      var dialog =
          submitExistingMove(
              view,
              site,
              "bay/assembly.ae and bay/platform.ae have unsaved edits.",
              () -> {
                try {
                  var other = Files.createDirectory(root.resolve("other"));
                  Files.writeString(
                      other.resolve("assembly.ae"),
                      original.replace("assembly bay", "assembly other"));
                } catch (java.io.IOException error) {
                  throw new java.io.UncheckedIOException(error);
                }
              });
      var problem = (Prose) ExtensionUiFixture.named(dialog, "moveBlockProblem");
      awaitState(
          () -> dialog.dismissed() || problem.isVisible(), "the stale offer to be refused", 20);
      DesignEditUndoTest.awaitIdle(operations);
      assertTrue(onEdt(problem::getText).contains("verify the header"), problem::getText);
      assertEquals(saved, Files.readString(root.resolve(DESIGN_FILE)));
      assertEquals(original, Files.readString(root.resolve(header)));
      assertEquals(
          saved + PLATFORM,
          onEdt(() -> view.editorPanel().openDesignText(DESIGN_FILE).orElseThrow()));
      assertEquals(
          "# Built in stone\n" + original + "\n" + PLATFORM,
          onEdt(() -> view.editorPanel().openDesignText(header).orElseThrow()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private DialogScaffold submitExistingMove(
      WorkspaceView view, DemoSite site, String warning, Runnable beforeClick) throws Exception {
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
                new NewDesignFile.Names(site),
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
      var preferences = new StudioPreferences(state.resolve("preferences.properties"));
      preferences.setSiteTrust(root, true);
      preferences.setEnginePath(AE);
      return WorkspaceView.of(site)
          .changeTheme(theme -> {})
          .preferences(preferences)
          .mutationRuns(runs)
          .operations(operations)
          .prompts(standIns.prompts())
          .deliveries(standIns.deliveries())
          .build();
    });
  }

  private void typeBlockInSiteFile(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(header));
    awaitState(() -> view.caretPlace().startsWith(header + ":"), "the assembly header tab", 20);
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      area.insert("# Built in stone\n", 0);
      area.append("\n" + PLATFORM);
    });
  }

  private DialogScaffold moveBlockFromFinding(WorkspaceView view, DemoSite site) throws Exception {
    awaitState(
        () -> moveAction(view) != null && Buttons.acts(moveAction(view)),
        "the preview's Move block action",
        20);
    return onEdt(() -> {
      var prompt = new AtomicReference<DialogScaffold>();
      standIns.moveBlock.set((request, blocked, io, mover) -> {
        assertEquals("platform.ae", request.suggested(), () -> site.lsp().diagnostics().toString());
        assertEquals(
            header
                + " has unsaved edits. Moving the block saves both files, so those"
                + " edits are saved too.",
            request.unsaved());
        assertFalse(Files.exists(root.resolve(DESIGN_FILE)), "the choice precedes file creation");
        var dialog =
            NewDesignFileDialog.moveScaffold(
                new NewDesignFile.Names(site),
                request.suggested(),
                request.existing(),
                request.unsaved(),
                request.problem(),
                blocked,
                io,
                mover);
        prompt.set(dialog);
        assertEquals("Save and move", dialog.primaryButton().getText());
        dialog.primaryButton().doClick(0);
      });
      view.doLayout();
      var repair = moveAction(view);
      assertEquals("Move block…", repair.getText());
      repair.doClick(0);
      return prompt.get();
    });
  }

  private static JButton moveAction(WorkspaceView view) {
    return (JButton) ExtensionUiFixture.named(view.view3dPane(), "designMessageAction");
  }

  private void assertSavedMove(WorkspaceView view) throws Exception {
    assertEquals(PLATFORM, Files.readString(root.resolve(DESIGN_FILE)));
    assertEquals(
        kept,
        Files.readString(root.resolve(header)),
        "the assembly header is saved, with the edit");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          kept,
          view.editorPanel().openDesignText(header).orElseThrow(),
          "the block left the assembly header, in its tab, where the move can be undone");
      assertFalse(view.editorPanel().hasUnsavedDesignFiles(), "no tab is unsaved");
    });
  }

  private void undoMove(WorkspaceView view) throws Exception {
    var undone = onEdt(() -> view.editorPanel().replayDesign(false));
    assertEquals(Optional.empty(), undone.get(20, TimeUnit.SECONDS));
    assertFalse(Files.exists(root.resolve(DESIGN_FILE)), "the new file goes with the move");
    assertEquals(
        kept + "\n" + PLATFORM,
        onEdt(() -> view.editorPanel().openDesignText(header).orElseThrow()));
  }
}
