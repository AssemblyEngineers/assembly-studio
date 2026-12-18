package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// A jump to a finding whose file is still being read lands only if, when the read finishes, the
/// builder is where they were when they asked, the engine still reports the finding, and the window
/// is open. Otherwise the caret, the open files and the status bar stay as they are.
@Timeout(30)
class AbandonedFindingJumpTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path YARD = Path.of("plots/yard.ae");

  private final LinkedBlockingQueue<Runnable> reads = new LinkedBlockingQueue<>();
  private DemoSite site;
  private WorkspaceView view;

  @BeforeEach
  void open() throws Exception {
    site = DemoSite.open(ROOT.resolve("demo/sites/neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view = new WorkspaceView(site);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> {
      // The jump must wait for a read, so the finding's file starts closed.
      if (view.editorPanel().selectPath(YARD)) view.run("file.close-tab");
      assertFalse(yardOpen());
      EditorTestHooks.diagnosticDelivery(view.editorPanel(), reads::add);
    });
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void aJumpNobodyInterruptsOpensTheFinding() throws Exception {
    var read = startJump();
    SwingUtilities.invokeAndWait(() -> {
      read.run();
      assertEquals("plots/yard.ae:7", view.caretPlace());
    });
  }

  @Test
  void aJumpIsDroppedWhenTheBuilderSelectsAnotherElementDuringTheRead() throws Exception {
    var read = startJump();
    SwingUtilities.invokeAndWait(() -> {
      view.selectElementForTest("east_approach");
      assertUnchangedBy(read);
    });
  }

  @Test
  void aJumpIsDroppedWhenTheEngineStopsReportingTheFindingDuringTheRead() throws Exception {
    var finding = yardFinding(site.lsp());
    // With no finding selected in the list, the engine's change leaves the builder where they were,
    // so only the finding's going can stop the jump.
    SwingUtilities.invokeAndWait(() -> {
      WorkspaceTestSupport.component(FindingsTestHooks.surface(view.allFindings()), JList.class)
          .clearSelection();
      site.demoLsp().setState(LanguageServer.State.READY);
    });
    SwingUtilities.invokeAndWait(() -> assertNull(view.allFindings().selectedFinding()));
    var read = startJump();
    SwingUtilities.invokeAndWait(() -> {
      site.demoLsp().setState(LanguageServer.State.PAUSED);
      assertNull(view.allFindings().selectedFinding());
      assertFalse(site.lsp().diagnostics().contains(finding));
      assertUnchangedBy(read);
    });
  }

  @Test
  void aJumpIsDroppedWhenTheWindowClosesDuringTheRead() throws Exception {
    var read = startJump();
    SwingUtilities.invokeAndWait(() -> {
      view.dispose();
      read.run();
      assertFalse(yardOpen());
      assertTrue(view.statusBar().message().isEmpty(), view.statusBar().message());
    });
  }

  @Test
  void aJumpAskedForAfterTheWindowClosedDoesNothing() throws Exception {
    var finding = yardFinding(site.lsp());
    SwingUtilities.invokeAndWait(() -> {
      view.dispose();
      view.goTo(finding);
      assertNull(reads.poll());
      assertFalse(yardOpen());
      assertTrue(view.statusBar().message().isEmpty(), view.statusBar().message());
    });
  }

  private Runnable startJump() throws Exception {
    var finding = yardFinding(site.lsp());
    SwingUtilities.invokeAndWait(() -> view.goTo(finding));
    var read = reads.poll(5, TimeUnit.SECONDS);
    assertNotNull(read, "The jump did not read its file");
    return read;
  }

  private void assertUnchangedBy(Runnable read) {
    var caret = view.caretPlace();
    var message = view.statusBar().message();
    read.run();
    assertEquals(caret, view.caretPlace());
    assertFalse(yardOpen());
    assertEquals(message, view.statusBar().message());
  }

  private boolean yardOpen() {
    return view.editorPanel().openTabs().stream().anyMatch(tab -> tab.editor.file().equals(YARD));
  }

  private static LanguageServer.Diagnostic yardFinding(LanguageServer language) {
    return language.diagnostics().stream()
        .filter(diagnostic -> diagnostic.file().equals("plots/yard.ae"))
        .findFirst()
        .orElseThrow();
  }
}
