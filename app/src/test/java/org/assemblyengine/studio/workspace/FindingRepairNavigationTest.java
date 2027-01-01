package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.WorkspaceEdit.FileEdit;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.serve.WorkspaceEdit.TextEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.SceneSource.DesignCells;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.View3dPaneTest;
import org.assemblyengine.studio.view3d.WorldCellPick;
import org.assemblyengine.studio.workspace.editor.FindingFix;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FindingRepairNavigationTest {
  private static final String TYPO = "\"minecraft:stnoe\"";
  private static final String CORRECTED = "\"minecraft:stone\"";
  private static final String MALFORMED_BLOCK = "@";
  private static final Path EAST = Path.of("bay/a-east.ae");
  private static final Path MID = Path.of("bay/c-middle.ae");
  private static final Path WEST = Path.of("bay/d-west.ae");
  @TempDir Path directory;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void filteredFindingNavigationAndCodeActionsUseTheirOwnRanges(Theme theme) throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine), "Install the pinned Engine runtime");
    var root = makeSite();
    WorldServeFixture.convert(engine, root);
    var site = DemoSite.openWorld(WorldServeFixture.scope(engine, root).inspection());
    var view = openWorkspace(site, engine, theme, 1440, 900);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(WEST));
      await(
          () ->
              WEST.equals(view.editorPanel().currentFile())
                  && !site.lsp().checkingDesign()
                  && FindingsTestHooks.live(view.allFindings()).size() == 4,
          "The open design and all four Engine findings");

      filterFindings(view);
      navigate(view, "F8", EAST, 4);
      navigate(view, "F8", MID, 6);
      navigate(view, "F8", WEST, 3);
      navigate(view, "shift F8", MID, 6);
      checkSourceLinks(view);
      capture(view, "finding-repair-" + theme.name().toLowerCase(Locale.ROOT));
      recheckMovedToken(view, site.lsp());
      verifyCodeAction(view, site.lsp(), root);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void retainedPreviewWarningFitsBesideAnOpenFindingsDrawer(Theme theme) throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine), "Install the pinned Engine runtime");
    var root = makeSiteInputs();
    writePier(root.resolve("a-east.ae"), "east", 1, 0, "", "minecraft:stone");
    WorldServeFixture.convert(engine, root);
    var site = DemoSite.openWorld(WorldServeFixture.scope(engine, root).inspection());
    var view = openWorkspace(site, engine, theme, 960, 640);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        view.editorPanel().open(EAST);
        view.run("view.findings");
        // The one-box snapshot has a stone floor at Y -1. Look down at it beside the pier.
        view.view3dPane().moveTo(new Camera(2.5, 0, 2.5, 0, Math.toRadians(78), 7));
        layout(view);
        View3dPaneTest.startHeadless(view.view3dPane());
      });
      View3dPaneTest.awaitFrame(view.view3dPane());
      await(
          () ->
              EAST.equals(view.editorPanel().currentFile())
                  && view.localScene().offeringAssets()
                  && !view.sceneLayers().meshes().isEmpty()
                  && view.sceneLayers().designCells() == DesignCells.CURRENT
                  && site.lsp().designCurrent(),
          "The checked design is visible before the edit");
      int ground = drawnGround(view);
      var checkedMeshes = drawnDesignTiles(view);
      long firstCompile = site.lsp().completedDesignCheck().orElseThrow().compile();
      var original = edt(view.editorPanel()::currentText);
      SwingUtilities.invokeAndWait(() ->
          view.editorPanel()
              .selectedEditor()
              .area()
              .setText(original.replace(CORRECTED, MALFORMED_BLOCK)));
      var bar = edt(() -> assertInstanceOf(JComponent.class, named(view, "previewOlderBar")));
      await(
          () ->
              !site.lsp().checkingDesign()
                  && bar.isVisible()
                  && warningCaption(bar).getText().startsWith("Shapes and cells ")
                  && view.view3dPane().blockingFindingUnavailable() == null,
          "The retained drawing has a blocking finding");
      assertEquals(checkedMeshes, drawnDesignTiles(view), "the checked design tiles are retained");
      assertTrue(edt(() -> checkWarningLayout(view, bar, 880, 640)));
      captureWarning(view, bar, ground, "older-preview-compact-" + theme.id());
      assertFalse(edt(() -> checkWarningLayout(view, bar, 1440, 900)));
      captureWarning(view, bar, ground, "older-preview-wide-" + theme.id());
      SwingUtilities.invokeAndWait(() -> checkWarningLayout(view, bar, 960, 640));
      openPreviewFindingSource(view);
      openWarningFindingWithKeyboard(view, bar);
      String revised = original.replace("max = [1, 0, 1]", "max = [1, 1, 1]");
      SwingUtilities.invokeAndWait(
          () -> view.editorPanel().selectedEditor().area().setText(revised));
      await(
          () ->
              site.lsp().designCurrent()
                  && site.lsp().completedDesignCheck().orElseThrow().compile() > firstCompile,
          "The revised design passes a new Engine check");
      await(
          () -> view.sceneLayers().designCells() == DesignCells.CURRENT && !bar.isVisible(),
          "The warning clears with the checked design current");
      View3dPaneTest.awaitCurrentSceneFrame(view.view3dPane());
      capture(view, "older-preview-current-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static List<String> drawnDesignTiles(WorkspaceView view) {
    return view.sceneLayers().designMeshes().stream()
        .filter(mesh -> mesh.quadCount() != 0)
        .map(TileMesh::key)
        .toList();
  }

  private static int drawnGround(WorkspaceView view) throws Exception {
    var pane = view.view3dPane();
    View3dPaneTest.awaitCurrentSceneFrame(pane);
    SwingUtilities.invokeAndWait(() -> {
      var hit =
          WorldCellPick.pick(
              pane.camera().targetRay(), pane.cutRegion(), view.sceneLayers().meshes());
      assertNotNull(hit);
      assertEquals(new Point(2, -1, 2), hit.cell());
    });
    var image = View3dPaneTest.paint(pane);
    int ground = image.getRGB(floorX(pane), image.getHeight() / 2);
    assertNotEquals(StudioTheme.color("surface-canvas").getRGB(), ground, "the floor is drawn");
    return ground;
  }

  /// The floor is sampled left of the middle of the pane. The selected box's size label floats to
  /// the right of the box and reaches the middle of a narrow pane, so the middle is not always
  /// floor.
  private static int floorX(JComponent pane) {
    return pane.getWidth() / 4;
  }

  private static void captureWarning(WorkspaceView view, JComponent bar, int ground, String name)
      throws Exception {
    var pane = view.view3dPane();
    View3dPaneTest.awaitCurrentSceneFrame(pane);
    var image = capture(view, name);
    SwingUtilities.invokeAndWait(() -> {
      var center = SwingUtilities.convertPoint(pane, floorX(pane), pane.getHeight() / 2, view);
      assertEquals(ground, image.getRGB(center.x, center.y), "the snapshot floor remains visible");
      var padding = SwingUtilities.convertPoint(bar, bar.getWidth() / 2, bar.getHeight() - 1, view);
      assertEquals(bar.getBackground().getRGB(), image.getRGB(padding.x, padding.y));
      assertEquals(ground, image.getRGB(padding.x, padding.y + 1), "terrain meets the warning");
    });
  }

  private WorkspaceView openWorkspace(
      DemoSite site, Path engine, Theme theme, int width, int height) throws Exception {
    var root = site.root();
    var preferences = EarthworksSite.preferences(directory.resolve("state"), root, null, engine);
    preferences.setSiteContext(
        root,
        EarthworksSite.digest(root.resolve(".ae-world/snapshots")),
        EarthworksSite.digest(root.resolve(".ae-world/registry")));
    return edt(() -> {
      StudioTheme.install(theme);
      var workspace =
          WorkspaceView.of(site)
              .changeTheme(ignored -> {})
              .onQuit(() -> {})
              .preferences(preferences)
              .build();
      workspace.setSize(width, height);
      layout(workspace);
      return workspace;
    });
  }

  private static boolean checkWarningLayout(
      WorkspaceView view, JComponent bar, int width, int height) {
    view.setSize(width, height);
    layout(view);
    assertEquals(bar.getPreferredSize().height, bar.getHeight());
    var caption = warningCaption(bar);
    var action = assertInstanceOf(JButton.class, named(bar, "previewOlderSource"));
    assertTrue(caption.getText().endsWith(" from before your last change"), caption.getText());
    assertEquals(caption.getText(), caption.getAccessibleContext().getAccessibleName());
    assertEquals(
        caption.getToolTipText(), caption.getAccessibleContext().getAccessibleDescription());
    assertTrue(caption.getToolTipText().endsWith(" update when you fix the finding."));
    assertTrue(new Rectangle(bar.getSize()).contains(caption.getBounds()));
    assertTrue(new Rectangle(bar.getSize()).contains(action.getBounds()));
    assertFalse(action.getBounds().intersects(caption.getBounds()));
    assertEquals(action.getPreferredSize(), action.getSize());
    assertTrue(bar.isOpaque());
    assertEquals(StudioTheme.color("warning-bg"), bar.getBackground());
    assertEquals(StudioTheme.color("warning-text"), caption.getForeground());
    assertEquals(StudioTheme.color("accent-text"), action.getForeground());
    var preview = view.view3dPane();
    int warningBottom = SwingUtilities.convertPoint(bar, 0, bar.getHeight(), preview).y;
    assertEquals(warningBottom, preview.editBounds().y);
    assertTrue(preview.editBounds().height > bar.getHeight());
    assertTrue(FindingsTestHooks.surface(view.allFindings()).getHeight() > 0);
    return wrapsWithoutClipping(caption);
  }

  private static void openPreviewFindingSource(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var action = assertInstanceOf(JButton.class, named(view.view3dPane(), "designMessageAction"));
      assertEquals("Go to source", action.getText());
      view.editorPanel().selectedEditor().area().setCaretPosition(0);
      action.doClick(0);
    });
    await(() -> atBadBlock(view), "Go to source reaches the invalid block value");
  }

  private static JTextArea warningCaption(JComponent bar) {
    return assertInstanceOf(JTextArea.class, named(bar, "previewOlderCaption"));
  }

  private static boolean wrapsWithoutClipping(JTextArea caption) {
    try {
      var last = caption.modelToView2D(caption.getDocument().getLength());
      assertTrue(last.getX() <= caption.getWidth(), last.toString());
      assertTrue(last.getMaxY() <= caption.getHeight(), last.toString());
      return last.getY() > caption.modelToView2D(0).getY();
    } catch (BadLocationException failure) {
      throw new AssertionError(failure);
    }
  }

  private static void openWarningFindingWithKeyboard(WorkspaceView view, JComponent bar)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var button = assertInstanceOf(JButton.class, named(bar, "previewOlderSource"));
      assertEquals("scene.open-blocking-finding", button.getClientProperty("studio.actionId"));
      assertEquals("Show finding", button.getAccessibleContext().getAccessibleName());
      assertTrue(button.isFocusable());
      view.editorPanel().selectedEditor().area().setCaretPosition(0);
      for (int phase : List.of(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
        var event = new KeyEvent(button, phase, 0, 0, KeyEvent.VK_SPACE, ' ');
        var key = KeyStroke.getKeyStrokeForEvent(event);
        var binding = button.getInputMap(JComponent.WHEN_FOCUSED).get(key);
        assertTrue(
            SwingUtilities.notifyAction(button.getActionMap().get(binding), key, event, button, 0));
      }
    });
    await(() -> atBadBlock(view), "The warning's focused button goes to the invalid block value");
  }

  private static boolean atBadBlock(WorkspaceView view) {
    return EAST.equals(view.editorPanel().currentFile())
        && view.editorPanel().selectedEditor().area().getCaretPosition()
            == view.editorPanel().currentText().indexOf(MALFORMED_BLOCK);
  }

  private Path makeSite() throws Exception {
    var root = makeSiteInputs();
    writePier(root.resolve("a-east.ae"), "east", 1, 1, "# 🌉\n", "minecraft:stnoe");
    writePier(root.resolve("b-other.ae"), "other", 2, 1, "", "minecraft:drit");
    writePier(root.resolve("c-middle.ae"), "middle", 3, 1, "# 🌉\n\n\n", "minecraft:stnoe");
    writePier(root.resolve("d-west.ae"), "west", 4, 1, "", "minecraft:stnoe");
    return root;
  }

  private Path makeSiteInputs() throws Exception {
    var fixture =
        TestEngine.projectRoot().resolve("app/src/test/resources/contracts/plan-directory/one-box");
    var root = Files.createDirectory(directory.resolve("site")).toRealPath();
    Files.copy(fixture.resolve("site.ae"), root.resolve("site.ae"));
    for (var member : List.of(".ae/registry", ".ae/snapshots")) {
      var input = EarthworksSite.inputFile(fixture.resolve(member));
      Files.copy(input, Files.createDirectories(root.resolve(member)).resolve(input.getFileName()));
    }
    return root;
  }

  private static void writePier(Path file, String name, int x, int y, String prefix, String block)
      throws Exception {
    String source =
        prefix
            + """
            cells %s {
              box = { min = [%d, %d, 1] max = [%d, %d, 1] }
              block = "%s"
            }
            """
                .formatted(name, x, y, x, y, block);
    Files.writeString(file, source.replace("\n", "\r\n"));
  }

  private static void filterFindings(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.run("view.findings");
      var surface = FindingsTestHooks.surface(view.allFindings());
      assertInstanceOf(JTextField.class, named(surface, "findingsQuery")).setText("stnoe");
      var rows = WorkspaceTestSupport.component(surface, JList.class).getAccessibleContext();
      var places = List.of(EAST + ":4", MID + ":6", WEST + ":3");
      assertEquals(places.size(), rows.getAccessibleChildrenCount());
      for (int i = 0; i < places.size(); i++) {
        var label = rows.getAccessibleChild(i).getAccessibleContext().getAccessibleName();
        assertTrue(label.contains(places.get(i)), label);
      }
    });
  }

  private static void navigate(WorkspaceView view, String shortcut, Path file, int line)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      var key = KeyStroke.getKeyStroke(shortcut);
      var action = area.getInputMap(JComponent.WHEN_FOCUSED).get(key);
      area.getActionMap().get(action).actionPerformed(new ActionEvent(area, 0, shortcut));
    });
    await(
        () ->
            file.equals(view.editorPanel().currentFile())
                && view.editorPanel().selectedEditor().cardOpen(),
        "Finding card in " + file);
    SwingUtilities.invokeAndWait(() -> {
      assertSource(view, line);
      var editor = view.editorPanel().selectedEditor();
      assertTrue(editor.hasFindingAt(line - 1), "Editor mark on the block value");
      assertFalse(editor.hasFindingAt(line - 3), "No editor mark on the declaration name");
      var notice = editor.area().getParserNotices().getFirst();
      assertEquals(line - 1, notice.getLine());
      assertEquals(
          TYPO,
          editor
              .area()
              .getText()
              .substring(notice.getOffset(), notice.getOffset() + notice.getLength()));
    });
  }

  private static void checkSourceLinks(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var camera = view.view3dPane().camera();
      var editor = view.editorPanel().selectedEditor();
      editor.area().setCaretPosition(0);
      var source =
          assertInstanceOf(
              JButton.class,
              named(FindingsTestHooks.surface(view.allFindings()), "designMessageAction"));
      assertEquals("Go to source", source.getText());
      source.doClick();
      assertSource(view, 6);
      view.reveal("bay.middle");
      view.run("view.inspector");
      view.run("finding.open-element");
      assertSource(view, 6);
      view.reveal("bay.middle");
      var message = named(view.elementInspector(), "inspectorElementMessage");
      var inspectorSource = assertInstanceOf(JButton.class, named(message, "designMessageAction"));
      assertEquals("Go to source", inspectorSource.getText());
      inspectorSource.doClick();
      assertSource(view, 6);
      assertEquals(
          camera, view.view3dPane().camera(), "finding links go to source, not to a place");
    });
  }

  private static void assertSource(WorkspaceView view, int line) {
    var editor = view.editorPanel();
    assertEquals(line, editor.caretLine());
    assertEquals(
        editor.currentText().indexOf(TYPO), editor.selectedEditor().area().getCaretPosition());
  }

  private static void verifyCodeAction(WorkspaceView view, LanguageServer server, Path root)
      throws Exception {
    var finding = diagnostic(server, "AE5001");
    assertEquals(3, finding.line(), "The finding's Engine identity is the declaration name");
    var reply =
        server
            .request(
                "textDocument/codeAction",
                Map.of(
                    "textDocument", Map.of("uri", root.resolve(MID).toUri().toString()),
                    "range", FindingFix.range(finding),
                    "context", Map.of("diagnostics", List.of())))
            .get(15, TimeUnit.SECONDS);
    var offer = FindingFix.read(reply, finding, root, MID);
    var fix = assertInstanceOf(FindingFix.class, offer.fix(), offer.reason());
    var edit = fix.workspaceEdit(server.fileVersions().get(finding.file()));
    var change = assertInstanceOf(FileEdit.class, edit.changes().getFirst());
    assertEquals(root.resolve(MID).toUri().toString(), change.uri());
    assertEquals(
        List.of(new TextEdit(new Range(new Position(5, 10), new Position(5, 27)), CORRECTED)),
        change.edits());
    String before = Files.readString(root.resolve(MID));
    var range = finding.displayRange(before);
    int start = range.offsetIn(before);
    SwingUtilities.invokeAndWait(() ->
        view.editorPanel()
            .selectedEditor()
            .area()
            .replaceRange(
                change.edits().getFirst().newText(), start, start + range.end() - range.start()));
    await(() -> diagnosticOrNull(server, "AE5001") == null, "Recheck after replacing the block");
    assertEquals(before.replace(TYPO, CORRECTED), edt(view.editorPanel()::currentText));
    assertEquals(before, Files.readString(root.resolve(MID)));
    recheckSyntax(view, server, before.replace(TYPO, "\"🌉\" @"));
  }

  private static void recheckMovedToken(WorkspaceView view, LanguageServer server)
      throws Exception {
    var original = diagnostic(server, "AE5001");
    String before = edt(view.editorPanel()::currentText);
    String comment = "  # Edited in the buffer\r\n";
    int offset = before.indexOf("  block");
    SwingUtilities.invokeAndWait(() -> {
      view.editorPanel().selectedEditor().area().insert(comment, offset);
      view.goTo(original);
      assertEquals(4, view.editorPanel().caretLine(), "The old repair range is for the saved text");
    });
    String moved = before.substring(0, offset) + comment + before.substring(offset);
    await(() -> hasRepairAt(server, moved, 6), "The Engine checked the moved block value");
    SwingUtilities.invokeAndWait(() -> {
      view.goTo(diagnostic(server, "AE5001"));
      assertSource(view, 7);
      view.editorPanel()
          .selectedEditor()
          .area()
          .replaceRange("", offset, offset + comment.length());
    });
    await(() -> hasRepairAt(server, before, 5), "The Engine rechecked the original block value");
  }

  private static boolean hasRepairAt(LanguageServer server, String text, int line) {
    var finding = diagnosticOrNull(server, "AE5001");
    return finding != null && finding.displayRange(text).line() == line;
  }

  private static void recheckSyntax(WorkspaceView view, LanguageServer server, String malformed)
      throws Exception {
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().setText(malformed));
    await(() -> diagnosticOrNull(server, "AE1001") != null, "Syntax finding in the edited buffer");
    var syntax = diagnostic(server, "AE1001");
    assertEquals(syntax.primaryRange(), syntax.displayRange(malformed));
    assertEquals(malformed.indexOf('@'), syntax.primaryRange().offsetIn(malformed));
    SwingUtilities.invokeAndWait(() -> {
      view.goTo(syntax);
      assertEquals(
          malformed.indexOf('@'), view.editorPanel().selectedEditor().area().getCaretPosition());
    });
  }

  private static Diagnostic diagnostic(LanguageServer server, String code) {
    return Objects.requireNonNull(diagnosticOrNull(server, code), code);
  }

  private static Diagnostic diagnosticOrNull(LanguageServer server, String code) {
    return server.diagnostics().stream()
        .filter(d -> d.file().equals(MID.toString()) && d.code().equals(code))
        .findFirst()
        .orElse(null);
  }

  private static BufferedImage capture(WorkspaceView view, String name) throws Exception {
    var image =
        edt(() -> {
          layout(view);
          view.editorPanel()
              .selectedEditor()
              .component()
              .getViewport()
              .setViewPosition(new java.awt.Point());
          var frame =
              new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_RGB);
          var graphics = frame.createGraphics();
          try {
            view.printAll(graphics);
          } finally {
            graphics.dispose();
          }
          return frame;
        });
    var output = Files.createDirectories(Path.of(System.getProperty("studio.screenshots")));
    ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
    return image;
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static void await(BooleanSupplier ready, String description) throws Exception {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (System.nanoTime() < until) {
      if (edt(ready::getAsBoolean)) return;
      Thread.sleep(20);
    }
    assertTrue(edt(ready::getAsBoolean), description);
  }
}
