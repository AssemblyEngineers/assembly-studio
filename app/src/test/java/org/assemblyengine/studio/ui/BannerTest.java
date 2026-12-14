package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

final class BannerTest {
  private static final int[] WIDTHS = {1000, 580, 320, 580, 1000};

  @Test
  void headlineColorTracksThemeChangesAtTheSameWidth() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var banner =
          new Banner(Banner.Kind.INFO, "Language service unavailable.", "Details", null, null);
      var headline = find(banner, JLabel.class, "bannerHeadline");
      banner.setSize(320, 100);
      banner.preferredSizeForWidth(320);
      assertTrue(headline.getText().contains(StudioTheme.hex("accent-text")));

      for (var theme : Theme.values()) {
        StudioTheme.install(theme);
        SwingUtilities.updateComponentTreeUI(banner);
        banner.preferredSizeForWidth(320);
        assertTrue(headline.getText().contains(StudioTheme.hex("accent-text")), theme.name());
      }
    });
  }

  @Test
  void headlineAndDetailWrapAtAvailableWidthInEveryTheme() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);

    for (var theme : Theme.values()) {
      var imagesRef = new AtomicReference<java.util.Map<Integer, BufferedImage>>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var body = Ui.small("Component reload details remain visible.", "text-secondary");
        var action = Buttons.secondary("Open finding");
        var headlineText =
            "The active design file has a syntax finding, so no element in this site "
                + "can be bound until it parses. This headline continues with enough "
                + "words to wrap at each editor width. /sites/"
                + "unbroken-headline-path-segment-that-must-wrap-even-without-spaces-"
                + "abcdefghijklmnopqrstuvwxyz0123456789".repeat(4);
        var banner =
            new Banner(
                Banner.Kind.WARN,
                "Binding paused.",
                headlineText,
                "Evidence: /sites/example-rail-yard/designs/"
                    + "a-long-folder-name-that-needs-to-wrap-at-wide-editor-sizes/".repeat(3)
                    + "plan-with-many-cells-and-a-long-name.json",
                body,
                action);
        var editor = new JPanel(new BorderLayout());
        editor.setBorder(new EmptyBorder(0, 0, 0, 0));
        editor.add(banner, BorderLayout.NORTH);
        editor.add(new JPanel(), BorderLayout.CENTER);
        var images = new java.util.LinkedHashMap<Integer, BufferedImage>();
        var headline = find(banner, JLabel.class, "bannerHeadline");
        var detail = find(banner, JTextArea.class, "bannerDetail");

        for (var width : WIDTHS) {
          editor.setSize(width, 700);
          layoutParent(editor, banner);
          assertTrue(headline.getText().contains("<br>"), headline.getText());
          assertTrue(headline.getHeight() >= headline.getPreferredSize().height);
          assertTrue(detail.getHeight() >= detail.getPreferredSize().height);
          assertTrue(
              headline.getHeight() > headline.getFontMetrics(headline.getFont()).getHeight());
          assertTrue(detail.getHeight() > detail.getFontMetrics(detail.getFont()).getHeight());
          assertTrue(body.isVisible() && body.getHeight() > 0);
          assertTrue(action.isVisible() && action.getHeight() > 0);
          assertWithin(banner, headline);
          assertWithin(banner, detail);
          assertWithin(banner, body);
          assertWithin(banner, action);
          assertTrue(headline.getText().contains(StudioTheme.hex("warning-text")));
          assertEquals(
              "Binding paused. " + headlineText,
              headline.getAccessibleContext().getAccessibleName());

          var image = new BufferedImage(width, banner.getHeight(), BufferedImage.TYPE_INT_ARGB);
          var graphics = image.createGraphics();
          banner.paint(graphics);
          graphics.dispose();
          images.put(width, image);
        }
        imagesRef.set(images);
      });

      for (var width : WIDTHS) {
        var image = imagesRef.get().get(width);
        var file = output.resolve("banner-" + theme.name().toLowerCase() + "-" + width + ".png");
        ImageIO.write(image, "png", file.toFile());
        assertTrue(Files.size(file) > 0);
      }
    }
  }

  private static void layoutParent(JPanel parent, Banner banner) {
    for (int pass = 0; pass < 3; pass++) {
      parent.doLayout();
      layoutRecursively(banner);
    }
    assertTrue(banner.getHeight() >= banner.getPreferredSize().height);
  }

  private static void layoutRecursively(Container container) {
    container.doLayout();
    for (var child : container.getComponents()) {
      if (child instanceof Container nested) layoutRecursively(nested);
    }
  }

  private static void assertWithin(Container parent, Component child) {
    var location = SwingUtilities.convertPoint(child, 0, 0, parent);
    assertTrue(location.x + child.getWidth() <= parent.getWidth() - parent.getInsets().right);
    assertTrue(location.y + child.getHeight() <= parent.getHeight() - parent.getInsets().bottom);
  }

  private static <T extends Component> T find(Container root, Class<T> type, String name) {
    if (type.isInstance(root) && name.equals(((javax.swing.JComponent) root).getName())) {
      return type.cast(root);
    }
    for (var child : root.getComponents()) {
      if (child instanceof Container nested) {
        var found = find(nested, type, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
