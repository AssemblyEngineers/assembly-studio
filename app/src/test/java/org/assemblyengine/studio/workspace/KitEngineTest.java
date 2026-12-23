package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.JTree;
import javax.swing.tree.DefaultMutableTreeNode;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The kit editor over the pinned engine, in a site with no extension.
class KitEngineTest {
  private static final Path KIT = Path.of("data/kits/wall.aekit");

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

  @TempDir Path temporary;

  @Test
  void aKitOpensFromTheTreeAndAPaintedCellIsSavedKeepingEveryOtherByte() throws Exception {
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
    Files.createDirectories(root.resolve(KIT).getParent());
    Files.writeString(root.resolve(KIT), TEXT);
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setEnginePath(ae);
    preferences.setSiteTrust(root, true);
    var site = DemoSite.openLocal(root);
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(site)
              .onQuit(() -> {})
              .preferences(preferences)
              .mutationRuns(new MutationRuns())
              .build();
        });
    try {
      awaitState(() -> site.lsp().state() == LanguageServer.State.READY, "the engine", 60);
      awaitState(() -> selectKit(siteTree(view)), "the kit's row in the Site tree", 30);
      edt(() -> {
        view.run("file.open-design");
        return null;
      });
      awaitState(() -> !view.kitPanes().editors().isEmpty(), "the kit's grid", 30);
      var editor = edt(() -> view.kitPanes().editors().getFirst());
      var saved =
          edt(() -> {
            assertEquals("low", editor.kit().sections().getFirst().name());
            editor.chooseFill("moss");
            editor.moveTo(1, 0);
            editor.paintCell();
            return view.kitPanes().save(editor);
          });
      assertEquals(
          java.util.Optional.empty(), saved.get(30, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(TEXT.replace("\"s.s\"", "\"sms\""), Files.readString(root.resolve(KIT)));
      edt(() -> {
        assertFalse(editor.changed());
        return null;
      });
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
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
        && "Site tree".equals(tree.getAccessibleContext().getAccessibleName())) return tree;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = siteTree(child);
        if (found != null) return found;
      }
    return null;
  }
}
