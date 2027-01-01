package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The kit editor over the pinned engine, in a site with no extension.
class KitEngineTest {
  private static final Path KIT = Path.of("bay/data/kits/wall.aekit");

  // A part before the sections, the kit block after them and its members out of canonical order.
  // Painting must keep all of it, the comments and the tabs included.
  private static final String TEXT =
      """
      # The look of a low wall.
      part post {
      \tcells = [ { at = [0, 0, 0] role = moss } ] # one block
      }

      section low {
      \tat = [0, 1]\t# the path
      \tbay = 1
      \trows = [ "s.s", # top
      \t\t# a comment between rows
      \t\t"sss" ]
      }

      kit wall {
      \tlegend = {
      \t\t# the body
      \t\ts = stone # grey
      \t\tm = moss
      \t}
      \tversion = 1
      \troles = { stone = "minecraft:stone" moss = "minecraft:moss_block" }
      }
      """;

  private static final String PAINTED = TEXT.replace("\"s.s\"", "\"sms\"");

  @TempDir Path temporary;

  @Test
  void aKitOpensFromTheTreeAndAPaintedCellIsSavedKeepingEveryOtherByte() throws Exception {
    try (var opened = openGrid()) {
      var view = opened.view();
      var editor = edt(() -> view.kitPanes().editors().getFirst());
      var saved =
          edt(() -> {
            paintMossBesideStone(editor);
            return view.kitPanes().save(editor);
          });
      assertEquals(
          java.util.Optional.empty(), saved.get(30, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(PAINTED, Files.readString(opened.root().resolve(KIT)));
      edt(() -> {
        assertFalse(editor.changed());
        return null;
      });
    }
  }

  @Test
  void aPaintedCellAndAPartEditedAsTextAreSavedInOneFile() throws Exception {
    try (var opened = openGrid()) {
      var view = opened.view();
      var editor = edt(() -> view.kitPanes().editors().getFirst());
      edt(() -> {
        paintMossBesideStone(editor);
        view.kitPanes().focusOwnerForTest(() -> editor);
        view.run("kit.switch-view");
        return null;
      });
      awaitState(
          () -> {
            var area = view.editorPanel().selectedEditor();
            return KIT.equals(view.editorPanel().currentFile())
                && PAINTED.equals(area.area().getText())
                && area.area().getCaretPosition() > 0;
          },
          "the painted cell's place in the text",
          30);
      edt(() -> {
        view.kitPanes().focusOwnerForTest(() -> null);
        var area = view.editorPanel().selectedEditor().area();
        assertEquals(PAINTED.indexOf("\"sms\"") + 2, area.getCaretPosition());
        int part = PAINTED.indexOf("role = moss") + "role = ".length();
        area.replaceRange("stone", part, part + "moss".length());
        view.run("file.save");
        return null;
      });

      var both = PAINTED.replace("role = moss", "role = stone");
      awaitState(() -> both.equals(read(opened.root())), "one file with both changes", 30);
      awaitState(
          () -> !editor.changed() && both.equals(editor.text()), "the grid of the saved text", 30);
    }
  }

  private static void paintMossBesideStone(KitEditor editor) {
    assertEquals("low", editor.kit().sections().getFirst().name());
    editor.chooseFill("moss");
    editor.moveTo(1, 0);
    editor.paintCell();
  }

  private static String read(Path root) {
    try {
      return Files.readString(root.resolve(KIT));
    } catch (IOException failure) {
      // A file caught while it is replaced. The wait looks again.
      return null;
    }
  }

  private record Opened(WorkspaceView view, Path root) implements AutoCloseable {
    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(interrupted);
      } catch (InvocationTargetException failure) {
        throw new IllegalStateException(failure.getCause());
      }
    }
  }

  /// A window on the kit with its grid open from the World tree.
  private Opened openGrid() throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var root = Files.createDirectories(temporary.resolve("site")).toRealPath();
    Files.writeString(
        root.resolve("site.ae"),
        """
        site kit_yard {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [15, 15, 15] }
        }
        """);
    var original = root.resolve(Path.of("bay").relativize(KIT));
    Files.createDirectories(original.getParent());
    Files.writeString(original, TEXT);
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    WorldServeFixture.convert(ae, root);
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setEnginePath(ae);
    preferences.setSiteTrust(root, true);
    var site = DemoSite.openWorld(WorldServeFixture.scope(ae, root).inspection());
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(site)
              .onQuit(() -> {})
              .preferences(preferences)
              .mutationRuns(new MutationRuns())
              .build();
        });
    var opened = new Opened(view, root);
    try {
      awaitState(() -> site.lsp().state() == LanguageServer.State.READY, "the engine", 60);
      awaitState(() -> selectKit(siteTree(view)), "the kit's row in the World tree", 30);
      edt(() -> {
        view.run("file.open-design");
        return null;
      });
      awaitState(() -> !view.kitPanes().editors().isEmpty(), "the kit's grid", 30);
      return opened;
    } catch (Exception | Error failure) {
      opened.close();
      throw failure;
    }
  }

  private static boolean selectKit(JTree tree) {
    for (int row = 0; row < tree.getRowCount(); row++) {
      var node = (DefaultMutableTreeNode) tree.getPathForRow(row).getLastPathComponent();
      if (node.getUserObject() instanceof SiteTree.Item item && KIT.equals(item.file())) {
        tree.setSelectionRow(row);
        return true;
      }
      tree.expandRow(row);
    }
    return false;
  }

  private static JTree siteTree(Component component) {
    if (component instanceof JTree tree
        && "World tree".equals(tree.getAccessibleContext().getAccessibleName())) return tree;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = siteTree(child);
        if (found != null) return found;
      }
    return null;
  }
}
