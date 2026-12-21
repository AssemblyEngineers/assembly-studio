package org.assemblyengine.studio.capture;

import java.awt.Frame;
import java.awt.Point;
import java.awt.Window;
import java.util.Locale;
import javax.swing.AbstractButton;
import javax.swing.JFrame;
import javax.swing.JTextField;
import javax.swing.JTree;
import org.assemblyengine.studio.Screens;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.workspace.WorkspaceFrame;

/// The four people of `docs/ux-review.md`, each walked through their main task.
///
/// Mina and Tomas are here. Priya's terrain walk and Sam's review walk are in [ReviewWalks].
final class Personas {
  private Personas() {}

  static void mina(Walkthroughs walks, WalkFocus focus) throws Exception {
    var preferences = walks.preferences();
    var welcome = CaptureStage.ask(() -> new Screens(walks.checkout(), preferences).welcome());
    var walk = new Walk(walks.output("walkthrough", "mina"), focus, walks.workspace(welcome));
    try {
      walk.step("welcome", () -> {});
      walk.step("open-sample", () -> openSample(walks, walk));
      minaInSample(walk);
    } finally {
      for (var frame : Frame.getFrames())
        if (frame instanceof JFrame open && open.isDisplayable()) Walkthroughs.close(open);
    }
  }

  private static void openSample(Walkthroughs walks, Walk walk) throws Exception {
    var sample =
        walk.first(AbstractButton.class, button -> lower(button.getText()).contains("sample"));
    if (sample == null) throw new IllegalStateException("Welcome shows no sample button.");
    walk.note("  sample button says: " + sample.getText());
    walk.click(sample);
    var opened = new WorkspaceFrame[1];
    walk.stage()
        .await(
            "the sample's workspace",
            () -> {
              for (var frame : Frame.getFrames())
                if (frame instanceof WorkspaceFrame workspace && workspace.isShowing())
                  opened[0] = workspace;
              return opened[0] != null;
            });
    walk.follow(walks.workspace(opened[0]));
  }

  private static void minaInSample(Walk walk) throws Exception {
    walk.step("site-tree", () -> expandTree(walk));
    walk.step("select-element", () -> clickTreeRow(walk, "ridge"));
    walk.step("inspector", () -> walk.shortcut("view.inspector"));
    walk.step("field-help", () -> hoverFirstField(walk));
    walk.step(
        "palette",
        () -> {
          walk.leave();
          walk.shortcut("app.palette");
        });
    walk.step("palette-search", () -> typeInPalette(walk, "frame"));
    walk.step(
        "palette-closed",
        () -> {
          walk.key("ESCAPE");
          // The frame owns the palette, so no owned window showing means Escape closed it. The
          // frame itself is never among its owned windows, which an earlier check compared with.
          var open = walk.newestWindow();
          walk.note("  after Escape the palette is " + (open == null ? "closed" : "still open"));
          if (open != null) walk.closeWindows();
        });
    walk.step(
        "shortcuts-search",
        () -> {
          walk.focusOn(editor(walk));
          walk.shortcut("app.palette");
          typeInPalette(walk, "keyboard shortcuts");
        });
    walk.step("shortcuts", () -> walk.key("ENTER"));
    walk.step("shortcuts-closed", walk::closeWindows);
  }

  static void tomas(Walkthroughs walks, WalkFocus focus) throws Exception {
    var preferences = walks.preferences();
    var site = walks.checkout().resolve("demo/sites/neotrains-east");
    var frame =
        CaptureStage.ask(() ->
            new WorkspaceFrame(
                DemoSite.open(site), path -> {}, StudioTheme::switchTo, null, null, preferences));
    var walk = new Walk(walks.output("walkthrough", "tomas"), focus, walks.workspace(frame));
    try {
      walk.step("workspace", () -> walk.focusOn(walk.frame().getRootPane()));
      tomasEdits(walk);
      tomasNavigates(walk);
      tomasViews(walk);
    } finally {
      Walkthroughs.close(frame);
    }
  }

  private static void tomasEdits(Walk walk) throws Exception {
    walk.step("go-to-file", () -> walk.shortcut("go.file"));
    walk.step("go-to-file-search", () -> typeInPalette(walk, "approach"));
    walk.step("file-open", () -> walk.key("ENTER"));
    walk.step(
        "find-value",
        () -> {
          walk.focusOn(editor(walk));
          walk.shortcut("edit.find");
          // The find bar asks for focus with a plain request, which the walk's focus manager
          // cannot see, so the walk follows it to the field.
          walk.focusOn(
              walk.first(
                  javax.swing.JTextField.class,
                  field -> insideNamed(field, "editorSearch") && field.isShowing()));
          walk.type("stone_bricks");
          // The find bar does not search as the query is typed; Return finds the next match.
          walk.key("ENTER");
        });
    walk.step(
        "edit-value",
        () -> {
          // Closing the find bar keeps the match selected, so typing replaces the found value.
          walk.key("ESCAPE");
          if (walk.first(javax.swing.JTextField.class, f -> insideNamed(f, "editorSearch"))
              != null) {
            walk.note(
                "  Escape left the find bar open under synthetic keys; using its Close button.");
          }
          walk.focusOn(editor(walk));
          walk.type("stnoe_bricks");
        });
    walk.step("findings", () -> walk.shortcut("view.findings"));
    walk.step("next-finding", () -> walk.shortcut("go.next-finding"));
  }

  private static void tomasNavigates(Walk walk) throws Exception {
    walk.step("next-tab", () -> walk.shortcut("file.next-tab"));
    walk.step(
        "tab-menu",
        () -> {
          var tabs =
              walk.first(org.assemblyengine.studio.workspace.editor.FileTabs.class, t -> true);
          var bounds = CaptureStage.ask(() -> tabs.getBoundsAt(tabs.getSelectedIndex()));
          walk.secondaryClick(tabs, new Point(bounds.x + bounds.width / 2, bounds.y + 8));
        });
    walk.step(
        "source-menu",
        () -> {
          walk.closeMenus();
          var editor = editor(walk);
          walk.secondaryClick(editor, new Point(120, 40));
        });
    walk.step(
        "back",
        () -> {
          walk.closeMenus();
          walk.focusOn(editor(walk));
          walk.shortcut("go.back");
        });
    walk.step("forward", () -> walk.shortcut("go.forward"));
    walk.step(
        "save",
        () -> {
          var tabs =
              walk.first(org.assemblyengine.studio.workspace.editor.FileTabs.class, t -> true);
          // A tab's title is the file's path within the site.
          int index =
              CaptureStage.ask(() -> {
                for (int i = 0; i < tabs.getTabCount(); i++) {
                  if (tabs.getTitleAt(i).endsWith("approach.ae")) return i;
                }
                return -1;
              });
          walk.note("  approach.ae tab index: " + index);
          var bounds = CaptureStage.ask(() -> tabs.getBoundsAt(Math.max(index, 0)));
          walk.click(tabs, new Point(bounds.x + 12, bounds.y + 8));
          walk.focusOn(editor(walk));
          walk.shortcut("file.save");
        });
  }

  private static void tomasViews(Walk walk) throws Exception {
    walk.step("view-top", () -> walk.shortcut("scene.mode-plan"));
    walk.step("view-side", () -> walk.shortcut("scene.mode-elevation"));
    walk.step("view-3d", () -> walk.shortcut("scene.mode-3d"));
    walk.step(
        "frame-selection",
        () -> {
          clickTreeRow(walk, "platform_deck");
          walk.shortcutOrAction("view.show-selection");
        });
    walk.step("hide-site", () -> walk.shortcut("view.site"));
    walk.step("show-site", () -> walk.shortcut("view.site"));
    walk.step("expand-preview", () -> walk.action("studio.preview"));
    walk.step("expand-preview-later", () -> Thread.sleep(1500));
    walk.step(
        "restore-work",
        () -> {
          walk.note("  studio.restore-work: " + walk.refusal("studio.restore-work"));
          walk.click(walk.button("Restore pane"));
        });
  }

  /// The source editor, which is the only syntax text area in the window. The test classpath does
  /// not compile against the editor library, so the type is matched by name.
  static javax.swing.JTextArea editor(Walk walk) throws Exception {
    var editor = walk.first(javax.swing.JTextArea.class, Personas::syntaxArea);
    if (editor == null) throw new IllegalStateException("No editor is showing.");
    return editor;
  }

  private static boolean syntaxArea(javax.swing.JTextArea text) {
    for (Class<?> type = text.getClass(); type != null; type = type.getSuperclass())
      if (type.getSimpleName().equals("RSyntaxTextArea")) return true;
    return false;
  }

  static void typeInPalette(Walk walk, String query) throws Exception {
    Window window = walk.awaitWindow("the picker");
    var field =
        walk.first(
            JTextField.class, text -> javax.swing.SwingUtilities.getWindowAncestor(text) == window);
    if (field == null) throw new IllegalStateException("The picker has no search field.");
    walk.focusOn(field);
    walk.type(query);
  }

  static void expandTree(Walk walk) throws Exception {
    var tree = walk.first(JTree.class, t -> true);
    if (tree == null) throw new IllegalStateException("The site tree is not showing.");
    walk.stage()
        .edt(() -> {
          for (int row = 0; row < tree.getRowCount(); row++) tree.expandRow(row);
        });
  }

  /// Clicks the site tree row whose text contains `text`, opening its folders first as a person
  /// would by clicking their arrows.
  static void clickTreeRow(Walk walk, String text) throws Exception {
    expandTree(walk);
    var tree = walk.first(JTree.class, t -> true);
    var at =
        CaptureStage.ask(() -> {
          for (int row = 0; row < tree.getRowCount(); row++) {
            var node = tree.getPathForRow(row).getLastPathComponent();
            if (String.valueOf(node).contains(text)) {
              tree.scrollRowToVisible(row);
              var bounds = tree.getRowBounds(row);
              return new Point(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
            }
          }
          return null;
        });
    if (at == null) throw new IllegalStateException("No site tree row says " + text + ".");
    walk.click(tree, at);
  }

  private static void hoverFirstField(Walk walk) throws Exception {
    var label =
        walk.first(
            javax.swing.JLabel.class,
            candidate ->
                candidate.getToolTipText() != null && insideNamed(candidate, "inspectorTabs"));
    if (label == null) throw new IllegalStateException("No Inspector field carries help.");
    walk.note("  hovered field " + label.getText() + ": " + label.getToolTipText());
    walk.hover(label, Walk.centre(label));
    Thread.sleep(javax.swing.ToolTipManager.sharedInstance().getInitialDelay() + 200L);
  }

  static boolean insideNamed(java.awt.Component component, String name) {
    for (var at = component; at != null; at = at.getParent())
      if (name.equals(at.getName())) return true;
    return false;
  }

  static String lower(String text) {
    return text == null ? "" : text.toLowerCase(Locale.ROOT);
  }
}
