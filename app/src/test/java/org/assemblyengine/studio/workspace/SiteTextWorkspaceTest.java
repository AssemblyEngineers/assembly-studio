package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JTree;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SiteTextWorkspaceTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void pickerAndTreeOpenAndSavePlainSiteFiles(Theme theme) throws Exception {
    var root = Files.createDirectory(temporary.resolve("site"));
    var state = Files.createDirectories(root.resolve(".ae/studio"));
    var nested = Files.createDirectories(root.resolve("records"));
    Files.writeString(root.resolve("site.ae"), "site village {}\n");
    Files.writeString(root.resolve("README"), "Site notes\n");
    Files.writeString(state.resolve("annotations.json"), "[]");
    Files.write(nested.resolve("picture.dat"), new byte[] {0, 1, 3});
    var model = DemoSite.openLocal(root);
    var readme = Path.of("README");
    var notes = Path.of("records/notes.json");
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          return new WorkspaceView(model);
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      assertEquals(java.util.List.of(Path.of("site.ae"), readme), model.editorFiles());
      Files.writeString(root.resolve(notes), "{ \"walkway\": \"Check the east side\" }\n");
      await(() -> model.editorFiles().contains(notes));
      edt(() -> {
        var picker = view.filePicker();
        picker.search().setText("readme");
        assertEquals(readme, picker.results().getSelectedValue());
        var choose = picker.search().getInputMap().get(javax.swing.KeyStroke.getKeyStroke("ENTER"));
        picker
            .search()
            .getActionMap()
            .get(choose)
            .actionPerformed(new ActionEvent(picker.search(), ActionEvent.ACTION_PERFORMED, ""));
        return null;
      });
      await(() -> readme.equals(view.editorPanel().currentFile()));
      edt(() -> {
        var editor = view.editorPanel();
        assertEquals("Site notes\n", editor.currentText());
        assertFalse(editor.currentIsDesignFile());
        assertEquals("Open a design file first.", view.unavailableReason("edit.complete"));
        assertTrue(editor.canSearch());
        assertFalse(editor.canToggleCommentCurrent());
        assertFalse(model.lsp().fileVersions().containsKey(readme.toString()));
        var area = editor.selectedEditor().area();
        area.append("Check the gate.\n");
        assertFalse(editor.hasUnsavedDesignFiles());
        assertTrue(editor.currentDirty());
        view.run("file.save");
        return null;
      });
      await(() -> !view.editorPanel().currentDirty());
      assertEquals("Site notes\nCheck the gate.\n", Files.readString(root.resolve(readme)));
      edt(() -> {
        var tree = find(view, JTree.class);
        assertNotNull(tree);
        var rootNode = (DefaultMutableTreeNode) tree.getModel().getRoot();
        var rows = rootNode.breadthFirstEnumeration().asIterator();
        while (rows.hasNext()) {
          var node = (DefaultMutableTreeNode) rows.next();
          if (node.getUserObject() instanceof SiteTree.Item item && notes.equals(item.file())) {
            assertTrue(node.isLeaf());
            tree.setSelectionPath(new TreePath(node.getPath()));
            return null;
          }
        }
        throw new AssertionError("The text file did not appear in Site");
      });
      await(() -> notes.equals(view.editorPanel().currentFile()));
      edt(() -> {
        assertEquals(
            "{ \"walkway\": \"Check the east side\" }\n", view.editorPanel().currentText());
        assertFalse(view.editorPanel().currentIsDesignFile());
        screenshot(view, "site-text-workspace-" + theme.id());
        var picker = view.filePicker();
        picker.search().setText("records");
        assertEquals(notes, picker.results().getSelectedValue());
        screenshot(
            new org.assemblyengine.studio.ui.Popover(picker), "site-text-picker-" + theme.id());
        return null;
      });
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void undoReplaceAllAfterFollowingAnEngineFinding(Theme theme) throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var source =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(source.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to drive the full workspace");
    var root = Files.createDirectory(temporary.resolve("site"));
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var relative = source.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = root.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    var model = DemoSite.openLocal(root);
    var state = Files.createDirectory(temporary.resolve("state"));
    var consent = Files.createDirectory(state.resolve("extension-consent"));
    var pins = Json.object(Json.object(Json.read(root.resolve("ae.lock"))).get("components"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(ae);
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          return new WorkspaceView(model, ignored -> {}, ignored -> {}, null, preferences);
        });
    try {
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      WorkspaceTestSupport.awaitLoaded(view);
      await(() -> model.lsp().state() == LanguageServer.State.READY);
      var original = Files.readString(root.resolve("site.ae"));
      edt(() -> {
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
        return null;
      });
      await(() -> view.allFindings().live().stream().anyMatch(SiteTextWorkspaceTest::unexpectedAt));
      edt(() -> {
        var findings = view.allFindings();
        var problem =
            findings.live().stream()
                .filter(SiteTextWorkspaceTest::unexpectedAt)
                .findFirst()
                .orElseThrow();
        assertTrue(findings.select(problem));
        var goToSource = findButton(findings.surface(), "Go to source");
        assertNotNull(goToSource);
        goToSource.doClick(0);
        var editor = view.editorPanel();
        assertEquals(5, editor.caretLine());
        var area = editor.selectedEditor().area();
        var focus =
            new DefaultKeyboardFocusManager() {
              @Override
              public Component getFocusOwner() {
                return area;
              }
            };
        var priorFocus = KeyboardFocusManager.getCurrentKeyboardFocusManager();
        KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
        try {
          var undo = area.getInputMap().get(Actions.get("edit.undo").keyStroke());
          assertEquals("edit.undo", undo);
          area.getActionMap()
              .get(undo)
              .actionPerformed(new ActionEvent(area, ActionEvent.ACTION_PERFORMED, "edit.undo"));
        } finally {
          KeyboardFocusManager.setCurrentKeyboardFocusManager(priorFocus);
        }
        assertEquals(original, editor.currentText());
        assertFalse(editor.currentDirty());
        assertFalse(editor.canUndoCurrent());
        assertTrue(editor.redoCurrent());
        assertEquals(original.replace("bounds", "@"), editor.currentText());
        return null;
      });
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static boolean unexpectedAt(org.assemblyengine.studio.findings.Findings.Finding finding) {
    return finding.diagnostic() != null
        && finding.diagnostic().file().equals("site.ae")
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

  private static void await(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (!edt(condition::getAsBoolean) && System.nanoTime() < deadline) Thread.sleep(20);
    assertTrue(edt(condition::getAsBoolean));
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
