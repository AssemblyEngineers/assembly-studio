package org.assemblyengine.studio.ui;

import java.awt.Image;
import java.awt.Taskbar;
import java.awt.Window;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import org.jspecify.annotations.Nullable;

/// The smaller icons use simpler artwork so the shape stays legible at 64 pixels and below.
public final class AppIcon {
  private static final String RESOURCE_DIRECTORY = "/org/assemblyengine/studio/brand/";
  private static final int[] SIZES = {16, 32, 64, 128, 256, 512};
  private static @Nullable List<Image> images;

  private AppIcon() {}

  /// The icon at every size it is drawn in, smallest first.
  ///
  /// @throws UncheckedIOException if an image is missing from the app or cannot be read
  public static synchronized List<Image> images() {
    if (images == null) {
      var loaded = new ArrayList<Image>();
      for (int size : SIZES) {
        var name = RESOURCE_DIRECTORY + "app-icon-" + size + ".png";
        try (var in = AppIcon.class.getResourceAsStream(name)) {
          if (in == null) throw new IOException("no app icon at " + name);
          loaded.add(ImageIO.read(in));
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      }
      images = List.copyOf(loaded);
    }
    return images;
  }

  /// Gives a window the icon. Windows and Linux show it in the title bar and the task switcher;
  /// macOS ignores it and shows the Dock icon instead.
  public static void applyTo(Window window) {
    window.setIconImages(images());
  }

  /// Sets the Dock or taskbar icon where the desktop lets an app set one. Studio starts from a
  /// launcher script and not an app bundle, so without this macOS shows the Java cup.
  public static void installTaskbarIcon() {
    if (!Taskbar.isTaskbarSupported()) return;
    var taskbar = Taskbar.getTaskbar();
    if (taskbar.isSupported(Taskbar.Feature.ICON_IMAGE)) {
      taskbar.setIconImage(images().getLast());
    }
  }
}
