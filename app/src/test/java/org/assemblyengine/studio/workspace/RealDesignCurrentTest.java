package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.engine.ServerStatus;
import org.assemblyengine.studio.workspace.findings.FindingCount;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A site that needs a solve, in the real workspace against the real engine. The engine marks a
/// settled compile stale whenever it has a finding, a pending solve among them, so everything that
/// asks whether the design it reads is current must not take that flag for the answer.
class RealDesignCurrentTest {
  private static final Path GRADE = EarthworksWorkspaceFixture.WORLD_DESIGN;
  @TempDir Path temporary;

  @Test
  void everyReaderOfTheDesignSeesItCurrentOnASiteThatNeedsASolve() throws Exception {
    var design = openPendingDesign();
    try {
      var view = design.view();
      var engine = design.engine();
      assertTrue(
          engine.diagnostics().stream().anyMatch(d -> "AE3005".equals(d.code())),
          "The fixture must report a pending solve: " + engine.diagnostics());
      var now = awaitReaders(design, "Engine cells", List.of("bay.grade", "bay.berm"));
      SwingUtilities.invokeAndWait(() -> chooseGrade(view));
      assertEquals(
          ViewMode.PROFILE,
          onEdt(() -> view.view3dPane().mode()),
          "browsing the tree keeps the preview's view: " + now);
      var counted = counted(view, engine);

      assertTrue(engine.elementsStale(), "The engine marks a compile with findings stale");
      assertFalse(onEdt(() -> view.toolbarCommands().contains("plan.again")));
      assertTrue(now.current(), "The design is the files as sent: " + now);
      assertEquals("Engine cells", now.summary(), "The preview is not old: " + now);
      assertEquals("", now.reason(), "Nothing asks to fix findings to update: " + now);
      assertEquals("2 elements, 1 element to solve", now.lastCheck());
      assertTrue(now.treeBound().containsAll(List.of("bay.grade", "bay.berm")), now.toString());
      assertTrue(now.findings().contains("AE3005"), "the module sees the pending solve: " + now);
      assertPendingSolveCount(counted);
      assertTrue(
          engine.elements().stream()
              .anyMatch(e ->
                  e.name().equals("bay.grade")
                      && engine.diagnostics().stream().anyMatch(e::contains)),
          "the scene can name the element that needs a solve");
      solveFromPlanRecovery(view, engine);
    } finally {
      design.close();
    }
  }

  @Test
  void aSourceErrorLeavesTheLastDesignOldAndTheReadersSayWhy() throws Exception {
    var design = openPendingDesign();
    try {
      var view = design.view();
      var engine = design.engine();
      // A disk-only edit has no open version. A failed check retains the last bound design.
      Files.writeString(
          design.grade(), design.goodSource().replace("replant = none", "replant = ???"));
      EngineWaits.await(
          engine,
          () ->
              !engine.checkingDesign()
                  && engine.completedDesignCheck().filter(check -> !check.bound()).isPresent(),
          "the engine to refuse the changed source");
      var now = awaitReaders(design, "Design changed", List.of());
      SwingUtilities.invokeAndWait(() -> chooseGrade(view));
      var counted = counted(view, engine);

      assertTrue(engine.elementsStale(), "The engine marks a compile with findings stale");
      assertFalse(now.current(), "A refused source leaves an older design: " + now);
      assertEquals("Design changed", now.summary(), now.toString());
      assertTrue(now.reason().contains("Fix the findings"), now.reason());
      assertEquals("1 finding", now.lastCheck());
      assertEquals(List.of(), now.treeBound(), "the tree names what the text declares");
      assertSourceErrorCount(counted);
    } finally {
      design.close();
    }
  }

  private record PendingDesign(
      Path grade, String goodSource, WorkspaceView view, LanguageServerSession engine) {
    void close() throws Exception {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private PendingDesign openPendingDesign() throws Exception {
    var fixture =
        EarthworksWorkspaceFixture.copyTo(temporary.resolve("site"), temporary.resolve("state"));
    var source = FixtureSite.inAssembly(fixture.site(), "grade.ae");
    // The saved solution no longer matches the declaration, so the engine reports AE3005.
    var good = Files.readString(source).replace("max = [10, -56, 10]", "max = [11, -56, 10]");
    Files.writeString(source, good);
    var model = fixture.world();
    var grade = fixture.site().resolve(GRADE);
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.DARK, model);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      onEdt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      EngineWaits.await(
          engine,
          () ->
              engine.elements().stream().anyMatch(e -> e.name().equals("bay.grade"))
                  && engine.elementsSnapshot().isPresent()
                  && !engine.checkingDesign()
                  && engine.diagnostics().stream().anyMatch(d -> "AE3005".equals(d.code())),
          "the engine to publish grade and its pending solve");
      return new PendingDesign(grade, good, view, engine);
    } catch (Exception | Error failure) {
      SwingUtilities.invokeAndWait(view::dispose);
      throw failure;
    }
  }

  private static Readers awaitReaders(PendingDesign design, String summary, List<String> bound)
      throws Exception {
    var latest = new AtomicReference<Readers>();
    try {
      awaitState(
          () -> {
            var now = readers(design.view(), design.engine());
            latest.set(now);
            return summary.equals(now.summary())
                && (bound.isEmpty()
                    ? now.treeBound().isEmpty()
                    : now.treeBound().containsAll(bound));
          },
          "the preview and Site tree to show the latest check",
          60);
    } catch (AssertionError timeout) {
      throw new AssertionError("Readers after the engine settled: " + latest.get(), timeout);
    }
    return latest.get();
  }

  private static void assertPendingSolveCount(Counted counted) {
    var about = counted.toString();
    assertEquals("1 element to solve", counted.statusBar(), about);
    assertEquals(List.of("1 element to solve"), counted.listChips(), about);
    assertEquals(List.of("needs solve"), counted.listSeverities(), about);
    assertNull(counted.treeNote(), "no finding count on the file row: " + about);
    assertEquals("bay/grade.ae, needs solve", counted.treeDescription(), about);
    assertEquals("NEEDS_SOLVE", counted.treeMark(), about);
    assertEquals(List.of("Needs solve"), counted.gutter(), about);
    assertEquals(0, counted.notices(), "no underline or hover for a pending step: " + about);
  }

  private static void assertSourceErrorCount(Counted counted) {
    var about = counted.toString();
    assertEquals("1 error", counted.statusBar(), about);
    assertEquals(List.of("1 error"), counted.listChips(), about);
    assertEquals(List.of("error"), counted.listSeverities(), about);
    assertEquals("1", counted.treeNote(), about);
    assertEquals("bay/grade.ae, 1 finding", counted.treeDescription(), about);
    assertEquals("ERROR", counted.treeMark(), about);
    assertEquals(1, counted.gutter().size(), about);
    assertEquals(1, counted.notices(), about);
  }

  private static void solveFromPlanRecovery(WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("bay.berm");
      MenuBars.dispatch(view, "plan.again");
      var message = (JLabel) ExtensionUiFixture.named(view, "statusMessage");
      assertEquals("Solve bay.grade first.", message.getText());
      var solve = (JButton) ExtensionUiFixture.named(view, "statusRecovery");
      assertTrue(solve.isVisible() && solve.isEnabled());
      assertEquals("Solve", solve.getText());
      solve.doClick(0);
    });
    SolvePreviewSteps.start(view);
    try {
      awaitState(() -> view.proposals().isOpen(), "the Earthworks review after solving grade", 60);
    } catch (AssertionError failure) {
      throw new AssertionError(onEdt(() -> solveRecoveryState(view, engine)), failure);
    }
    assertEquals(
        "bay.grade", onEdt(() -> InspectorTestHooks.shownElement(view.elementInspector())));
  }

  private static String solveRecoveryState(WorkspaceView view, LanguageServerSession engine) {
    var solve = "extension.earthworks.action.solve";
    boolean registered = view.siteActions().has(solve);
    return "Plan recovery for grade: selected="
        + InspectorTestHooks.shownElement(view.elementInspector())
        + ", engine="
        + engine.state()
        + ", connection="
        + engine.connectionGeneration()
        + ", check revision="
        + engine.designCheckRevision()
        + ", elements revision="
        + engine.elementsRevision()
        + ", source revision="
        + engine.designSourceRevision()
        + ", completed check="
        + engine.completedDesignCheck()
        + ", checking="
        + engine.checkingDesign()
        + ", current="
        + engine.designCurrent()
        + ", chosen inputs checked="
        + engine.checkedWithChosenInputs()
        + ", action registered="
        + registered
        + ", action available="
        + (registered && view.unavailableReason(solve) == null)
        + ", cancel available="
        + (view.unavailableReason("solve.cancel") == null)
        + ", extension job running="
        + view.extensions().busy()
        + ", finding codes="
        + engine.diagnostics().stream().map(d -> d.code()).distinct().limit(8).toList();
  }

  private record Readers(
      boolean current,
      String state,
      String summary,
      String reason,
      String lastCheck,
      List<String> treeBound,
      List<String> findings) {}

  private static Readers readers(WorkspaceView view, LanguageServerSession engine) {
    var preview = view.previewData();
    var bound = new ArrayList<String>();
    var tree = WorkspaceTestSupport.component(view, JTree.class);
    var nodes = ((DefaultMutableTreeNode) tree.getModel().getRoot()).preorderEnumeration();
    while (nodes.hasMoreElements()) {
      var item =
          SiteTreeTest.item(new TreePath(((DefaultMutableTreeNode) nodes.nextElement()).getPath()));
      if (item.declaration() != null && item.declaration().bound() != null)
        bound.add(item.declaration().name());
    }
    var findings = new ArrayList<String>();
    for (var module : view.extensionSession().loadedModules())
      for (var finding : module.context().findings().current("grade")) findings.add(finding.code());
    return new Readers(
        engine.designCurrent(),
        engine.state()
            + " stale="
            + engine.elementsStale()
            + " current="
            + engine.designCurrent()
            + " check="
            + engine.completedDesignCheck(),
        preview.summary(),
        PreviewTestHooks.reason(preview),
        ServerStatus.lastCheck(engine),
        bound,
        findings);
  }

  private record Counted(
      String statusBar,
      List<String> listChips,
      List<String> listSeverities,
      String treeNote,
      String treeDescription,
      String treeMark,
      List<String> gutter,
      int notices) {}

  /// What each surface says about the findings of `grade.ae`, with the file open in the editor.
  private static Counted counted(WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    onEdt(() -> {
      view.editorPanel().open(GRADE, 1, 1);
      return null;
    });
    awaitState(
        () -> GRADE.equals(view.editorPanel().currentFile()) && !gutter(view).isEmpty(),
        "the gutter mark for grade.ae. Engine findings: " + engine.diagnostics(),
        60);
    return onEdt(() -> {
      var bar = FindingCount.item(engine, null);
      var tree = WorkspaceTestSupport.component(view, JTree.class);
      SiteTree.Item file = null;
      var nodes = ((DefaultMutableTreeNode) tree.getModel().getRoot()).preorderEnumeration();
      while (nodes.hasMoreElements()) {
        var item =
            SiteTreeTest.item(
                new TreePath(((DefaultMutableTreeNode) nodes.nextElement()).getPath()));
        if ("design-file".equals(item.icon()) && GRADE.equals(item.file())) file = item;
      }
      var editor = view.editorPanel().selectedEditor();
      var area = editor.area();
      int notices =
          area.getParser(0)
              .parse((RSyntaxDocument) area.getDocument(), area.getSyntaxEditingStyle())
              .getNotices()
              .size();
      return new Counted(
          bar == null ? null : bar.getText(),
          FindingsTestHooks.countChips(view.allFindings()),
          FindingsTestHooks.live(view.allFindings()).stream().map(f -> f.severity()).toList(),
          file.note(),
          file.description(),
          file.finding() == null ? null : file.finding().name(),
          gutter(view),
          notices);
    });
  }

  private static List<String> gutter(WorkspaceView view) {
    var editor = view.editorPanel().selectedEditor();
    if (editor == null) return List.of();
    var context = editor.area().getAccessibleContext();
    var marks = new ArrayList<String>();
    for (int i = 0; i < context.getAccessibleChildrenCount(); i++)
      if (context.getAccessibleChild(i) instanceof JLabel label) marks.add(label.getText());
    return marks;
  }

  private static void chooseGrade(WorkspaceView view) {
    view.view3dPane().setMode(ViewMode.PROFILE);
    var tree = WorkspaceTestSupport.component(view, JTree.class);
    for (int row = 0; row < tree.getRowCount(); row++) {
      var item = SiteTreeTest.item(tree.getPathForRow(row));
      if (item.declaration() != null && item.declaration().name().equals("bay.grade"))
        tree.setSelectionPath(tree.getPathForRow(row));
      if (GRADE.equals(item.file())) tree.expandPath(tree.getPathForRow(row));
    }
  }
}
