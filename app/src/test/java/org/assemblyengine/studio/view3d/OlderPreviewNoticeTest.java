package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OlderPreviewNoticeTest {
  @ParameterizedTest
  @CsvSource({"true, false, Cells", "false, true, Shapes", "true, true, Shapes and cells"})
  void slicesAndSceneShareTheFullCaptionAndHelp(boolean cells, boolean outlines, String subject)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var blocked = new DesignState(DesignState.Facts.empty().withErrors(1, "wall.ae"));
      var label = new JLabel();
      View3dPane.olderCaption(label, cells, outlines, false, blocked);
      assertEquals(subject + " from before your last change", label.getText());
      assertEquals(subject + " update when you fix the finding.", label.getToolTipText());
      View3dPane.olderCaption(label, cells, outlines, true, blocked);
      assertEquals(subject + " from the last check while the engine starts", label.getText());
      assertEquals(subject + " update when the engine is ready.", label.getToolTipText());
    });
  }

  @Test
  void largerFontsFitThroughRepeatedResizesAndEngineReload() throws Exception {
    var capture = new BufferedImage[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var width = new AtomicInteger();
      var notice = new OlderPreviewNotice(width::get, () -> {});
      var caption = WorkspaceTestSupport.component(notice, Prose.class);
      var action = WorkspaceTestSupport.component(notice, JButton.class);
      var checking = new DesignState(DesignState.Facts.empty());
      notice.present(
          OlderPreviewNotice.Caption.describing(true, true, false, checking),
          OlderPreviewNotice.FindingLink.ALL);
      assertEquals("Show findings", action.getAccessibleContext().getAccessibleName());
      assertEquals("view.findings", action.getClientProperty("studio.actionId"));
      caption.setFont(caption.getFont().deriveFont(caption.getFont().getSize2D() * 2));
      action.setFont(action.getFont().deriveFont(action.getFont().getSize2D() * 2));

      width.set(760);
      place(notice);
      assertTrue(action.getX() > caption.getX() + caption.getWidth());
      assertTextFits(caption, false);
      int wideHeight = notice.getHeight();

      width.set(220);
      place(notice);
      assertTrue(caption.getY() + caption.getHeight() < action.getY());
      assertTrue(notice.getHeight() > wideHeight);
      assertEquals(action.getPreferredSize(), action.getSize());
      assertTrue(new Rectangle(notice.getSize()).contains(action.getBounds()));
      assertTextFits(caption, true);
      capture[0] = paint(notice);

      width.set(760);
      place(notice);
      assertEquals(wideHeight, notice.getHeight());
      assertTextFits(caption, false);

      width.set(220);
      notice.present(OlderPreviewNotice.Caption.describing(true, true, true, checking), null);
      place(notice);
      assertFalse(action.isVisible());
      assertTextFits(caption, true);
      assertEquals(caption.getText(), caption.getAccessibleContext().getAccessibleName());
      assertEquals(
          "Shapes and cells update when the engine is ready.",
          caption.getAccessibleContext().getAccessibleDescription());
      assertFalse(caption.isEditable());
      assertEquals(
          2,
          notice.getAccessibleContext().getAccessibleChildrenCount(),
          "No finding during reload");
      notice.present(null, null);
      assertEquals(0, notice.getAccessibleContext().getAccessibleChildrenCount());
    });
    View3dPaneTest.write(capture[0], "older-preview-scaled-light");
  }

  private static void place(OlderPreviewNotice notice) {
    notice.setSize(notice.getPreferredSize());
    notice.doLayout();
  }

  private static void assertTextFits(Prose caption, boolean wraps) {
    try {
      var last = caption.modelToView2D(caption.getDocument().getLength());
      assertEquals(wraps, last.getY() > caption.modelToView2D(0).getY());
      assertTrue(last.getX() <= caption.getWidth(), last.toString());
      assertTrue(last.getMaxY() <= caption.getHeight(), last.toString());
    } catch (BadLocationException failure) {
      throw new AssertionError(failure);
    }
  }

  private static BufferedImage paint(OlderPreviewNotice notice) {
    var image =
        new BufferedImage(notice.getWidth(), notice.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      notice.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }
}
