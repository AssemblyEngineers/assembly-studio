package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Point;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import javax.swing.JToolTip;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DocumentationHoverTest {
  private static final String SOURCE = "shadow floor {\n  mode = 4\n  on = landing\n}\n";
  private static final Map<String, Object> MEMBER_HOVER =
      Map.of(
          "contents",
          Map.of(
              "kind",
              "plaintext",
              "value",
              """
              mode: INTEGER (required)

              fixture.shapes gives no description of this member. Takes an integer, such as 4.

              Set the value inside the element block.
              """
                  .stripTrailing()));

  @ParameterizedTest
  @EnumSource(Theme.class)
  void restingOnAMemberShowsDocumentationWithoutMovingTheCaret(Theme theme) throws Exception {
    var fixture = new Fixture[1];
    SwingUtilities.invokeAndWait(() -> fixture[0] = new Fixture(theme));
    SwingUtilities.invokeAndWait(() -> {
      var editor = fixture[0];
      editor.moveToMember();
      assertEquals(-1, editor.requestOffset);
      editor.hover.pointerSettled();
      assertEquals(SOURCE.indexOf("mode") + 1, editor.requestOffset);
      assertEquals(0, editor.area.getCaretPosition());
      editor.reply.complete(MEMBER_HOVER);
    });
    var image = new BufferedImage(568, 230, BufferedImage.TYPE_INT_RGB);
    SwingUtilities.invokeAndWait(() -> {
      var editor = fixture[0];
      try {
        assertNotNull(editor.tip);
        assertEquals(editor.point, editor.anchor);
        assertFalse(editor.tip.isFocusable());
        assertTrue(editor.tip.getTipText().contains("mode: INTEGER (required)"));
        assertEquals(0, editor.area.getCaretPosition());
        var graphics = image.createGraphics();
        try {
          editor.area.printAll(graphics);
          var size = editor.tip.getPreferredSize();
          editor.tip.setSize(size);
          graphics.translate(editor.anchor.x, editor.anchor.y + StudioTheme.px("space-12"));
          editor.tip.printAll(graphics);
        } finally {
          graphics.dispose();
        }
      } finally {
        editor.hover.dismiss();
      }
    });
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    ImageIO.write(
        image, "png", output.resolve("editor-documentation-" + theme.id() + ".png").toFile());
  }

  @Test
  void movementCancelsPendingRepliesAndTypingOrScrollingHidesThePopup() throws Exception {
    var fixture = new Fixture[1];
    SwingUtilities.invokeAndWait(() -> fixture[0] = new Fixture(Theme.DARK));
    SwingUtilities.invokeAndWait(() -> {
      var editor = fixture[0];
      editor.moveToMember();
      editor.hover.pointerSettled();
      var first = editor.reply;
      editor.moveToMember();
      assertTrue(first.isCancelled());
      editor.hover.pointerSettled();
      editor.reply.complete(MEMBER_HOVER);
    });
    SwingUtilities.invokeAndWait(() -> {
      var editor = fixture[0];
      assertNotNull(editor.tip);
      editor.viewport.setViewPosition(new Point(0, 1));
      assertNull(editor.tip);
      editor.hover.ask(SOURCE.indexOf("mode"), editor.point);
      editor.reply.complete(MEMBER_HOVER);
    });
    SwingUtilities.invokeAndWait(() -> {
      var editor = fixture[0];
      assertNotNull(editor.tip);
      editor.area.append("\n");
      assertNull(editor.tip);
      editor.hover.ask(SOURCE.indexOf("mode"), editor.point);
      editor.reply.complete(null);
    });
    SwingUtilities.invokeAndWait(() -> {
      var editor = fixture[0];
      assertNull(editor.tip);
      editor.hover.ask(SOURCE.indexOf("mode"), editor.point);
      editor.generation.incrementAndGet();
      editor.reply.complete(MEMBER_HOVER);
    });
    SwingUtilities.invokeAndWait(() -> assertNull(fixture[0].tip));
  }

  private static final class Fixture {
    final InlineSourceArea area;
    final JViewport viewport = new JViewport();
    final AtomicLong generation = new AtomicLong();
    final DocumentationHover hover;
    final Point point;
    int requestOffset = -1;
    CompletableFuture<Object> reply;
    JToolTip tip;
    Point anchor;

    Fixture(Theme theme) {
      StudioTheme.install(theme);
      area = new InlineSourceArea(SOURCE);
      AeEditor.style(area);
      area.setSyntaxEditingStyle(AeTokenMaker.STYLE);
      viewport.setView(area);
      viewport.setSize(568, 150);
      viewport.setViewSize(new java.awt.Dimension(568, 230));
      area.doLayout();
      area.setCaretPosition(0);
      int offset = SOURCE.indexOf("mode") + 1;
      try {
        var bounds = area.modelToView2D(offset);
        point = new Point((int) bounds.getX() + 1, (int) bounds.getCenterY());
      } catch (javax.swing.text.BadLocationException bad) {
        throw new AssertionError(bad);
      }
      hover =
          new DocumentationHover(
              area,
              viewport,
              generation::get,
              (tip, anchor) -> {
                this.tip = tip;
                this.anchor = anchor;
                return () -> this.tip = null;
              });
      hover.requests(position -> {
        requestOffset = position;
        return reply = new CompletableFuture<>();
      });
    }

    void moveToMember() {
      hover.mouseMoved(
          new MouseEvent(area, MouseEvent.MOUSE_MOVED, 0, 0, point.x, point.y, 0, false));
    }
  }
}
