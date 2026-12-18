package org.assemblyengine.studio.workspace;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.view3d.SamplePreviewCapture;

/// Observes the installed block picker just before it would open a native popup.
public final class SampleBlockBrowse {
  private SampleBlockBrowse() {}

  public static CompletableFuture<QuickPicker<String>> observe(WorkspaceView workspace) {
    var opened = new CompletableFuture<QuickPicker<String>>();
    var cells = (CellEditor) workspace.elementInspector().cellControls();
    cells.pickerDisplayForTest((picker, anchor) -> {
      opened.complete(picker);
      return null;
    });
    return opened;
  }

  public static void capture(QuickPicker<String> picker, Path file) throws IOException {
    var popup = new Popover(picker);
    popup.setSize(popup.getPreferredSize());
    SamplePreviewCapture.layout(popup);
    var image = new BufferedImage(popup.getWidth(), popup.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      popup.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    if (!ImageIO.write(image, "png", file.toFile())) throw new IOException("No PNG writer");
  }
}
