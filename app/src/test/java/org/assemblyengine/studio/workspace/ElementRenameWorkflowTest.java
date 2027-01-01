package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.annotations.AnnotationsTestHooks;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ElementRenameWorkflowTest {
  private static final String ACTION = "edit.rename-element";
  private static final Path DESIGN = Path.of("grade.ae");

  @TempDir Path temp;
  private WorkspaceView view;
  private LanguageServer lsp;
  private Path design;
  private DialogScaffold prompt;
  private final StandIns standIns = new StandIns();

  @BeforeEach
  void openSite() throws Exception {
    // Studio refuses to rename an element in a world so far, so these cases need a site.ae folder
    // and the last Engine that serves one. They move to a world when renaming works there.
    var fixture =
        EarthworksSite.copyTo(temp.resolve("site"), EarthworksSite.Contents.UNSOLVED)
            .withOldSiteEngine();
    design = fixture.site().resolve(DESIGN);
    var preferences = fixture.preferences(temp.resolve("state"));
    var site = DemoSite.openLocal(fixture.site());
    lsp = site.lsp();
    view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var mutations = new MutationRuns();
          var workspace =
              WorkspaceView.of(site)
                  .changeTheme(theme -> {})
                  .preferences(preferences)
                  .mutationRuns(mutations)
                  .prompts(standIns.prompts())
                  .deliveries(standIns.deliveries())
                  .build();
          standIns.renameDialog.set(dialog -> prompt = dialog);
          return workspace;
        });
    WorkspaceTestSupport.awaitLoaded(view);
    awaitState(() -> lsp.retainedTarget("grade").isPresent(), "the engine to bind grade", 30);
    SwingUtilities.invokeAndWait(() -> view.selectElementForTest("grade"));
  }

  @AfterEach
  void close() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void confirmationKeepsItsSubjectWhileItsFileOpens() throws Exception {
    var original = Files.readString(design);
    var deliver = submitWhileOpening();
    SwingUtilities.invokeAndWait(() -> view.selectElementForTest("berm"));
    assertEquals("berm", onEdt(view::selectedElementForTest));
    SwingUtilities.invokeAndWait(deliver);
    awaitState(() -> prompt.dismissed() || draft().isEditable(), "the rename to finish", 30);
    SwingUtilities.invokeAndWait(() -> assertTrue(prompt.dismissed(), this::hint));
    assertEquals(
        original.replace("earthwork grade {", "earthwork terrace {"), Files.readString(design));
    assertEquals("terrace", onEdt(view::selectedElementForTest));
  }

  @Test
  void anAddressFollowsRenameAndHistoryAcrossAClosedTabAndChangedDisk() throws Exception {
    var root = design.getParent();
    var original = Files.readString(design);
    var renamed = original.replace("earthwork grade {", "earthwork terrace {");
    var note = addAddressedNote(root, "Check the finish level");
    var detached = addAddressedNote(root, "An observation on an earlier grade");
    Annotations.markLost(root, List.of(detached));
    SwingUtilities.invokeAndWait(() -> view.run("view.annotations"));
    var panel = onEdt(() -> WorkspaceTestSupport.component(view, AnnotationsPanel.class));
    onEdt(() -> AnnotationsTestHooks.refresh(panel)).get(5, TimeUnit.SECONDS);

    var deliver = submitWhileOpening();
    SwingUtilities.invokeAndWait(deliver);
    awaitState(() -> prompt.dismissed() || draft().isEditable(), "the rename to finish", 30);
    SwingUtilities.invokeAndWait(() -> assertTrue(prompt.dismissed(), this::hint));
    assertEquals(renamed, Files.readString(design));
    assertNotes(root, note, detached.id(), "terrace");
    awaitState(() -> lsp.retainedTarget("terrace").isPresent(), "the renamed declaration", 30);
    SwingUtilities.invokeAndWait(() -> assertTrue(view.editorPanel().closeCurrent()));

    var changed = renamed.replace("level = -60", "level = -59");
    assertFalse(changed.equals(renamed));
    Files.writeString(design, changed);
    var refused = onEdt(view::undoDesignEdit).get(10, TimeUnit.SECONDS).orElseThrow();
    assertTrue(refused.contains("grade.ae changed on disk"), refused);
    assertEquals(changed, Files.readString(design));
    assertNotes(root, note, detached.id(), "terrace");

    Files.writeString(design, renamed);
    assertEquals(Optional.empty(), onEdt(view::undoDesignEdit).get(10, TimeUnit.SECONDS));
    assertEquals(original, Files.readString(design));
    assertNotes(root, note, detached.id(), "grade");
    awaitState(() -> lsp.retainedTarget("grade").isPresent(), "the declaration after undo", 30);
    assertEquals(Optional.empty(), onEdt(view::redoDesignEdit).get(10, TimeUnit.SECONDS));
    assertEquals(renamed, Files.readString(design));
    assertNotes(root, note, detached.id(), "terrace");

    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(DESIGN));
    awaitState(
        () -> view.editorPanel().openDesignText(DESIGN).equals(Optional.of(renamed)),
        "the renamed design file to reopen");
    assertEquals("Undo Rename grade", onEdt(() -> view.editorPanel().historyName(false, false)));
    assertNotes(root, note, detached.id(), "terrace");
  }

  // Plant: a note judged against the design after Undo is marked lost although Redo has put its
  // element back before the mark is written.
  @Test
  void aNoteStaysAttachedWhenRedoFollowsUndoBeforeTheNotesAreRead() throws Exception {
    var root = design.getParent();
    var note = addAddressedNote(root, "Check the finish level");
    var detached = addAddressedNote(root, "An observation on an earlier grade");
    Annotations.markLost(root, List.of(detached));
    SwingUtilities.invokeAndWait(() -> view.run("view.annotations"));
    var panel = onEdt(() -> WorkspaceTestSupport.component(view, AnnotationsPanel.class));
    onEdt(() -> AnnotationsTestHooks.refresh(panel)).get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(submitWhileOpening());
    awaitState(prompt::dismissed, "the rename to finish", 30);
    awaitState(() -> lsp.retainedTarget("terrace").isPresent(), "the renamed declaration", 30);
    onEdt(() -> AnnotationsTestHooks.refresh(panel)).get(5, TimeUnit.SECONDS);

    var release = new CompletableFuture<Void>();
    AnnotationsTestHooks.holdWorker(panel, release);
    try {
      assertEquals(Optional.empty(), onEdt(view::undoDesignEdit).get(10, TimeUnit.SECONDS));
      assertNotes(root, note, detached.id(), "grade");
      awaitState(() -> lsp.retainedTarget("grade").isPresent(), "the declaration after undo", 30);
      // The panel still holds the note on the new name, and judges it against the old design here.
      SwingUtilities.invokeAndWait(panel::elementsChanged);
      assertEquals(Optional.empty(), onEdt(view::redoDesignEdit).get(10, TimeUnit.SECONDS));
    } finally {
      release.complete(null);
    }
    awaitState(() -> lsp.retainedTarget("terrace").isPresent(), "the declaration after redo", 30);
    // A mark queued by one read is written before the next one is answered.
    for (int read = 0; read < 2; read++) {
      onEdt(() -> AnnotationsTestHooks.refresh(panel)).get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(panel::elementsChanged);
    }
    assertNotes(root, note, detached.id(), "terrace");
  }

  private static Annotation addAddressedNote(Path root, String text) throws Exception {
    return Annotations.appendAt(
            root,
            new Annotation.Position(15, -60, 20),
            text,
            Optional.of(
                new Annotations.Target(
                    "grade",
                    Optional.of("grade.ae"),
                    Optional.of(
                        new Annotation.MemberAddress(
                            new ShapeId("level", -1, null), "Finish level")))))
        .note();
  }

  private static void assertNotes(Path root, Annotation original, String detachedId, String name)
      throws Exception {
    var notes = Annotations.read(root);
    var attached =
        notes.stream().filter(note -> note.id().equals(original.id())).findFirst().orElseThrow();
    assertEquals(Optional.of(name), attached.element());
    assertEquals(original.file(), attached.file());
    assertEquals(original.memberAddress(), attached.memberAddress());
    assertEquals(original.at(), attached.at());
    assertEquals(original.note(), attached.note());
    assertFalse(attached.lostAssociation());
    var detached =
        notes.stream().filter(note -> note.id().equals(detachedId)).findFirst().orElseThrow();
    assertEquals(Optional.of("grade"), detached.element());
    assertTrue(detached.lostAssociation());
  }

  @Test
  void aReplacementAtTheSameLocationCannotUseTheDraftConfirmation() throws Exception {
    awaitState(
        () -> {
          if (view.unavailableReason(ACTION) != null) return false;
          draftRename();
          return true;
        },
        "Rename to be available",
        30);
    var original = lsp.retainedTarget("grade").orElseThrow();
    // Keep the name, kind and declaration span identical to the original.
    var replacement = Files.readString(design).replace("level = -60", "level = -59");
    Files.writeString(design, replacement);
    lsp.watchedFileChanged(DESIGN, LanguageServer.FileEvent.CHANGED);
    awaitState(
        () -> lsp.retainedTarget("grade").filter(key -> !key.equals(original)).isPresent(),
        "the engine to bind the replacement");
    awaitState(() -> !prompt.primaryButton().isEnabled(), "the stale confirmation to be disabled");
    SwingUtilities.invokeAndWait(() -> {
      view.selectElementForTest("berm");
      prompt.primaryButton().doClick();
      assertFalse(prompt.dismissed());
      assertEquals("terrace", draft().getText());
      assertTrue(draft().isEditable());
    });
    assertEquals(replacement, Files.readString(design));
  }

  @Test
  void theDesignReadForAConfirmationCannotReplaceItsAddressedDeclaration() throws Exception {
    var root = design.getParent();
    var note = addAddressedNote(root, "An observation on the original grade");
    var replacement = Files.readString(design).replace("level = -60", "level = -59");
    var replaced = new AtomicBoolean();
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      editor.onStateChanged(() -> {
        if (editor.opening() && replaced.compareAndSet(false, true)) {
          try {
            Files.writeString(design, replacement);
          } catch (IOException failure) {
            throw new AssertionError(failure);
          }
        }
      });
    });
    var deliver = submitWhileOpening();
    assertTrue(replaced.get());
    SwingUtilities.invokeAndWait(deliver);
    awaitState(() -> prompt.dismissed() || draft().isEditable(), "the confirmation to settle", 30);
    assertFalse(onEdt(prompt::dismissed));
    assertFalse(onEdt(() -> prompt.primaryButton().isEnabled()));
    assertEquals(replacement, Files.readString(design));
    assertEquals(List.of(note), Annotations.read(root));
    assertEquals(
        "No design edit to undo.", onEdt(() -> view.editorPanel().designHistoryReason(false)));
  }

  @Test
  void supersededNavigationReturnsTheConfirmationToItsDraft() throws Exception {
    var original = Files.readString(design);
    var deliver = submitWhileOpening();
    SwingUtilities.invokeAndWait(() -> {
      view.editorPanel().open(Path.of("site.ae"));
      deliver.run();
    });
    awaitState(() -> draft().isEditable(), "the draft to become editable again");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("terrace", draft().getText());
      assertEquals("Studio couldn’t open grade.ae to rename grade.", hint());
      assertTrue(Buttons.acts(prompt.primaryButton()));
      assertFalse(prompt.dismissed());
    });
    assertEquals(original, Files.readString(design));
  }

  @Test
  void closingRetiresAConfirmationBeforeTheFileOpenIsDelivered() throws Exception {
    var original = Files.readString(design);
    var deliver = submitWhileOpening();
    SwingUtilities.invokeAndWait(view::dispose);
    assertTrue(onEdt(prompt::dismissed));
    SwingUtilities.invokeAndWait(deliver);
    assertEquals(original, Files.readString(design));
  }

  private Runnable submitWhileOpening() throws Exception {
    var delivery = new CompletableFuture<Runnable>();
    // Rename does nothing while it is unavailable, so it runs in the event that finds it available.
    awaitState(
        () -> {
          if (view.unavailableReason(ACTION) != null) return false;
          assertTrue(view.editorPanel().openDesignText(DESIGN).isEmpty());
          EditorTestHooks.diagnosticDelivery(view.editorPanel(), delivery::complete);
          draftRename();
          prompt.primaryButton().doClick();
          assertFalse(draft().isEditable());
          assertFalse(prompt.dismissed());
          return true;
        },
        "Rename to be available",
        30);
    return delivery.get(10, TimeUnit.SECONDS);
  }

  private void draftRename() {
    view.run(ACTION);
    draft().setText("terrace");
    assertTrue(Buttons.acts(prompt.primaryButton()));
  }

  private JTextField draft() {
    return WorkspaceTestSupport.component(prompt, JTextField.class);
  }

  private String hint() {
    var form = (FormLayout.Form) SwingUtilities.getAncestorOfClass(FormLayout.Form.class, draft());
    return form.hintAt(0, 0).getText();
  }
}
