package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

final class DiffViewportTest {
  private static final String BEFORE =
      Stream.of("platform", "leg_nw", "leg_ne", "leg_sw", "leg_se")
          .map(name ->
              """
              cells %s {
                box = [2, 1, 2]
                block = "minecraft:stone"
              }
              """
                  .formatted(name))
          .collect(Collectors.joining("\n"));
  private static final String AFTER = BEFORE.replace("minecraft:stone", "minecraft:glass");

  @TempDir Path temporary;

  @Test
  void theGutterAndTextShareTheScrolledOriginAfterLayout() throws Exception {
    onEdt(() -> {
      var diff = fiveChanges();
      size(diff, 270, 324);
      selectChange(diff, 5);
      var scroll = scroll(diff);
      scroll.getHorizontalScrollBar().setValue(35);
      layout(diff);

      assertTrue(scroll.getViewport().getViewPosition().y > 0);
      assertTrue(scroll.getViewport().getViewPosition().x > 0);
      assertEquals(0, scroll.getRowHeader().getViewPosition().x);
      assertAligned(diff);
      return null;
    });
  }

  @Test
  void decreasingTheAvailableHeightKeepsTheChangeThatWasInView() throws Exception {
    onEdt(() -> {
      var diff = fiveChanges();
      size(diff, 600, 700);
      selectChange(diff, 4);
      assertChangeInView(diff);

      size(diff, 540, 324);

      assertEquals(4, diff.currentChange());
      assertChangeInView(diff);
      return null;
    });
  }

  @Test
  void aLargerFontKeepsTheChangeAndTheGutterInView() throws Exception {
    onEdt(() -> {
      var diff = fiveChanges();
      size(diff, 540, 324);
      selectChange(diff, 4);
      var area = area(diff);
      int oldWidth = scroll(diff).getRowHeader().getWidth();

      area.setFont(area.getFont().deriveFont(area.getFont().getSize2D() * 2));
      layout(diff);

      assertChangeInView(diff);
      assertTrue(scroll(diff).getRowHeader().getWidth() > oldWidth);
      assertAligned(diff);
      return null;
    });
  }

  @Test
  void aContextCaretMovedByTheKeyboardStaysInViewWithItsSelection() throws Exception {
    var diff =
        onEdt(() -> {
          var view = fiveChanges();
          ReviewScreenshotTest.capture(view, new Dimension(600, 700), () -> {});
          var area = area(view);
          area.setCaretPosition(area.getLineStartOffset(area.getLineCount() - 2));
          return view;
        });
    onEdt(() -> {
      var area = area(diff);
      int start = area.getCaretPosition();
      press(area, KeyEvent.VK_DOWN, InputEvent.SHIFT_DOWN_MASK);
      int end = area.getSelectionEnd();
      assertTrue(end > start);
      assertEquals(0, diff.currentChange());

      area.getCaret().setSelectionVisible(true);
      var image = ReviewScreenshotTest.capture(diff, new Dimension(540, 324), () -> {});

      assertEquals(start, area.getSelectionStart());
      assertEquals(end, area.getSelectionEnd());
      assertTrue(scroll(diff).getViewport().getViewRect().contains(caretRow(area)));
      var selected = row(area, area.getLineOfOffset(start));
      selected.width = area.getVisibleRect().width - selected.x;
      assertTrue(
          hasColor(
              image,
              SwingUtilities.convertRectangle(area, selected, diff),
              "surface-selected-focus"));
      return null;
    });
  }

  @Test
  void manualReadingSurvivesShrinkAndFontChangeAfterTheCaretRepaints() throws Exception {
    var diff =
        onEdt(() -> {
          var view = fiveChanges();
          size(view, 540, 324);
          selectChange(view, 5);
          scroll(view).getVerticalScrollBar().setValue(row(area(view), 2).y);
          return view;
        });
    onEdt(() -> {
      var area = area(diff);
      var viewport = scroll(diff).getViewport();
      assertEquals(row(area, 2).y, viewport.getViewPosition().y);

      size(diff, 500, 260);
      area.setFont(area.getFont().deriveFont(area.getFont().getSize2D() * 2));
      layout(diff);

      assertEquals(row(area, 2).y, viewport.getViewPosition().y);
      assertFalse(viewport.getViewRect().intersects(caretRow(area)));
      assertEquals(5, diff.currentChange());
      assertAligned(diff);
      return null;
    });
  }

  @Test
  void aQueuedCaretRepaintCannotScrollTheNewRevision() throws Exception {
    var diff =
        onEdt(() -> {
          var view = fiveChanges();
          size(view, 540, 324);
          selectChange(view, 5);
          view.setTexts(BEFORE, AFTER.replace("glass", "dirt"));
          layout(view);
          assertEquals(0, scroll(view).getViewport().getViewPosition().y);
          scroll(view).getVerticalScrollBar().setValue(row(area(view), 4).y);
          return view;
        });
    onEdt(() -> {
      assertEquals(0, diff.currentChange());
      assertEquals(row(area(diff), 4).y, scroll(diff).getViewport().getViewPosition().y);
      assertAligned(diff);
      return null;
    });
  }

  @Test
  void theVisibleFoldRespondsToThePointerAtItsScrolledRow() throws Exception {
    onEdt(() -> {
      var diff = foldedDiff();
      size(diff, 540, 230);
      var area = area(diff);
      int fold = area.getLineOfOffset(area.getText().indexOf("… "));
      int count = area.getLineCount();
      var scroll = scroll(diff);
      scroll.getVerticalScrollBar().setValue(row(area, fold - 2).y);
      layout(diff);
      assertTrue(scroll.getViewport().getViewPosition().y > 0);
      Point target = gutterPoint(scroll, row(area, fold));

      sendGutterMouse(scroll, gutterPoint(scroll, row(area, fold - 1)), MouseEvent.MOUSE_CLICKED);
      assertEquals(count, area.getLineCount());
      sendGutterMouse(scroll, target, MouseEvent.MOUSE_MOVED);
      assertEquals(Cursor.HAND_CURSOR, scroll.getRowHeader().getView().getCursor().getType());
      sendGutterMouse(scroll, target, MouseEvent.MOUSE_CLICKED);
      layout(diff);

      assertTrue(area.getLineCount() > count);
      assertFalse(area.getText().contains("… "));
      assertEquals(fold, area.getCaretLineNumber());
      assertEquals(target, gutterPoint(scroll, row(area, fold)));
      assertAligned(diff);
      return null;
    });
  }

  @Test
  void expandingAnOffscreenFoldWithEnterKeepsTheLineBeingRead() throws Exception {
    var diff =
        onEdt(() -> {
          var view = foldedDiff();
          size(view, 540, 230);
          var area = area(view);
          int fold = area.getLineOfOffset(area.getText().indexOf("… "));
          area.setCaretPosition(area.getLineStartOffset(fold));
          int reading = area.getLineOfOffset(area.getText().indexOf("cells leg_ne"));
          scroll(view).getVerticalScrollBar().setValue(row(area, reading).y);
          press(area, KeyEvent.VK_ENTER, 0);
          layout(view);
          return view;
        });
    onEdt(() -> {
      var area = area(diff);
      int reading = area.getLineOfOffset(area.getText().indexOf("cells leg_ne"));
      assertFalse(area.getText().contains("… "));
      assertEquals(row(area, reading).y, scroll(diff).getViewport().getViewPosition().y);
      assertAligned(diff);
      return null;
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void checkpointReviewKeepsChangeFourAlignedWhenFindingsOpensAndTheWorkspaceShrinks(Theme theme)
      throws Exception {
    var workspace = openCheckpointReview(theme);
    try {
      var image =
          onEdt(() -> {
            var diff = proposals(workspace.proposals()).pane().diffView();
            size(workspace, 1440, 900);
            selectChange(diff, 4);
            var wide = ReviewScreenshotTest.capture(workspace, new Dimension(1440, 900), () -> {});
            assertChangeInView(diff);
            var reference = gutterRows(workspace, diff, wide);

            workspace.run("view.findings");
            layout(workspace);
            assertTrue(workspace.dockHost().isOpen("findings"));
            assertChangeInView(diff);

            var compact =
                ReviewScreenshotTest.capture(workspace, new Dimension(960, 640), () -> {});
            assertSame(diff, proposals(workspace.proposals()).pane().diffView());
            assertEquals(4, diff.currentChange());
            assertChangeInView(diff);
            assertTrue(scroll(diff).getViewport().getViewPosition().y > 0);
            assertAligned(diff);
            var actual = gutterRows(workspace, diff, compact);
            assertArrayEquals(
                reference, actual, "line numbers, signs, tint and accent move together");
            assertChangeColors(workspace, diff, compact);
            return compact;
          });
      ReviewScreenshotTest.writeCapture("checkpoint-compact-diff", theme, image);
    } finally {
      SwingUtilities.invokeAndWait(workspace::dispose);
    }
  }

  private WorkspaceView openCheckpointReview(Theme theme) throws Exception {
    var root = Files.createDirectory(temporary.resolve("platform")).toRealPath();
    Files.writeString(root.resolve("site.ae"), "site platform { language = 1 }\n");
    var design = Files.writeString(root.resolve("platform.ae"), BEFORE);
    var preferences = new StudioPreferences(temporary.resolve("settings/preferences.properties"));
    preferences.setSiteTrust(root, false);
    var workspace =
        onEdt(() -> {
          StudioTheme.install(theme);
          return WorkspaceView.of(DemoSite.openLocal(root))
              .changeTheme(value -> {})
              .preferences(preferences)
              .build();
        });
    boolean opened = false;
    try {
      WorkspaceTestSupport.awaitLoaded(workspace);
      awaitState(
          () -> workspace.unavailableReason(ProposalController.SAVE_CHECKPOINT) == null,
          "Save checkpoint");
      SwingUtilities.invokeAndWait(() -> workspace.run(ProposalController.SAVE_CHECKPOINT));
      awaitState(
          () -> workspace.unavailableReason(ProposalController.REVIEW) == null, "Review changes");
      Files.writeString(design, AFTER);
      SwingUtilities.invokeAndWait(() -> {
        proposals(workspace.proposals())
            .cellsForTest(() -> {
              throw new IOException("No world snapshot is chosen for design checks.");
            });
        workspace.run(ProposalController.REVIEW);
      });
      awaitState(() -> workspace.editorPanel().comparing(), "checkpoint comparison");
      opened = true;
      return workspace;
    } finally {
      if (!opened) SwingUtilities.invokeAndWait(workspace::dispose);
    }
  }

  private static int[] gutterRows(Component root, DiffView diff, BufferedImage image)
      throws BadLocationException {
    var header = scroll(diff).getRowHeader();
    var area = area(diff);
    var top = SwingUtilities.convertPoint(area, 0, caretRow(area).y, root);
    var origin = SwingUtilities.convertPoint(header, 0, 0, root);
    return image.getRGB(
        origin.x, top.y, header.getWidth(), area.getLineHeight() * 2, null, 0, header.getWidth());
  }

  private static void assertChangeColors(Component root, DiffView diff, BufferedImage image)
      throws BadLocationException {
    var area = area(diff);
    var header = scroll(diff).getRowHeader();
    var top = SwingUtilities.convertPoint(area, 0, caretRow(area).y, root);
    var gutter = SwingUtilities.convertPoint(header, 0, 0, root);
    int height = area.getLineHeight();
    for (int offset : new int[] {0, height}) {
      int y = top.y + offset;
      assertEquals(StudioTheme.color("accent").getRGB(), image.getRGB(gutter.x, y));
      int tint = StudioTheme.color(offset == 0 ? "diff-removed-bg" : "diff-added-bg").getRGB();
      assertEquals(tint, image.getRGB(gutter.x + header.getWidth() / 2, y));
      assertEquals(tint, image.getRGB(top.x, y));
      var band = new Rectangle(gutter.x, y, header.getWidth(), height);
      assertTrue(hasColor(image, band, "text-muted"), "line number foreground");
      assertTrue(
          hasColor(image, band, offset == 0 ? "danger-text" : "success-text"),
          "change sign foreground");
    }
  }

  private static boolean hasColor(BufferedImage image, Rectangle bounds, String token) {
    int expected = StudioTheme.color(token).getRGB();
    for (int y = bounds.y; y < bounds.y + bounds.height; y++) {
      for (int x = bounds.x; x < bounds.x + bounds.width; x++) {
        if (image.getRGB(x, y) == expected) return true;
      }
    }
    return false;
  }

  private static Point gutterPoint(JScrollPane scroll, Rectangle row) {
    var point =
        SwingUtilities.convertPoint(
            scroll.getViewport().getView(), 0, row.y + row.height / 2, scroll.getRowHeader());
    point.x = scroll.getRowHeader().getWidth() / 2;
    return point;
  }

  private static void sendGutterMouse(JScrollPane scroll, Point point, int id) {
    var header = scroll.getRowHeader();
    var target = SwingUtilities.getDeepestComponentAt(header, point.x, point.y);
    assertSame(header.getView(), target);
    var local = SwingUtilities.convertPoint(header, point, target);
    boolean click = id == MouseEvent.MOUSE_CLICKED;
    target.dispatchEvent(
        new MouseEvent(
            target,
            id,
            0,
            0,
            local.x,
            local.y,
            0,
            0,
            click ? 1 : 0,
            false,
            click ? MouseEvent.BUTTON1 : MouseEvent.NOBUTTON));
  }

  private static void press(Component source, int key, int modifiers) {
    assertTrue(
        SwingUtilities.processKeyBindings(
            new KeyEvent(
                source, KeyEvent.KEY_PRESSED, 0, modifiers, key, KeyEvent.CHAR_UNDEFINED)));
  }

  private static DiffView foldedDiff() {
    StudioTheme.install(Theme.DARK);
    var before = BEFORE.replace("cells leg_nw", "// Platform notes\n".repeat(24) + "cells leg_nw");
    return new DiffView(
        "platform.ae", before, before.replace("minecraft:stone", "minecraft:glass"));
  }

  private static DiffView fiveChanges() {
    StudioTheme.install(Theme.DARK);
    return new DiffView("platform.ae", BEFORE, AFTER);
  }

  private static void selectChange(DiffView diff, int change) {
    for (int index = 0; index < change; index++) {
      assertTrue(diff.nextChange());
    }
    assertEquals(change, diff.currentChange());
  }

  private static JScrollPane scroll(DiffView diff) {
    return (JScrollPane) ((BorderLayout) diff.getLayout()).getLayoutComponent(BorderLayout.CENTER);
  }

  private static void assertAligned(DiffView diff) {
    var scroll = scroll(diff);
    assertEquals(
        scroll.getViewport().getViewPosition().y, scroll.getRowHeader().getViewPosition().y);
    assertEquals(
        scroll.getViewport().getViewSize().height, scroll.getRowHeader().getViewSize().height);
  }

  private static void assertChangeInView(DiffView diff) throws BadLocationException {
    var viewport = scroll(diff).getViewport();
    var area = area(diff);
    var change = caretRow(area);
    change.height = area.getLineHeight() * 2;
    assertTrue(
        viewport.getViewRect().contains(change),
        () -> change + " outside " + viewport.getViewRect());
  }

  private static RSyntaxTextArea area(DiffView diff) {
    return (RSyntaxTextArea) scroll(diff).getViewport().getView();
  }

  private static Rectangle row(RSyntaxTextArea area, int line) throws BadLocationException {
    return area.modelToView2D(area.getLineStartOffset(line)).getBounds();
  }

  private static Rectangle caretRow(RSyntaxTextArea area) throws BadLocationException {
    return area.modelToView2D(area.getCaretPosition()).getBounds();
  }

  private static void size(Component component, int width, int height) {
    component.setSize(width, height);
    layout(component);
  }

  private static void layout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        layout(child);
      }
    }
  }
}
