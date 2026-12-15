package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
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

  @BeforeEach
  void openSite() throws Exception {
    var fixture = EarthworksSite.copyTo(temp.resolve("site"), EarthworksSite.Contents.UNSOLVED);
    design = fixture.site().resolve(DESIGN);
    var preferences = fixture.preferences(temp.resolve("state"));
    var site = DemoSite.openLocal(fixture.site());
    lsp = site.lsp();
    view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var workspace = new WorkspaceView(site, file -> {}, theme -> {}, null, preferences);
          workspace.renameDisplayForTest(dialog -> prompt = dialog);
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
  void aReplacementAtTheSameLocationCannotUseTheDraftConfirmation() throws Exception {
    SwingUtilities.invokeAndWait(this::draftRename);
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
      assertEquals("Studio couldn't open grade.ae to rename grade.", hint());
      assertTrue(prompt.primaryButton().isEnabled());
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
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(view.editorPanel().openDesignText(DESIGN).isEmpty());
      view.editorPanel().diagnosticDeliveryForTest(delivery::complete);
      draftRename();
      prompt.primaryButton().doClick();
      assertFalse(draft().isEditable());
      assertFalse(prompt.dismissed());
    });
    return delivery.get(10, TimeUnit.SECONDS);
  }

  private void draftRename() {
    view.run(ACTION);
    draft().setText("terrace");
    assertTrue(prompt.primaryButton().isEnabled());
  }

  private JTextField draft() {
    return WorkspaceTestSupport.component(prompt, JTextField.class);
  }

  private String hint() {
    var form = (FormLayout.Form) SwingUtilities.getAncestorOfClass(FormLayout.Form.class, draft());
    return form.hintAt(0, 0).getText();
  }
}
