package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import org.assemblyengine.studio.serve.WorkspaceEdit.FileEdit;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.serve.WorkspaceEdit.TextEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SceneSource.DesignCells;
import org.assemblyengine.studio.view3d.View3dPaneTest;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FindingRepairNavigationTest {
  private static final String TYPO = "\"minecraft:stnoe\"";
  private static final String CORRECTED = "\"minecraft:stone\"";
  private static final Path EAST = Path.of("a-east.ae");
  private static final Path MID = Path.of("c-middle.ae");
  private static final Path WEST = Path.of("d-west.ae");
  @TempDir Path directory;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void filteredFindingNavigationAndCodeActionsUseTheirOwnRanges(Theme theme) throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine), "Install the pinned Engine runtime");
    var root = makeSite();
    var site = DemoSite.openLocal(root);
    var view = openWorkspace(site, engine, theme, 1440, 900);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(WEST));
      await(
          () ->
              WEST.equals(view.editorPanel().currentFile())
                  && !site.lsp().checkingDesign()
                  && view.allFindings().live().size() == 4,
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
    writePier(root.resolve(EAST), "east", 1, "", "minecraft:stone");
    var site = DemoSite.openLocal(root);
    var view = openWorkspace(site, engine, theme, 960, 640);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        view.editorPanel().open(EAST);
        view.run("view.findings");
        View3dPaneTest.startHeadless(view.view3dPane());
      });
      View3dPaneTest.awaitFrame(view.view3dPane());
      await(
          () ->
              EAST.equals(view.editorPanel().currentFile())
                  && view.localScene().offeringAssets()
                  && view.sceneLayers().designCells() == DesignCells.CURRENT
                  && site.lsp().designCurrent(),
          "The checked design is visible before the edit");
      long firstCompile = site.lsp().completedDesignCheck().orElseThrow().compile();
      var original = edt(view.editorPanel()::currentText);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().append("\n@"));
      var bar = edt(() -> assertInstanceOf(JComponent.class, named(view, "previewOlderBar")));
      await(
          () ->
              !site.lsp().checkingDesign()
                  && bar.isVisible()
                  && warningCaption(bar).getText().startsWith("Shapes and cells ")
                  && view.view3dPane().blockingFindingUnavailable() == null,
          "The retained drawing has a blocking finding");
      assertTrue(edt(() -> checkWarningLayout(view, bar, 960, 640)));
      capture(view, "older-preview-compact-" + theme.id());
      assertFalse(edt(() -> checkWarningLayout(view, bar, 1440, 900)));
      capture(view, "older-preview-wide-" + theme.id());
      SwingUtilities.invokeAndWait(() -> checkWarningLayout(view, bar, 960, 640));
      openWarningFindingWithKeyboard(view, bar);
      String revised = original.replace("max = [1, 1, 1]", "max = [1, 2, 1]");
      SwingUtilities.invokeAndWait(
          () -> view.editorPanel().selectedEditor().area().setText(revised));
      await(
          () ->
              site.lsp().designCurrent()
                  && site.lsp().completedDesignCheck().orElseThrow().compile() > firstCompile,
          "The revised design passes a new Engine check");
      await(
          () -> view.sceneLayers().designCells() == DesignCells.CURRENT && !bar.isVisible(),
          "The warning clears when the current cells arrive");
      capture(view, "older-preview-current-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private WorkspaceView openWorkspace(
      DemoSite site, Path engine, Theme theme, int width, int height) throws Exception {
    var root = site.root();
    var preferences = EarthworksSite.preferences(directory.resolve("state"), root, null, engine);
    preferences.setSiteContext(
        root,
        EarthworksSite.digest(root.resolve(".ae/snapshots")),
        EarthworksSite.digest(root.resolve(".ae/registry")));
    return edt(() -> {
      StudioTheme.install(theme);
      var workspace = new WorkspaceView(site, ignored -> {}, ignored -> {}, () -> {}, preferences);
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
    var preview = view.view3dPane();
    int warningBottom = SwingUtilities.convertPoint(bar, 0, bar.getHeight(), preview).y;
    assertEquals(warningBottom, preview.editBounds().y);
    assertTrue(preview.editBounds().height > bar.getHeight());
    assertTrue(view.allFindings().surface().getHeight() > 0);
    return wrapsWithoutClipping(caption);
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
    await(
        () ->
            view.editorPanel().selectedEditor().area().getCaretPosition()
                == view.editorPanel().currentText().lastIndexOf('@'),
        "The warning's focused button goes to the blocking finding");
  }

  private Path makeSite() throws Exception {
    var root = makeSiteInputs();
    writePier(root.resolve(EAST), "east", 1, "# 🌉\n", "minecraft:stnoe");
    writePier(root.resolve("b-other.ae"), "other", 2, "", "minecraft:drit");
    writePier(root.resolve(MID), "middle", 3, "# 🌉\n\n\n", "minecraft:stnoe");
    writePier(root.resolve(WEST), "west", 4, "", "minecraft:stnoe");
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

  private static void writePier(Path file, String name, int x, String prefix, String block)
      throws Exception {
    String source =
        prefix
            + """
            cells %s {
              box = { min = [%d, 1, 1] max = [%d, 1, 1] }
              block = "%s"
            }
            """
                .formatted(name, x, x, block);
    Files.writeString(file, source.replace("\n", "\r\n"));
  }

  private static void filterFindings(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.run("view.findings");
      var surface = view.allFindings().surface();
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
      var editor = view.editorPanel().selectedEditor();
      editor.area().setCaretPosition(0);
      var source =
          assertInstanceOf(
              JButton.class, named(view.allFindings().surface(), "designMessageAction"));
      assertEquals("Go to source", source.getText());
      source.doClick();
      assertSource(view, 6);
      view.reveal("middle");
      view.run("view.inspector");
      view.run("finding.open-element");
      assertSource(view, 6);
      view.reveal("middle");
      var message = named(view.elementInspector(), "inspectorElementMessage");
      var inspectorSource = assertInstanceOf(JButton.class, named(message, "designMessageAction"));
      assertEquals("Go to source", inspectorSource.getText());
      inspectorSource.doClick();
      assertSource(view, 6);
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
    return java.util.Objects.requireNonNull(diagnosticOrNull(server, code), code);
  }

  private static Diagnostic diagnosticOrNull(LanguageServer server, String code) {
    return server.diagnostics().stream()
        .filter(d -> d.file().equals(MID.toString()) && d.code().equals(code))
        .findFirst()
        .orElse(null);
  }

  private static void capture(WorkspaceView view, String name) throws Exception {
    var image =
        edt(() -> {
          layout(view);
          view.editorPanel()
              .selectedEditor()
              .component()
              .getViewport()
              .setViewPosition(new Point());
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
