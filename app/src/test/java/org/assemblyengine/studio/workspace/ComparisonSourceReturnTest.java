package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ComparisonSourceReturnTest {
  private static final Dimension COMPACT = new Dimension(960, 640);
  private static final Dimension WIDE = new Dimension(1440, 900);
  private static final Path DESIGN = Path.of("bank.ae");
  // The caret starts inside the match on line 44, so typing the query selects the next one.
  private static final String POSITION = "Line 45, column 12";
  private static final String MESSAGE = "The source has an unsaved note.";

  @Test
  void checkpointComparisonHidesOnlyTheCaretAndRevealsItOnReturn(@TempDir Path temporary)
      throws Exception {
    var site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site bank {\n  language = 1\n}\n");
    var design =
        IntStream.rangeClosed(1, 60)
            .mapToObj(line -> "// Original line " + line + "\n")
            .collect(Collectors.joining());
    Files.writeString(site.resolve(DESIGN), design);
    var preferences = new StudioPreferences(temporary.resolve("preferences.properties"));
    preferences.setSiteTrust(site, false);
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.HIGH_CONTRAST);
          return WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(t -> {})
              .preferences(preferences)
              .build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      openCheckpointComparison(view, site, design);
      SwingUtilities.invokeAndWait(() -> button(view, "openComparisonSource").doClick());
      awaitState(
          () -> DESIGN.equals(view.editorPanel().currentFile()) && !view.editorPanel().comparing(),
          "the checkpoint source");
      var selection = onEdt(() -> editAndResume(view));
      SwingUtilities.invokeAndWait(() -> returnAtCompactSize(view));
      awaitState(
          () -> caretVisible(view.editorPanel().selectedEditor().area()), "the revealed caret");
      SwingUtilities.invokeAndWait(() -> {
        var area = view.editorPanel().selectedEditor().area();
        assertEquals(selection, area.getSelectedText());
        assertTrue(area.getText().endsWith("// Unsaved note\n"));
        assertTrue(labelShowing(view.statusBar(), POSITION));
        assertEquals(MESSAGE, view.statusBar().message());
        assertTrue(find(view, "editorSearch").isVisible());
        assertEquals("Original", searchQuery(view).getText());
        assertTrue(FindingsTestHooks.surface(view.allFindings()).isVisible());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void openCheckpointComparison(WorkspaceView view, Path site, String before)
      throws Exception {
    awaitState(
        () -> view.unavailableReason(ProposalController.SAVE_CHECKPOINT) == null,
        "Save checkpoint");
    SwingUtilities.invokeAndWait(() -> view.run(ProposalController.SAVE_CHECKPOINT));
    awaitState(() -> view.unavailableReason(ProposalController.REVIEW) == null, "Review changes");
    Files.writeString(site.resolve(DESIGN), before.replace("Original line 18", "Changed line 18"));
    SwingUtilities.invokeAndWait(() -> view.run(ProposalController.REVIEW));
    awaitState(() -> view.editorPanel().comparing(), "the checkpoint comparison");
  }

  private static String editAndResume(WorkspaceView view) throws BadLocationException {
    var area = view.editorPanel().selectedEditor().area();
    area.append("// Unsaved note\n");
    int offset = area.getLineStartOffset(43) + 6;
    area.setCaretPosition(offset - 2);
    area.moveCaretPosition(offset);
    assertTrue(labelShowing(view.statusBar(), "Line 44, column 7"));
    view.run("edit.replace");
    assertTrue(labelShowing(view.statusBar(), "Line 44, column 7"));
    searchQuery(view).setText("Original");
    assertTrue(labelShowing(view.statusBar(), POSITION));
    var selection = area.getSelectedText();
    assertEquals("Original", selection);
    button(view, "resumeComparison").doClick();
    assertTrue(view.editorPanel().comparing());
    assertEquals(18, view.editorPanel().comparisonAfterLine(DESIGN.toString()).orElseThrow());
    view.status(MESSAGE);
    ReviewScreenshotTest.capture(view, WIDE, () -> {});
    assertFalse(labelShowing(view.statusBar(), POSITION));
    assertEquals(MESSAGE, view.statusBar().message());
    return selection;
  }

  private static void returnAtCompactSize(WorkspaceView view) {
    view.run("view.findings");
    ReviewScreenshotTest.capture(view, COMPACT, () -> {});
    var area = view.editorPanel().selectedEditor().area();
    viewport(area).setViewPosition(new Point());
    assertFalse(caretVisible(area));
    button(view, "openComparisonSource").doClick();
    assertFalse(view.editorPanel().comparing());
    ReviewScreenshotTest.capture(view, COMPACT, () -> {});
  }

  private static boolean caretVisible(JTextComponent text) {
    try {
      var bounds = text.modelToView2D(text.getCaretPosition());
      Rectangle visible = viewport(text).getViewRect();
      return bounds != null && visible.contains(bounds.getBounds());
    } catch (BadLocationException invalid) {
      throw new AssertionError(invalid);
    }
  }

  private static JViewport viewport(Component text) {
    return (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, text);
  }

  private static JTextField searchQuery(WorkspaceView view) {
    return WorkspaceTestSupport.component(find(view, "editorSearch"), JTextField.class);
  }

  private static JButton button(Container root, String name) {
    var found = find(root, name);
    if (found instanceof JButton button) return button;
    throw new AssertionError("Missing button " + name);
  }

  private static Component find(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) {
        var found = find(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static boolean labelShowing(Component root, String label) {
    if (!root.isVisible()) return false;
    if (root instanceof JLabel text && label.equals(text.getText())) return true;
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) if (labelShowing(child, label)) return true;
    return false;
  }
}
