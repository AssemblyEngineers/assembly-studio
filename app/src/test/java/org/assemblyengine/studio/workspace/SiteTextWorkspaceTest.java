package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorSearch;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SiteTextWorkspaceTest {
  private static final Path SITE = Path.of("site.ae");
  private static final Path README = Path.of("README");
  private static final Path NOTES = Path.of("records/notes.json");
  private static final String NOTES_TEXT = "{ \"walkway\": \"Check the east side\" }\n";

  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void pickerAndTreeOpenAndSavePlainSiteFiles(Theme theme) throws Exception {
    var root = plainTextSite();
    var model = DemoSite.openLocal(root);
    var view =
        onEdt(() -> {
          StudioTheme.install(theme);
          return new WorkspaceView(model);
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      assertEquals(List.of(SITE, README), model.editorFiles());
      Files.writeString(root.resolve(NOTES), NOTES_TEXT);
      awaitState(() -> model.editorFiles().contains(NOTES), "the new notes file in the site", 15);

      SwingUtilities.invokeAndWait(() -> selectReadmeInPicker(view));
      awaitState(() -> README.equals(view.editorPanel().currentFile()), "the README tab", 15);
      SwingUtilities.invokeAndWait(() -> editAndSaveReadme(view, model));
      awaitState(() -> !view.editorPanel().currentDirty(), "the README save", 15);
      assertEquals("Site notes\nCheck the gate.\n", Files.readString(root.resolve(README)));

      SwingUtilities.invokeAndWait(() -> selectNotesInTree(view));
      awaitState(() -> NOTES.equals(view.editorPanel().currentFile()), "the notes tab", 15);
      onEdt(() -> {
        assertEquals(NOTES_TEXT, view.editorPanel().currentText());
        assertFalse(view.editorPanel().currentIsDesignFile());
        screenshot(view, "site-text-workspace-" + theme.id());
        var picker = view.filePicker();
        picker.search().setText("records");
        assertEquals(NOTES, picker.results().getSelectedValue());
        screenshot(new Popover(picker), "site-text-picker-" + theme.id());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private Path plainTextSite() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site"));
    var state = Files.createDirectories(root.resolve(".ae/studio"));
    var nested = Files.createDirectories(root.resolve("records"));
    Files.writeString(root.resolve(SITE), "site village {}\n");
    Files.writeString(root.resolve(README), "Site notes\n");
    Files.writeString(state.resolve("annotations.json"), "[]");
    Files.write(nested.resolve("picture.dat"), new byte[] {0, 1, 3});
    return root;
  }

  private static void selectReadmeInPicker(WorkspaceView view) {
    var picker = view.filePicker();
    var search = picker.search();
    search.setText("readme");
    assertEquals(README, picker.results().getSelectedValue());
    var choose = search.getInputMap().get(KeyStroke.getKeyStroke("ENTER"));
    search
        .getActionMap()
        .get(choose)
        .actionPerformed(new ActionEvent(search, ActionEvent.ACTION_PERFORMED, ""));
  }

  private static void editAndSaveReadme(WorkspaceView view, DemoSite model) {
    var editor = view.editorPanel();
    assertEquals("Site notes\n", editor.currentText());
    assertFalse(editor.currentIsDesignFile());
    assertEquals("Open a design file first.", view.unavailableReason("edit.complete"));
    assertTrue(editor.canSearch());
    assertFalse(editor.textCommands().canToggleComment());
    assertFalse(model.lsp().fileVersions().containsKey(README.toString()));
    editor.selectedEditor().area().append("Check the gate.\n");
    assertFalse(editor.hasUnsavedDesignFiles());
    assertTrue(editor.currentDirty());
    view.run("file.save");
  }

  private static void selectNotesInTree(WorkspaceView view) {
    var tree = find(view, JTree.class);
    assertNotNull(tree);
    var rootNode = (DefaultMutableTreeNode) tree.getModel().getRoot();
    var rows = rootNode.breadthFirstEnumeration().asIterator();
    while (rows.hasNext()) {
      var node = (DefaultMutableTreeNode) rows.next();
      if (node.getUserObject() instanceof SiteTree.Item item && NOTES.equals(item.file())) {
        assertTrue(node.isLeaf());
        tree.setSelectionPath(new TreePath(node.getPath()));
        return;
      }
    }
    throw new AssertionError("The text file did not appear in Site");
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void undoReplaceAllAfterFollowingAnEngineFinding(Theme theme) throws Exception {
    var fixture =
        EarthworksWorkspaceFixture.copyTo(temporary.resolve("site"), temporary.resolve("state"));
    var model = fixture.world();
    var view = fixture.open(theme, model);
    try {
      onEdt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      WorkspaceTestSupport.awaitLoaded(view);
      EngineWaits.await(
          model.lsp(),
          () -> model.lsp().state() == LanguageServer.State.READY,
          "the engine to check the original source");
      var assembly = Path.of("bay/assembly.ae");
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(assembly));
      awaitState(
          () -> assembly.equals(view.editorPanel().currentFile()), "the assembly header", 15);
      var original = Files.readString(fixture.site().resolve(assembly));
      SwingUtilities.invokeAndWait(() -> replaceBoundsWithUnexpectedToken(view, original));
      awaitState(
          () ->
              FindingsTestHooks.live(view.allFindings()).stream()
                  .anyMatch(SiteTextWorkspaceTest::unexpectedAt),
          "the engine finding Unexpected @ on bay/assembly.ae",
          15);
      SwingUtilities.invokeAndWait(() -> {
        openUnexpectedTokenFinding(view);
        var editor = view.editorPanel();
        assertEquals(3, editor.caretLine());
        undoFromSourceShortcut(editor);
        assertEquals(original, editor.currentText());
        assertFalse(editor.currentDirty());
        assertFalse(editor.textCommands().canUndo());
        assertTrue(editor.textCommands().redo());
        assertEquals(original.replace("bounds", "@"), editor.currentText());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void replaceBoundsWithUnexpectedToken(WorkspaceView view, String original) {
    var editor = view.editorPanel();
    assertEquals(original, editor.currentText());
    EditorCompositionTest.composeAt(editor.selectedEditor(), original.indexOf("bounds"));
    var search = find(editor, EditorSearch.class);
    assertNotNull(search);
    editor.showReplace();
    search.setQuery("bounds");
    search.setReplacement("@");
    findButton(search, "Replace all").doClick(0);
    assertEquals(original.replace("bounds", "@"), editor.currentText());
    findButton(search, "Close").doClick(0);
  }

  private static void openUnexpectedTokenFinding(WorkspaceView view) {
    var findings = view.allFindings();
    var problem =
        FindingsTestHooks.live(findings).stream()
            .filter(SiteTextWorkspaceTest::unexpectedAt)
            .findFirst()
            .orElseThrow();
    assertTrue(findings.select(problem));
    var goToSource = findButton(FindingsTestHooks.surface(findings), "Go to source");
    assertNotNull(goToSource);
    goToSource.doClick(0);
  }

  private static void undoFromSourceShortcut(EditorPanel editor) {
    var area = editor.selectedEditor().area();
    var focus =
        new DefaultKeyboardFocusManager() {
          @Override
          public Component getFocusOwner() {
            return area;
          }
        };
    var prior = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
    try {
      var undo = area.getInputMap().get(Actions.get("edit.undo").keyStroke());
      assertEquals("edit.undo", undo);
      area.getActionMap()
          .get(undo)
          .actionPerformed(new ActionEvent(area, ActionEvent.ACTION_PERFORMED, "edit.undo"));
    } finally {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(prior);
    }
  }

  private static boolean unexpectedAt(Finding finding) {
    return finding.diagnostic() != null
        && finding.diagnostic().file().equals("bay/assembly.ae")
        && "Unexpected @".equals(FindingCopy.title(finding));
  }

  private static void screenshot(Container surface, String name) throws java.io.IOException {
    if (surface instanceof WorkspaceView) surface.setSize(1440, 900);
    else surface.setSize(surface.getPreferredSize());
    layout(surface);
    var image =
        new BufferedImage(surface.getWidth(), surface.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    surface.paint(graphics);
    graphics.dispose();
    var output = Files.createDirectories(Path.of(System.getProperty("studio.screenshots")));
    ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
  }

  private static void layout(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private static JButton findButton(Component root, String name) {
    if (root instanceof JButton button && name.equals(button.getText())) return button;
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var button = findButton(child, name);
        if (button != null) return button;
      }
    }
    return null;
  }

  private static <T extends Component> T find(Component root, Class<T> type) {
    if (type.isInstance(root)) return type.cast(root);
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var component = find(child, type);
        if (component != null) return component;
      }
    }
    return null;
  }
}
