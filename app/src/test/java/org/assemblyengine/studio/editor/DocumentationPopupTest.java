package org.assemblyengine.studio.editor;

import static org.assemblyengine.studio.WorkspaceTestSupport.component;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.StyleConstants;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.MarkdownPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DocumentationPopupTest {
  private static final String COMMAND = "  path = \"sites/" + "a".repeat(180) + ".ae\"";
  private static final String EXAMPLE = "\nlandform ridge {\n" + COMMAND + "\n\n  height = 4\n}";
  private static final String DETAILS =
      """
      ```ae
      landform <name> { ... }  (earthworks)
      ```

      Raise or lower the ground along a line or inside an outline.

      ## Shape

      **shape** \\(required\\) \\| Landform shape
      Write one of these words without quotes\\:
      • hill \\(Hill\\)\\: Raise ground inside an outline\\, with the most rise farthest from its edge\\.
      • ridge \\(Ridge\\)\\: Raise ground along a crest line and taper back to the surrounding ground\\.

      **points** (required) | Landform points
      Draw an outline with at least three points for a hill or bowl, or a line with at least two
      points for a ridge or valley. Only X and Z are used.

      ## Taper and depth

      - `width` (optional): Set the distance from a ridge or valley center line to unchanged ground.
      - `floor` (optional): Set the lowest Y a bowl may cut. Leave blank to rely on terrain limits.

      """
          + """
          The taper starts to change the ground at the line and stops at the first unchanged cell.
          Choose the distance with the adjoining ground in view. Existing low spots can stay low.

          """
              .repeat(8)
          + "## Example\n\n```ae\n"
          + EXAMPLE
          + "\n```\n\nThe example's final note.";
  private static final String DESIGN =
      """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, -64, 0] max = [15, 32, 15] }
      }

      earthwork grade {
        areas = [{ box = { min = [4, -64, 4] max = [11, -56, 10] } }]
        replant = none
        fits = [berm]
      }

      landform berm {
        shape = hill
        points = [[4, 0, 4], [8, 0, 4], [7, 0, 8]]
        height = 1
      }
      """;

  @Test
  void placementFitsShortHelpAndCapsLongHelpWithoutCoveringTheAnchor() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var screen = new Rectangle(-480, 24, 480, 520);
      var nearTop = new Rectangle(-35, 54, 1, 20);
      var nearBottom = new Rectangle(-35, 510, 1, 20);
      var shortSize = new Dimension(240, 84);
      var below = DocumentationPopup.place(screen, nearTop, shortSize);
      assertTrue(screen.contains(below) && below.y >= nearTop.getMaxY());
      assertEquals(shortSize, below.getSize());
      assertEquals(screen.getMaxX(), below.getMaxX());
      var above = DocumentationPopup.place(screen, nearBottom, shortSize);
      assertTrue(screen.contains(above) && above.getMaxY() <= nearBottom.y);
      assertEquals(shortSize, above.getSize());

      var middle = new Rectangle(-110, 310, 1, 18);
      var tooLarge = new Dimension(800, 900);
      var constrained = DocumentationPopup.place(screen, middle, tooLarge);
      assertEquals(screen.width, constrained.width);
      assertTrue(screen.contains(constrained));
      assertTrue(constrained.getMaxY() <= middle.y);
      assertTrue(constrained.height > screen.height / 2);
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void plainHelpStaysLiteralAndBothReaderControlsDismiss(Theme theme) throws Exception {
    var image = new BufferedImage(450, 185, BufferedImage.TYPE_INT_RGB);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      String literal = "<b>mode</b>  `mode`\n  two spaces\n\tthen a tab";
      var help =
          LanguageDocumentation.read(
              Map.of("contents", Map.of("kind", "plaintext", "value", literal)));
      var closed = new AtomicInteger();
      var popup = new DocumentationPopup(help, closed::incrementAndGet);
      var card = popup.component();
      place(popup, new Rectangle(0, 0, 900, 660), new Rectangle(40, 50, 1, 17));
      var body = component(card, MarkdownPane.class);
      assertEquals(literal, body.getText());
      var accessible = body.getAccessibleContext();
      assertEquals("Language help", accessible.getAccessibleName());
      assertEquals(literal.length(), accessible.getAccessibleText().getCharCount());
      assertFalse(body.isEditable());
      assertTrue(body.isFocusable());
      assertTrue(
          body.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS)
              .contains(KeyStroke.getKeyStroke("TAB")),
          "Tab can reach the close button from the reader");
      assertFalse(component(card, JScrollPane.class).getVerticalScrollBar().isVisible());
      assertTrue(card.getWidth() < 450 && card.getHeight() < 160, card.getBounds()::toString);
      var close = component(card, JButton.class);
      assertTrue(close.isFocusable());
      assertEquals("Close", close.getAccessibleContext().getAccessibleName());
      key(card, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, "ESCAPE");
      close.doClick(0);
      assertEquals(2, closed.get());
      assertNull(LanguageDocumentation.read(Map.of("contents", " ")));
      paintShortHelp(image, card);
    });
    write(image, "editor-language-help-short-" + theme.id());
  }

  private static void paintShortHelp(BufferedImage image, JComponent card) {
    var graphics = image.createGraphics();
    try {
      graphics.setColor(StudioTheme.color("surface-editor"));
      graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
      graphics.translate(card.getX(), card.getY());
      card.printAll(graphics);
    } finally {
      graphics.dispose();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void previewNamesTheRegisteredShortcutWithoutTakingFocus(Theme theme) throws Exception {
    var image = new BufferedImage(360, 130, BufferedImage.TYPE_INT_RGB);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var preview = DocumentationPopup.preview(new LanguageDocumentation(DETAILS, true), 320);
      preview.setSize(preview.getPreferredSize());
      layout(preview);
      var summary = (JTextArea) preview.getComponent(0);
      var hint = (JTextArea) preview.getComponent(1);
      assertEquals("landform <name> { ... }  (earthworks)", summary.getText());
      assertTrue(hint.getText().contains(Actions.get("go.hover").keyText()));
      assertTrue(hint.getText().contains("Place the caret here"));
      assertFalse(summary.isFocusable());
      assertFalse(hint.isFocusable());
      assertTrue(preview.getHeight() < image.getHeight() - 24, preview.getBounds()::toString);
      assertTrue(preview.getVisibleRect().contains(hint.getBounds()));
      assertTrue(hint.getHeight() >= hint.getFontMetrics(hint.getFont()).getHeight());
      var graphics = image.createGraphics();
      try {
        graphics.setColor(StudioTheme.color("surface-editor"));
        graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        graphics.translate(20, 24);
        preview.printAll(graphics);
      } finally {
        graphics.dispose();
      }
    });
    write(image, "editor-language-preview-" + theme.id());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void longHelpWrapsAndScrollsAtCompactAndWideSizes(Theme theme) throws Exception {
    assertTrue(DETAILS.length() > 2_000);
    for (int width : new int[] {460, 960}) {
      var image = new BufferedImage(width, width == 460 ? 410 : 700, BufferedImage.TYPE_INT_RGB);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        checkAndPaint(image);
      });
      String size = width == 460 ? "compact" : "wide";
      write(image, "editor-language-help-" + size + "-" + theme.id());
    }
  }

  private static void write(BufferedImage image, String name) throws java.io.IOException {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
  }

  private static void checkAndPaint(BufferedImage image) {
    var screen = new Rectangle(0, 0, image.getWidth(), image.getHeight());
    var source = new InlineSourceArea(DESIGN);
    AeEditor.style(source);
    source.setSyntaxEditingStyle(AeTokenMaker.STYLE);
    source.setSize(screen.getSize());
    source.setCaretPosition(DESIGN.indexOf("landform") + 3);
    var anchor = bounds(source, source.getCaretPosition());
    source.getCaret().setVisible(true);
    var popup = new DocumentationPopup(new LanguageDocumentation(DETAILS, true), () -> {});
    var card = popup.component();
    place(popup, screen, anchor);
    assertTrue(screen.contains(card.getBounds()), card.getBounds()::toString);
    assertFalse(anchor.intersects(card.getBounds()));
    var body = component(card, MarkdownPane.class);
    var scroll = component(card, JScrollPane.class);
    assertTrue(card.isOpaque());
    assertTrue(body.isOpaque());
    assertTrue(scroll.getViewport().isOpaque());
    assertEquals(JViewport.SIMPLE_SCROLL_MODE, scroll.getViewport().getScrollMode());
    assertRenderedDocument(body);
    assertTrue(scroll.getVerticalScrollBar().isVisible());
    assertFalse(scroll.getHorizontalScrollBar().isVisible());
    var graphics = image.createGraphics();
    try {
      source.printAll(graphics);
      graphics.translate(card.getX(), card.getY());
      card.printAll(graphics);
    } finally {
      graphics.dispose();
      source.getCaret().setVisible(false);
    }
    assertScrolls(body, scroll);
    assertScrolledTextPaints(scroll.getViewport());
  }

  private static void assertRenderedDocument(MarkdownPane body) {
    var text = body.getText();
    assertTrue(
        text.contains(
            "shape (required) | Landform shape\nWrite one of these words without quotes:\n• hill"));
    assertTrue(text.contains("• ridge (Ridge): Raise ground along a crest line"));
    assertTrue(text.contains("width (optional)"));
    assertTrue(text.contains(EXAMPLE), "fenced examples keep indentation and blank lines");
    assertTrue(text.endsWith("The example's final note."));
    int start = text.indexOf(COMMAND);
    var at = body.getStyledDocument().getCharacterElement(start).getAttributes();
    assertEquals(StudioTheme.font("code-small").getFamily(), StyleConstants.getFontFamily(at));
    assertTrue(
        bounds(body, start + COMMAND.length() - 1).y > bounds(body, start).y,
        "a command longer than the column wraps without changing its characters");
    assertTrue(bounds(body, text.length() - 1).getMaxY() <= body.getHeight());
  }

  private static void assertScrolls(MarkdownPane body, JScrollPane scroll) {
    var bar = scroll.getVerticalScrollBar();
    key(body, JComponent.WHEN_FOCUSED, "PAGE_DOWN");
    int afterPageDown = bar.getValue();
    assertTrue(afterPageDown > 0, "Page Down scrolls from the focused document");
    key(body, JComponent.WHEN_FOCUSED, "PAGE_UP");
    int before = bar.getValue();
    assertTrue(before < afterPageDown, "Page Up scrolls back toward the start");
    scroll.dispatchEvent(
        new MouseWheelEvent(
            scroll,
            MouseEvent.MOUSE_WHEEL,
            0,
            0,
            8,
            20,
            0,
            false,
            MouseWheelEvent.WHEEL_UNIT_SCROLL,
            3,
            2));
    assertTrue(bar.getValue() > before, "the wheel scrolls the document");
    body.setCaretPosition(body.getDocument().getLength());
    key(body, JComponent.WHEN_FOCUSED, "UP");
    assertTrue(body.getCaretPosition() < body.getDocument().getLength());
    bar.setValue(bar.getMaximum());
    assertTrue(
        scroll
            .getViewport()
            .getViewRect()
            .contains(bounds(body, body.getDocument().getLength() - 1)));
  }

  private static void assertScrolledTextPaints(JViewport viewport) {
    var image =
        new BufferedImage(viewport.getWidth(), viewport.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      viewport.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    var pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    assertTrue(Arrays.stream(pixels).allMatch(pixel -> (pixel >>> 24) == 255));
    int text = StudioTheme.color("text-primary").getRGB();
    assertTrue(Arrays.stream(pixels).anyMatch(pixel -> pixel == text), "scrolled text is painted");
  }

  private static void key(JComponent target, int condition, String stroke) {
    var binding = target.getInputMap(condition).get(KeyStroke.getKeyStroke(stroke));
    target
        .getActionMap()
        .get(binding)
        .actionPerformed(new ActionEvent(target, ActionEvent.ACTION_PERFORMED, ""));
  }

  private static void place(DocumentationPopup popup, Rectangle screen, Rectangle anchor) {
    var card = popup.component();
    var bounds = popup.fit(screen, anchor);
    StudioTheme.refreshTree(card);
    card.setBounds(bounds);
    layout(card);
    layout(card);
  }

  private static Rectangle bounds(javax.swing.text.JTextComponent text, int offset) {
    try {
      var at = text.modelToView2D(offset).getBounds();
      at.width = Math.max(1, at.width);
      return at;
    } catch (BadLocationException failure) {
      throw new AssertionError(failure);
    }
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }
}
