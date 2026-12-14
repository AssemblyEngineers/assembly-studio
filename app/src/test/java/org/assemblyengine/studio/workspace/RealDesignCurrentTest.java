package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JLabel;
import javax.swing.JTree;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A site that needs a solve, in the real workspace against the real engine. The engine marks a
/// settled compile stale whenever it has a finding, a pending solve among them, so everything that
/// asks whether the design it reads is current must not take that flag for the answer.
class RealDesignCurrentTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  @TempDir Path temporary;

  private interface Condition {
    boolean ready() throws Exception;
  }

  private static void await(Condition condition, java.util.function.Supplier<String> message)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.get());
      Thread.sleep(20);
    }
  }

  @Test
  void everyReaderOfTheDesignSeesItCurrentOnASiteThatNeedsASolve() throws Exception {
    run(true);
  }

  @Test
  void aSourceErrorLeavesTheLastDesignOldAndTheReadersSayWhy() throws Exception {
    run(false);
  }

  private void run(boolean needsSolve) throws Exception {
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
        "Build the Earthworks fixture using its pinned engine to read a site that needs a solve");
    var site = temporary.resolve("site");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    site = site.toRealPath();
    var grade = site.resolve("grade.ae");
    // The saved solution no longer matches the declaration: AE3005, solved data is stale.
    // The saved solution no longer matches the declaration: AE3005, solved data is stale.
    Files.writeString(
        grade, Files.readString(grade).replace("max = [10, -56, 10]", "max = [11, -56, 10]"));
    var good = Files.readString(grade);
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var model = DemoSite.openLocal(site);
    var engine = (LanguageServerSession) model.lsp();
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      await(
          () ->
              engine.elements().stream().anyMatch(e -> e.name().equals("grade"))
                  && engine.elementsSnapshot().isPresent()
                  && !engine.checkingDesign(),
          () -> "The engine did not publish grade: " + engine.state() + engine.diagnostics());
      if (!needsSolve) {
        // An agent's half written change lands on disk, with no open version for the versions to
        // differ by, and the engine keeps the design it last bound.
        Files.writeString(grade, good.replace("replant = none", "replant = ???"));
        await(
            () -> engine.completedDesignCheck().filter(check -> !check.bound()).isPresent(),
            () -> "The engine did not refuse the source: " + engine.completedDesignCheck());
      }
      await(() -> !engine.checkingDesign(), () -> "The engine kept checking");
      // The tree, the status bar and the scene finish their own requests after the engine settles.
      Thread.sleep(2000);
      var now = edt(() -> readers(view, engine));
      // Choosing the element in the tree from Profile shows it in the scene, as on a solved site.
      edt(() -> chooseGrade(view));
      Thread.sleep(1500);
      var mode = edt(() -> view.view3dPane().mode());
      Files.writeString(
          Path.of(System.getProperty("java.io.tmpdir"), "R6Stale-probe.txt"),
          (needsSolve ? "Needs solve: " : "Source error: ") + now + " mode=" + mode + "\n");
      System.out.println(
          "READERS " + (needsSolve ? "needs-solve " : "source-error ") + now + " mode=" + mode);
      var counted = counted(view, engine);
      System.out.println("COUNTED " + counted);
      assertTrue(engine.elementsStale(), "The engine marks a compile with findings stale");
      if (needsSolve) {
        assertTrue(
            engine.diagnostics().stream().anyMatch(d -> "AE3005".equals(d.code())),
            "The fixture must report a pending solve: " + engine.diagnostics());
        assertFalse(edt(() -> view.toolbarCommands().contains("plan.again")));
        assertTrue(now.current(), "The design is the files as sent: " + now);
        assertEquals("Engine cells", now.summary(), "The preview is not old: " + now);
        assertEquals("", now.reason(), "Nothing asks to fix findings to update: " + now);
        assertEquals("2 elements, 1 element to solve", now.lastCheck());
        assertTrue(
            now.treeBound().containsAll(List.of("grade", "berm")),
            "tree rows carry the engine's elements: " + now);
        assertEquals(ViewMode.SCENE, mode, "a tree click shows the element: " + now);
        assertTrue(now.findings().contains("AE3005"), "the module sees the pending solve: " + now);
        // A stale solve is a pending step. Every surface counts it that way, never as a finding.
        assertEquals("1 element to solve", counted.statusBar(), counted.toString());
        assertEquals(List.of("1 element to solve"), counted.listChips(), counted.toString());
        assertEquals(List.of("needs solve"), counted.listSeverities(), counted.toString());
        assertEquals(null, counted.treeNote(), "no finding count on the file row: " + counted);
        assertEquals("grade.ae, needs solve", counted.treeDescription(), counted.toString());
        assertEquals("NEEDS_SOLVE", counted.treeMark(), counted.toString());
        assertEquals(List.of("Needs solve"), counted.gutter(), counted.toString());
        assertEquals(0, counted.notices(), "no underline or hover for a pending step: " + counted);
        assertTrue(
            engine.elements().stream()
                .anyMatch(e ->
                    e.name().equals("grade")
                        && engine.diagnostics().stream().anyMatch(e::contains)),
            "the scene can name the element that needs a solve");
        edt(() -> {
          view.reveal("berm");
          org.assemblyengine.studio.actions.MenuBars.dispatch(view, "plan.again");
          var message = (JLabel) ExtensionUiFixture.named(view, "statusMessage");
          assertEquals("Solve grade first.", message.getText());
          var solve = (javax.swing.JButton) ExtensionUiFixture.named(view, "statusRecovery");
          assertTrue(solve.isVisible() && solve.isEnabled());
          assertEquals("Solve", solve.getText());
          solve.doClick();
          return null;
        });
        await(
            () -> edt(() -> view.proposals().isOpen()),
            () -> "Solving grade did not open the real Earthworks review: " + engine.diagnostics());
        assertEquals("grade", edt(() -> view.elementInspector().shownElement()));
      } else {
        assertFalse(now.current(), "A refused source leaves an older design: " + now);
        assertEquals("Design changed", now.summary());
        assertTrue(now.reason().contains("Fix the findings"), now.reason());
        assertEquals("1 finding", now.lastCheck());
        assertEquals("1 error", counted.statusBar(), counted.toString());
        assertEquals(List.of("1 error"), counted.listChips(), counted.toString());
        assertEquals(List.of("error"), counted.listSeverities(), counted.toString());
        assertEquals("1", counted.treeNote(), counted.toString());
        assertEquals("grade.ae, 1 finding", counted.treeDescription(), counted.toString());
        assertEquals("ERROR", counted.treeMark(), counted.toString());
        assertEquals(1, counted.gutter().size(), counted.toString());
        assertEquals(1, counted.notices(), counted.toString());
        assertEquals(List.of(), now.treeBound(), "the tree names what the text declares");
      }
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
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
        preview.reason(),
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
    edt(() -> {
      view.editorPanel().open(Path.of("grade.ae"), 1, 1);
      return null;
    });
    await(
        () -> !edt(() -> gutter(view)).isEmpty(),
        () -> "The editor drew no mark for grade.ae: " + engine.diagnostics());
    return edt(() -> {
      var bar = FindingCount.item(engine, null);
      var tree = WorkspaceTestSupport.component(view, JTree.class);
      SiteTree.Item file = null;
      var nodes = ((DefaultMutableTreeNode) tree.getModel().getRoot()).preorderEnumeration();
      while (nodes.hasMoreElements()) {
        var item =
            SiteTreeTest.item(
                new TreePath(((DefaultMutableTreeNode) nodes.nextElement()).getPath()));
        if ("design-file".equals(item.icon()) && Path.of("grade.ae").equals(item.file()))
          file = item;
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
          view.allFindings().countChips(),
          view.allFindings().live().stream().map(f -> f.severity()).toList(),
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

  private static Object chooseGrade(WorkspaceView view) {
    view.view3dPane().setMode(ViewMode.PROFILE);
    var tree = WorkspaceTestSupport.component(view, JTree.class);
    for (int row = 0; row < tree.getRowCount(); row++) {
      var item = SiteTreeTest.item(tree.getPathForRow(row));
      if (item.declaration() != null && item.declaration().name().equals("grade"))
        tree.setSelectionPath(tree.getPathForRow(row));
      if (Path.of("grade.ae").equals(item.file())) tree.expandPath(tree.getPathForRow(row));
    }
    return null;
  }
}
