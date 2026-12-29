package org.assemblyengine.studio.shell;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.theme.Tokens;
import org.jspecify.annotations.Nullable;

/// A small picture of the sample as Studio's 3D preview draws it.
///
/// The picture is `sample-preview.png`, rendered from the recorded sample (see
/// `SamplePreviewPictureSizeTest` for how to regenerate it). It was rendered in Dark, so
/// [SampleGround] lifts the pavilion off Dark's canvas and the box lays it on the canvas color of
/// the theme in use, as the preview itself would draw it. If the resource cannot be read the box
/// shows only that color, and the sample's action beside it still works.
final class SamplePreview extends JComponent {
  private static final int WIDTH = 12 * StudioTheme.px("space-12");
  private static final int HEIGHT = 7 * StudioTheme.px("space-12");
  private static final String DESCRIPTION =
      "The recorded sample in the 3D preview: a small pavilion with a stepped roof on a meadow.";
  private final @Nullable BufferedImage picture = read();
  private boolean small;

  SamplePreview() {
    setOpaque(false);
    getAccessibleContext().setAccessibleName("Sample site preview");
    getAccessibleContext().setAccessibleDescription(DESCRIPTION);
  }

  /// A smaller box, for the room beside a list of recent sites.
  void small(boolean small) {
    this.small = small;
    revalidate();
  }

  private static @Nullable BufferedImage read() {
    try (var stream = SamplePreview.class.getResourceAsStream("sample-preview.png")) {
      var recorded = stream == null ? null : ImageIO.read(stream);
      return recorded == null
          ? null
          : SampleGround.lift(recorded, Tokens.get().color("surface-canvas", Theme.DARK));
    } catch (IOException unreadable) {
      return null;
    }
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) {
      accessibleContext =
          new AccessibleJComponent() {
            @Override
            public AccessibleRole getAccessibleRole() {
              return AccessibleRole.ICON;
            }
          };
    }
    return accessibleContext;
  }

  @Override
  public Dimension getPreferredSize() {
    return small ? new Dimension(WIDTH * 2 / 3, HEIGHT * 2 / 3) : new Dimension(WIDTH, HEIGHT);
  }

  @Override
  public Dimension getMinimumSize() {
    return getPreferredSize();
  }

  @Override
  public Dimension getMaximumSize() {
    return getPreferredSize();
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(
          RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
      int arc = StudioTheme.px("radius-sm");
      g.setClip(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), arc, arc));
      g.setColor(StudioTheme.color("surface-canvas"));
      g.fillRect(0, 0, getWidth(), getHeight());
      if (picture != null) {
        double scale =
            Math.max(
                (double) getWidth() / picture.getWidth(),
                (double) getHeight() / picture.getHeight());
        int width = (int) Math.round(picture.getWidth() * scale);
        int height = (int) Math.round(picture.getHeight() * scale);
        g.drawImage(
            picture, (getWidth() - width) / 2, (getHeight() - height) / 2, width, height, null);
      }
      g.setClip(null);
      g.setColor(StudioTheme.color("border-subtle"));
      g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
    } finally {
      g.dispose();
    }
  }
}
