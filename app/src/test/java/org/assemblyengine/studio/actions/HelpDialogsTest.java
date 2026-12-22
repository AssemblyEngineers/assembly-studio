package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class HelpDialogsTest {
  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void shortcutReferenceTracksEveryRegistryActionAndPlatformKeyText() throws Exception {
    var panelRef = new AtomicReference<JPanel>();
    var context = context(false);
    SwingUtilities.invokeAndWait(() -> panelRef.set(HelpDialogs.createShortcutsPanel(context)));
    var panel = panelRef.get();
    var table = find(panel, JTable.class);
    var registry =
        Actions.all().stream()
            .filter(action -> Actions.visible(action.id(), false) && action.keyStroke() != null)
            .toList();
    assertEquals(registry.size(), table.getRowCount());
    assertEquals("Action", table.getColumnName(0));
    assertEquals("Shortcut", table.getColumnName(1));
    for (int row = 0; row < registry.size(); row++) {
      var action = registry.get(row);
      assertEquals(action.name(), table.getValueAt(row, 0));
      assertEquals(
          String.join(
              " / ", Actions.shortcuts(action).stream().map(StudioAction::keyText).toList()),
          table.getValueAt(row, 1));
    }
    // Move tab spells its keys rather than drawing the ⇞ and ⇟ glyphs, which read as smudges.
    var moveTab = Actions.get("file.move-tab-left");
    assertTrue(moveTab.keyText().endsWith("Page Up"), moveTab.keyText());
    assertTrue(Actions.get("file.move-tab-right").keyText().endsWith("Page Down"));
    assertTrue(table.getRowSelectionAllowed());
    assertTrue(table.getAccessibleContext().getAccessibleName().contains("Keyboard shortcuts"));
    assertTrue(table.getFocusTraversalKeysEnabled());
    assertTrue(
        table
            .getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS)
            .contains(KeyStroke.getKeyStroke("TAB")));
    assertTrue(
        table
            .getFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS)
            .contains(KeyStroke.getKeyStroke("shift TAB")));
    assertEquals(
        DialogScaffold.DISMISS,
        panel.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(KeyStroke.getKeyStroke("ESCAPE")));
    assertEquals("Close", ((DialogScaffold) panel).closeButton().getText());
    var scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, table);
    assertEquals(table.getTableHeader(), scroll.getColumnHeader().getView());
    var pixel = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
    var graphics = pixel.createGraphics();
    scroll.getBorder().paintBorder(scroll, graphics, 0, 0, pixel.getWidth(), pixel.getHeight());
    graphics.dispose();
    assertEquals(StudioTheme.color("border-subtle").getRGB(), pixel.getRGB(0, 16));
    SwingUtilities.invokeAndWait(() -> {
      var filter = find(panel, JTextField.class);
      var save = Actions.get("file.save");
      filter.setText(StudioAction.MAC ? "Command+S" : "Ctrl+S");
      assertTrue(
          IntStream.range(0, table.getRowCount())
              .anyMatch(row -> save.name().equals(table.getValueAt(row, 0))));
      filter.setText("roll back an applied change");
      assertEquals(0, table.getRowCount());
      filter.setText("[");
      assertEquals(0, table.getRowCount());
      filter.setText("");
      assertEquals(registry.size(), table.getRowCount());
    });
  }

  /// The list ended on half a row with no other sign that it scrolled: the find field's height came
  /// out of a body sized as rows alone. It now shows whole rows and its scroll bar.
  @Test
  void shortcutListShowsWholeRowsAndItsScrollBar() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = HelpDialogs.createShortcutsPanel(context(false));
      panel.setSize(panel.getPreferredSize());
      layout(panel);
      var table = find(panel, JTable.class);
      var scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, table);
      int row = table.getRowHeight();
      int shown = scroll.getViewport().getHeight();
      assertTrue(shown >= 2 * row, "the list shows " + shown + " of a " + row + " row");
      assertEquals(0, shown % row, shown + " is not whole rows of " + row);
      assertTrue(table.getRowCount() * row > shown, "more shortcuts than the list shows");
      assertTrue(scroll.getVerticalScrollBar().isVisible(), "the rest is a scroll away");
      // The bar's column is the list's surface, not a band of another color.
      var surface = StudioTheme.color("surface-panel");
      assertEquals(surface, table.getBackground());
      assertEquals(surface, scroll.getViewport().getBackground());
      assertEquals(surface, scroll.getVerticalScrollBar().getBackground());
    });
  }

  /// The controls list clipped its last row by 2 px: it was sized as rows alone and its outline
  /// took the difference. Every row now shows whole, with nothing to scroll.
  @Test
  void viewControlsListShowsEveryRowWhole() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = HelpDialogs.createViewControlsPanel(() -> {});
      panel.setSize(panel.getPreferredSize());
      layout(panel);
      var table = find(panel, JTable.class);
      var scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, table);
      int row = table.getRowHeight();
      int shown = scroll.getViewport().getHeight();
      assertEquals(table.getRowCount() * row, shown, "the list shows every row, each whole");
      var last = table.getCellRect(table.getRowCount() - 1, 0, true);
      assertTrue(
          last.y + last.height <= scroll.getViewport().getViewRect().getMaxY(),
          "the last row ends inside the list");
      assertFalse(scroll.getVerticalScrollBar().isVisible(), "nothing is a scroll away");
    });
  }

  /// Journey runs 1 and 2: nothing said that a right-drag or Option-drag orbits the 3D view, or
  /// that the menu shortcut key and a scroll zoom it.
  @Test
  void viewControlsListWhatThePointerDoesInEveryPreviewMode() throws Exception {
    var panelRef = new AtomicReference<JPanel>();
    var opened = new AtomicInteger();
    SwingUtilities.invokeAndWait(
        () -> panelRef.set(HelpDialogs.createViewControlsPanel(opened::incrementAndGet)));
    var table = find(panelRef.get(), JTable.class);
    // The camera's keys are one press away, not a sentence saying where to look.
    SwingUtilities.invokeAndWait(() -> {
      var dialog = (DialogScaffold) panelRef.get();
      var closed = new AtomicInteger();
      dialog.onDismiss(closed::incrementAndGet);
      var keys = named(dialog, "helpOpenShortcutsButton");
      assertEquals("Keyboard shortcuts…", keys.getText());
      assertTrue(keys.isFocusable() && keys.isEnabled());
      keys.doClick();
      assertEquals(1, opened.get());
      assertEquals(1, closed.get(), "this dialog closes first");
    });
    var rows = ViewControls.all();
    assertEquals(rows.size(), table.getRowCount());
    assertEquals(List.of("View", "Control", "What it does"), columns(table));
    for (int row = 0; row < rows.size(); row++) {
      assertEquals(rows.get(row).views(), table.getValueAt(row, 0));
      assertEquals(rows.get(row).control(), table.getValueAt(row, 1));
      assertEquals(rows.get(row).result(), table.getValueAt(row, 2));
    }
    assertTrue(
        table.getAccessibleContext().getAccessibleName().contains("Mouse and trackpad controls"));
    // No cell is cut short at the dialog's width: a control that ends in an ellipsis teaches
    // nothing.
    SwingUtilities.invokeAndWait(() -> {
      var dialog = (DialogScaffold) panelRef.get();
      dialog.setSize(dialog.getPreferredSize());
      layout(dialog);
      var metrics = table.getFontMetrics(table.getFont());
      for (int row = 0; row < table.getRowCount(); row++)
        for (int column = 0; column < table.getColumnCount(); column++) {
          String text = (String) table.getValueAt(row, column);
          int room = table.getCellRect(row, column, false).width;
          assertTrue(
              metrics.stringWidth(text) + 2 * StudioTheme.px("space-4") <= room,
              text + " needs more than " + room);
        }
    });
    assertEquals("Close", ((DialogScaffold) panelRef.get()).closeButton().getText());

    for (boolean mac : new boolean[] {true, false}) {
      var listed = ViewControls.all(mac);
      String option = mac ? "Option" : "Alt";
      String command = mac ? "Command" : "Ctrl";
      assertTrue(
          has(listed, ViewControls.SCENE, "Right-drag or " + option + "-drag", "Orbits"),
          listed.toString());
      // Journey run 6: scroll flew the 3D camera into the ground, and only the shortcut key zoomed.
      assertTrue(has(listed, ViewControls.SCENE, "Scroll", "Zooms"), listed.toString());
      assertTrue(has(listed, ViewControls.SCENE, option + "-scroll", "Pans"), listed.toString());
      assertTrue(has(listed, ViewControls.SLICE, command + "-scroll", "Zooms"), listed.toString());
      assertTrue(has(listed, ViewControls.SLICE, "Right-click", "menu"), listed.toString());
      // A pinch reaches Swing only on macOS, so no other system is told to try one.
      assertEquals(mac, listed.stream().anyMatch(row -> row.control().equals("Pinch")));
      String hint = ViewControls.sceneHint(mac);
      assertTrue(hint.contains(option + "-drag to orbit"), hint);
      assertTrue(hint.contains("Scroll"), hint);
      assertFalse(hint.contains(command + "-scroll"), hint);
      assertEquals(mac, hint.contains("pinch"), hint);
      for (var row : listed)
        for (String text : List.of(row.control(), row.result()))
          assertTrue(text.indexOf('\u2014') < 0 && text.indexOf('\u2013') < 0, text);
    }
    assertEquals("Mouse and trackpad controls…", Actions.get("help.view-controls").name());
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static List<String> columns(JTable table) {
    var names = new ArrayList<String>();
    for (int column = 0; column < table.getColumnCount(); column++)
      names.add(table.getColumnName(column));
    return names;
  }

  private static boolean has(
      List<ViewControls.Control> rows, String views, String control, String result) {
    return rows.stream()
        .anyMatch(row ->
            row.views().equals(views)
                && row.control().equals(control)
                && row.result().contains(result));
  }

  @Test
  void aboutExplainsTheLocalEditorAndAeBoundaryWithoutInventingVersion() throws Exception {
    var panelRef = new AtomicReference<JPanel>();
    SwingUtilities.invokeAndWait(() -> panelRef.set(HelpDialogs.createAboutPanel()));
    var description =
        findAll(panelRef.get(), JTextArea.class).stream()
            .filter(area -> "helpAboutDescription".equals(area.getName()))
            .findFirst()
            .orElseThrow();
    var text = description.getText();
    assertTrue(description.getLineWrap());
    assertTrue(description.getWrapStyleWord());
    assertTrue(!description.isEditable());
    assertTrue(text.contains("Write design files"));
    assertTrue(text.contains("preview changes"));
    assertTrue(text.contains("before contacting a server or changing a world"));
    assertTrue(text.contains("review an agent’s work"));
    assertFalse(text.contains("language service is unavailable"));
    assertFalse(text.contains("profile"));
    assertTrue(text.contains("never writes to a world"));
    assertTrue(!text.matches("(?s).*\\bversion\\s+[0-9].*"));
  }

  @Test
  void engineHelpExplainsOfflineBoundariesAndOffersPublicCopyableSources() throws Exception {
    var panelRef = new AtomicReference<JPanel>();
    SwingUtilities.invokeAndWait(() -> panelRef.set(HelpDialogs.createEngineDocumentationPanel()));
    var panel = panelRef.get();
    var descriptions = findAll(panel, JTextArea.class);
    var text = descriptions.stream().map(JTextArea::getText).reduce("", (a, b) -> a + " " + b);
    assertTrue(text.contains("reads your site and design files"));
    assertTrue(text.contains("starts the engine"));
    assertTrue(text.contains("Open a finding"));
    assertTrue(text.contains("shown before you run them"));
    assertEquals(
        List.of(
            "https://github.com/AssemblyEngineers/assembly-engine/blob/main/README.md",
            "https://github.com/AssemblyEngineers/assembly-engine/blob/main/contracts/language.ebnf",
            "https://github.com/AssemblyEngineers/assembly-engine/tree/main/contracts/schemas"),
        EngineDocumentation.sources().stream().map(source -> source.uri().toString()).toList());
    assertEquals(
        3,
        findAll(panel, JButton.class).stream()
            .filter(b -> b.getText().equals("Copy link"))
            .count());
    assertEquals(
        3,
        findAll(panel, JButton.class).stream()
            .filter(b -> "engineDocumentationOpenLink".equals(b.getName()))
            .count());
  }

  @Test
  void engineHelpExplainsBrowserFailureWithManualCopyRecovery() throws Exception {
    var browserStarted = new CountDownLatch(1);
    var finishBrowser = new CountDownLatch(1);
    var panelRef = new AtomicReference<JPanel>();
    var pendingState = new AtomicBoolean();
    SwingUtilities.invokeAndWait(() ->
        panelRef.set(
            HelpDialogs.createEngineDocumentationPanel(uri -> {
              browserStarted.countDown();
              finishBrowser.await();
              throw new UnsupportedOperationException("no desktop browser");
            })));
    var panel = panelRef.get();
    var open =
        findAll(panel, JButton.class).stream()
            .filter(button -> "engineDocumentationOpenLink".equals(button.getName()))
            .findFirst()
            .orElseThrow();
    var otherOpen =
        findAll(panel, JButton.class).stream()
            .filter(button -> "engineDocumentationOpenLink".equals(button.getName()))
            .filter(button -> button != open)
            .findFirst()
            .orElseThrow();
    var status =
        findAll(panel, JLabel.class).stream()
            .filter(label -> "engineDocumentationStatus".equals(label.getName()))
            .findFirst()
            .orElseThrow();
    SwingUtilities.invokeAndWait(() -> {
      open.doClick();
      pendingState.set(
          !open.isEnabled() && otherOpen.isEnabled() && status.getText().startsWith("Opening "));
    });
    assertTrue(browserStarted.await(2, TimeUnit.SECONDS));
    assertTrue(pendingState.get(), "the initiating button stays disabled while opening");
    finishBrowser.countDown();
    awaitStatus(status, "Studio couldn’t open the browser");
    assertTrue(open.isEnabled());
  }

  @Test
  void engineHelpReportsBrowserSuccessAfterBackgroundRequestCompletes() throws Exception {
    var browserStarted = new CountDownLatch(1);
    var finishBrowser = new CountDownLatch(1);
    var panelRef = new AtomicReference<JPanel>();
    SwingUtilities.invokeAndWait(() ->
        panelRef.set(
            HelpDialogs.createEngineDocumentationPanel(uri -> {
              browserStarted.countDown();
              finishBrowser.await();
            })));
    var panel = panelRef.get();
    var open =
        findAll(panel, JButton.class).stream()
            .filter(b -> "engineDocumentationOpenLink".equals(b.getName()))
            .findFirst()
            .orElseThrow();
    var status =
        findAll(panel, JLabel.class).stream()
            .filter(label -> "engineDocumentationStatus".equals(label.getName()))
            .findFirst()
            .orElseThrow();
    SwingUtilities.invokeAndWait(open::doClick);
    assertTrue(browserStarted.await(2, TimeUnit.SECONDS));
    finishBrowser.countDown();
    awaitStatus(status, "Opened " + EngineDocumentation.sources().getFirst().title());
    assertTrue(open.isEnabled());
  }

  @Test
  void engineHelpRendersInAllThemes() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var imageRef = new AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var panel = HelpDialogs.createEngineDocumentationPanel();
        assertEquals(StudioTheme.px("dialog-width-wide"), panel.getPreferredSize().width);
        panel.setSize(panel.getPreferredSize());
        layoutRecursively(panel);
        var image =
            new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        panel.paint(graphics);
        graphics.dispose();
        imageRef.set(image);
      });
      var file = output.resolve("engine-help-" + theme.name().toLowerCase() + ".png");
      ImageIO.write(imageRef.get(), "png", file.toFile());
      assertTrue(Files.size(file) > 0);
      SwingUtilities.invokeAndWait(() -> {
        var about = HelpDialogs.createAboutPanel();
        assertEquals(StudioTheme.px("dialog-width-compact"), about.getPreferredSize().width);
        about.setSize(about.getPreferredSize());
        layoutRecursively(about);
        var description = find(about, JTextArea.class);
        assertTrue(description.getHeight() >= description.getPreferredSize().height);
        var image =
            new BufferedImage(about.getWidth(), about.getHeight(), BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        about.paint(graphics);
        graphics.dispose();
        imageRef.set(image);
      });
      ImageIO.write(
          imageRef.get(),
          "png",
          output.resolve("about-" + theme.name().toLowerCase() + ".png").toFile());
    }
  }

  private static ActionContext context(boolean demo) {
    return new ActionContext() {
      public void run(String id) {}

      public String commandLine(String id) {
        return null;
      }

      public void status(String text) {}

      public boolean demo() {
        return demo;
      }
    };
  }

  private static JButton named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button && name.equals(button.getName())) return button;
      if (child instanceof Container inner) {
        var found = named(inner, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static <T extends Component> T find(Container root, Class<T> type) {
    if (type.isInstance(root)) return type.cast(root);
    for (var child : root.getComponents()) {
      if (child instanceof Container container) {
        var found = find(container, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void layoutRecursively(Container container) {
    container.doLayout();
    for (var child : container.getComponents()) {
      if (child instanceof Container nested) layoutRecursively(nested);
    }
  }

  private static void awaitStatus(JLabel status, String expected) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    while (System.nanoTime() < deadline) {
      var text = new AtomicReference<String>();
      SwingUtilities.invokeAndWait(() -> text.set(status.getText()));
      if (text.get().contains(expected)) return;
      Thread.sleep(20);
    }
    throw new AssertionError("Expected status to contain: " + expected);
  }

  private static <T extends Component> List<T> findAll(Container root, Class<T> type) {
    var found = new ArrayList<T>();
    if (type.isInstance(root)) found.add(type.cast(root));
    for (var child : root.getComponents()) {
      if (child instanceof Container container) found.addAll(findAll(container, type));
    }
    return found;
  }
}
