package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.AttributedString;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.PaneContent;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorSearchTest {
  @Test
  void findBarKeepsItsInsetCompactButtonsAndKeyboardPaths() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new RSyntaxTextArea("one two one");
      var closed = new AtomicInteger();
      var search = new EditorSearch(() -> area, closed::incrementAndGet);
      search.showFind();
      search.setSize(360, search.getPreferredSize().height);
      search.doLayout();
      var pane = find(search, PaneContent.class);
      pane.doLayout();
      var controls = (Container) pane.getComponent(0);
      controls.doLayout();

      var label = find(controls, JLabel.class);
      var query = find(controls, JTextField.class);
      assertEquals(PaneContent.inset(), SwingUtilities.convertPoint(label, 0, 0, search).x);
      assertEquals(
          label.getY() + label.getBaseline(label.getWidth(), label.getHeight()),
          query.getY() + query.getBaseline(query.getWidth(), query.getHeight()));
      for (var control : controls.getComponents()) {
        if (control instanceof JButton button && button.isVisible()) {
          assertEquals(Buttons.Height.COMPACT.pixels(), button.getHeight());
          assertEquals(button.getPreferredSize().width, button.getWidth());
        }
      }

      query.setText("one");
      assertEquals(0, area.getSelectionStart(), "typing moves to the first match");
      query.postActionEvent();
      assertEquals(8, area.getSelectionStart());
      var previous = query.getInputMap().get(KeyStroke.getKeyStroke("shift ENTER"));
      query.getActionMap().get(previous).actionPerformed(new ActionEvent(query, 0, ""));
      assertEquals(0, area.getSelectionStart());
      var escape =
          search
              .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
              .get(KeyStroke.getKeyStroke("ESCAPE"));
      search.getActionMap().get(escape).actionPerformed(new ActionEvent(search, 0, ""));
      assertEquals(1, closed.get());
    });
  }

  @Test
  void typingMovesToTheFirstMatchFromTheCaretAndKeepsTheCaretWithoutOne() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new RSyntaxTextArea("one two one tone");
      area.setCaretPosition(4);
      var search = new EditorSearch(() -> area, () -> {});
      search.showFind();
      var query = find(search, JTextField.class);
      typeInto(query, "o");
      assertEquals(6, area.getSelectionStart(), "the first match at or after the caret");
      typeInto(query, "n");
      assertEquals(8, area.getSelectionStart());
      assertEquals("on", area.getSelectedText());
      typeInto(query, "e");
      assertEquals(8, area.getSelectionStart(), "a longer query stays on a match that fits");
      assertEquals(null, query.getAccessibleContext().getAccessibleDescription());

      typeInto(query, "x");
      assertEquals(8, area.getSelectionStart(), "no match keeps the caret where it was");
      assertEquals("one", area.getSelectedText());
      assertEquals("No matches", query.getAccessibleContext().getAccessibleDescription());

      query.setText("tone");
      assertEquals(12, area.getSelectionStart());
      query.setText("one");
      assertEquals(13, area.getSelectionStart());
      query.postActionEvent();
      assertEquals(0, area.getSelectionStart(), "Return still steps and wraps");
    });
  }

  private static void typeInto(JTextField field, String text) {
    try {
      field.getDocument().insertString(field.getDocument().getLength(), text, null);
    } catch (BadLocationException impossible) {
      throw new AssertionError(impossible);
    }
  }

  @Test
  void aSearchWithNoMatchSaysSoWithoutMovingTheEditor() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new RSyntaxTextArea("one two one");
      var search = new EditorSearch(() -> area, () -> {});
      for (Runnable show : new Runnable[] {search::showFind, search::showReplace}) {
        show.run();
        int height = search.getPreferredSize().height;
        var query = find(search, JTextField.class);
        search.setQuery("three");
        assertFalse(search.find(true));
        assertEquals("No matches", query.getAccessibleContext().getAccessibleDescription());
        assertEquals(height, search.getPreferredSize().height, "the bar keeps its height");
        search.setQuery("one");
        assertTrue(search.find(true));
        assertEquals(height, search.getPreferredSize().height);
        assertEquals(null, query.getAccessibleContext().getAccessibleDescription());
      }
    });
  }

  @Test
  void bothFieldsFitWhenReplaceOpensInTheMinimumEditor() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (var theme : Theme.values()) {
        StudioTheme.install(theme);
        var search = new EditorSearch(() -> new RSyntaxTextArea("before"), () -> {});
        search.showReplace();
        search.setSize(318, search.getPreferredSize().height);
        var pane = find(search, PaneContent.class);
        search.doLayout();
        pane.doLayout();
        var controls = (Container) pane.getComponent(0);
        controls.doLayout();
        var fields =
            Arrays.stream(controls.getComponents())
                .filter(JTextField.class::isInstance)
                .map(JTextField.class::cast)
                .toList();
        assertEquals(2, fields.size());
        assertTrue(
            fields.stream().allMatch(field -> field.getWidth() >= StudioTheme.px("space-32")));
        assertEquals(fields.getFirst().getX(), fields.getLast().getX());
      }
    });
  }

  @Test
  void findsInBothDirectionsWithWrapAndUsesSelectedDocument() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var first = new RSyntaxTextArea("one two one");
      var second = new RSyntaxTextArea("one elsewhere");
      var selected = new AtomicReference<>(first);
      var search = new EditorSearch(selected::get, () -> {});
      search.setQuery("one");
      assertTrue(search.find(true));
      assertEquals(0, first.getSelectionStart());
      assertTrue(search.find(true));
      assertEquals(8, first.getSelectionStart());
      assertTrue(search.find(true));
      assertEquals(0, first.getSelectionStart());
      assertTrue(search.find(false));
      assertEquals(8, first.getSelectionStart());
      selected.set(second);
      assertTrue(search.find(true));
      assertEquals(0, second.getSelectionStart());
      search.setQuery("missing");
      assertFalse(search.find(true));
    });
  }

  @Test
  void replaceAllIsOneUndoAndCannotActAfterDisposalOrWithoutDocument() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = new RSyntaxTextArea("a a a");
      var selected = new AtomicReference<>(area);
      var search = new EditorSearch(selected::get, () -> {});
      search.setQuery("a");
      search.setReplacement("long");
      assertEquals(3, search.replaceAll());
      assertEquals("long long long", area.getText());
      area.undoLastAction();
      assertEquals("a a a", area.getText());
      selected.set(null);
      assertEquals(0, search.replaceAll());
      selected.set(area);
      search.disposeSearch();
      assertFalse(search.find(true));
      assertEquals(0, search.replaceAll());
      assertEquals("a a a", area.getText());
    });
  }

  @Test
  void replaceAllNeverClearsUnmatchedSourceOrRetypesItsTabs() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      String original = "\tbefore\nfind\tand\tfind\nafter\n";
      var area = new RSyntaxTextArea(original);
      area.setTabsEmulated(true);
      var shortest = new AtomicInteger(original.length());
      area.getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent event) {}

                public void changedUpdate(DocumentEvent event) {}

                public void removeUpdate(DocumentEvent event) {
                  shortest.accumulateAndGet(event.getDocument().getLength(), Math::min);
                }
              });
      var search = new EditorSearch(() -> area, () -> {});
      search.setQuery("find");
      search.setReplacement("replaced");
      assertEquals(2, search.replaceAll());
      assertTrue(shortest.get() > 0, "The edit must not clear the source between events");
      assertEquals(original.replace("find", "replaced"), area.getText());
      area.setCaretPosition(2);
      area.undoLastAction();
      assertTrue(shortest.get() > 0, "Undo must not expose an empty document either");
      assertEquals(original, area.getText());
    });
  }

  @Test
  void replaceAllUndoRestoresSourceWhenUnmatchedTextIsUnderComposition() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.HIGH_CONTRAST);
      String original = "site earthworks_gate {\n  bounds = {}\n}\n";
      var area = new RSyntaxTextArea(original.substring(1));
      var attributes = new SimpleAttributeSet();
      attributes.addAttribute(StyleConstants.ComposedTextAttribute, new AttributedString("s"));
      try {
        // Swing omits undo for removal beginning inside composed text.
        area.getDocument().insertString(0, "s", attributes);
      } catch (BadLocationException impossible) {
        throw new AssertionError(impossible);
      }
      area.discardAllEdits();
      var search = new EditorSearch(() -> area, () -> {});
      search.setQuery("bounds");
      search.setReplacement("@");
      assertEquals(1, search.replaceAll());
      assertEquals(original.replace("bounds", "@"), area.getText());
      area.setCaretPosition(area.getText().indexOf("@"));
      area.undoLastAction();
      assertEquals(original, area.getText());
      assertFalse(area.canUndo());
    });
  }

  @Test
  void replaceRequiresMatchingSelectionAndThenFindsNext() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = new RSyntaxTextArea("a a");
      var search = new EditorSearch(() -> area, () -> {});
      search.setQuery("a");
      search.setReplacement("b");
      assertFalse(search.replaceCurrent());
      assertEquals("a a", area.getText());
      assertTrue(search.replaceCurrent());
      assertEquals("b a", area.getText());
      assertEquals(2, area.getSelectionStart());
    });
  }

  @Test
  void typingTheSelectedTextIntoReplaceKeepsThatSelectionToReplace() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var area = new RSyntaxTextArea("one two one two one");
      area.select(8, 11);
      var search = new EditorSearch(() -> area, () -> {});
      search.showReplace();
      typeInto(find(search, JTextField.class), "o");
      typeInto(find(search, JTextField.class), "ne");
      assertEquals(8, area.getSelectionStart());
      assertEquals("one", area.getSelectedText());
      search.setReplacement("three");
      assertTrue(search.replaceCurrent());
      assertEquals("one two three two one", area.getText());
    });
  }

  @Test
  void panelTracksEditableSelectedDocumentAndBusyState(@TempDir Path root) throws Exception {
    Files.writeString(root.resolve("site.ae"), "one one");
    Files.writeString(root.resolve("other.ae"), "one other");
    var site = DemoSite.openLocal(root);
    var panelRef = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panelRef.set(new EditorPanel(site, ignored -> {}, ignored -> null));
    });
    var panel = panelRef.get();
    try {
      open(panel, Path.of("site.ae"));
      open(panel, Path.of("other.ae"));
      SwingUtilities.invokeAndWait(() -> {
        var search = find(panel, EditorSearch.class);
        search.setQuery("one");
        assertTrue(search.find(true));
        assertTrue(panel.selectPath(Path.of("site.ae")));
        assertTrue(search.find(true));
        var tabs = find(panel, JTabbedPane.class);
        var area = find(tabs.getSelectedComponent(), RSyntaxTextArea.class);
        assertEquals(0, area.getSelectionStart());
        area.setEditable(false);
        assertFalse(panel.canSearch());
        assertFalse(search.find(true));
        area.setEditable(true);
        panel.reloadCurrent(ignored -> {});
        assertFalse(panel.canSearch());
        assertEquals(0, search.replaceAll());
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  private static void open(EditorPanel panel, Path file) throws Exception {
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      panel.onStateChanged(() -> {
        if (file.equals(panel.currentFile())) opened.countDown();
      });
      panel.open(file);
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
