package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The preview's notice row for loading: one sentence in every view, never truncated, and quiet for
/// assistive technology.
class PreviewLoadingNoticeTest {
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));

  @ParameterizedTest
  @EnumSource(Theme.class)
  void everyViewShowsTheSameSentenceWithCancelLoading(Theme theme) throws Exception {
    onEdt(() -> {
      StudioTheme.install(theme);
      var cancelled = new AtomicInteger();
      var pane = new View3dPane(new Empty(), ignored -> {});
      try {
        pane.setSize(520, 360);
        pane.showPreviewProgress(
            new TileStreamer.PreviewProgress(
                "Loading the world: 30%", 3, 10, null, cancelled::incrementAndGet, null));
        for (var mode :
            List.of(ViewMode.SCENE, ViewMode.PLAN, ViewMode.ELEVATION, ViewMode.RENDER)) {
          pane.setMode(mode);
          layoutTwice(pane);
          assertEquals(mode, pane.mode());
          assertEquals("Loading the world: 30%", sentence(pane), mode.label());
          var cancel = button(pane, "Cancel loading");
          assertTrue(cancel.isVisible(), mode.label());
          assertFalse(button(pane, "Retry").isVisible(), mode.label());
          capture(pane, "loading-" + mode.name().toLowerCase() + "-" + theme.id());
        }
        button(pane, "Cancel loading").doClick();
        assertEquals(1, cancelled.get());
      } finally {
        pane.close();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aNarrowPreviewWrapsTheSentenceBeforeHidingAButton(Theme theme) throws Exception {
    onEdt(() -> {
      StudioTheme.install(theme);
      var pane = new View3dPane(new Empty(), ignored -> {});
      try {
        pane.setMode(ViewMode.PLAN);
        for (int width : List.of(250, 380, 520)) {
          pane.setSize(width, 360);
          pane.showPreviewProgress(
              new TileStreamer.PreviewProgress(
                  "Still loading the world after 20 s: 30%", 3, 10, null, () -> {}, null));
          layoutTwice(pane);
          assertWholeRow(pane, "Cancel loading");
          pane.showPreviewProgress(
              new TileStreamer.PreviewProgress(
                  "World not loaded. Design cells still show.", 3, 10, null, null, () -> {}));
          layoutTwice(pane);
          assertWholeRow(pane, "Retry");
          pane.showPreviewProgress(
              new TileStreamer.PreviewProgress(
                  "World partly loaded. Design cells still show.", 3, 10, null, null, () -> {}));
          layoutTwice(pane);
          assertWholeRow(pane, "Retry");
          if (width == 380) capture(pane, "loading-partly-" + theme.id());
          pane.showPreviewProgress(
              new TileStreamer.PreviewProgress(
                  "World not loaded. Design cells still show.", 3, 10, null, null, () -> {}));
          layoutTwice(pane);
          if (width == 250) {
            capture(pane, "loading-wrapped-" + theme.id());
            var text = textArea(pane);
            assertTrue(
                text.getHeight() > 1.5 * text.getFontMetrics(text.getFont()).getHeight(),
                "the cancelled sentence wraps to two lines at 250 px");
          }
        }
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void aNewNoticeMeasuresAtThePreviewWidthRatherThanItsPreviousNarrowWidth() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new Empty(), ignored -> {});
      try {
        pane.setSize(420, 500);
        show(pane, "Solved with grade.");
        layoutTwice(pane);
        var row = textArea(pane).getParent();
        int expected = row.getPreferredSize().height;
        row.setSize(1, row.getHeight());
        assertEquals(expected, row.getPreferredSize().height);
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void assistiveTextChangesInKindAtOnceAndByPercentageEveryTenSeconds() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new Empty(), ignored -> {});
      try {
        var clock = new AtomicLong();
        pane.useAnnouncementClock(clock::get);
        pane.setSize(520, 360);
        show(pane, "Loading the world: 0%");
        assertEquals("Loading the world: 0%", spoken(pane));
        clock.set(TimeUnit.SECONDS.toNanos(3));
        show(pane, "Loading the world: 10%");
        show(pane, "Loading the world: 20%");
        assertEquals("Loading the world: 20%", sentence(pane), "the sentence is always current");
        assertEquals("Loading the world: 0%", spoken(pane), "the spoken text waits ten seconds");
        clock.set(TimeUnit.SECONDS.toNanos(11));
        show(pane, "Loading the world: 30%");
        assertEquals("Loading the world: 30%", spoken(pane));
        clock.set(TimeUnit.SECONDS.toNanos(12));
        show(pane, "Still loading the world after 20 s: 40%");
        assertEquals(
            "Still loading the world after 20 s: 40%", spoken(pane), "a new kind is heard at once");
        show(pane, "World not loaded. Design cells still show.");
        assertEquals("World not loaded. Design cells still show.", spoken(pane));
      } finally {
        pane.close();
      }
    });
  }

  private static void show(View3dPane pane, String message) {
    pane.showPreviewProgress(
        new TileStreamer.PreviewProgress(message, 1, 10, null, () -> {}, null));
  }

  /// Every visible button, and the sentence, lie inside the row and do not overlap.
  private static void assertWholeRow(View3dPane pane, String label) {
    var text = textArea(pane);
    var button = button(pane, label);
    assertTrue(button.isVisible(), label + " is shown");
    var row = text.getParent();
    var textBox = text.getBounds();
    var buttonBox = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), row);
    var rowBox = new Rectangle(row.getSize());
    assertTrue(rowBox.contains(buttonBox), label + " is inside the row at " + pane.getWidth());
    assertTrue(rowBox.contains(textBox), "the sentence is inside the row");
    assertFalse(textBox.intersects(buttonBox), "the sentence leaves the button its room");
    assertTrue(
        text.getPreferredSize().height <= text.getHeight() + 1,
        "the whole sentence fits its box, not truncated at " + pane.getWidth());
    var footer = SwingUtilities.convertRectangle(row, rowBox, pane);
    assertTrue(new Rectangle(pane.getSize()).contains(footer), "the row is inside the preview");
  }

  private static String sentence(View3dPane pane) {
    return textArea(pane).getText();
  }

  private static String spoken(View3dPane pane) {
    return textArea(pane).getAccessibleContext().getAccessibleName();
  }

  private static JTextComponent textArea(Container root) {
    var found = find(root, JTextComponent.class, "previewLoadingText");
    assertNotNull(found);
    return found;
  }

  private static JButton button(Container root, String label) {
    var found = find(root, JButton.class, label);
    assertNotNull(found, label);
    return found;
  }

  private static <T extends Component> T find(Component component, Class<T> type, String key) {
    if (type.isInstance(component)
        && (key.equals(component.getName())
            || key.equals(component.getAccessibleContext().getAccessibleName())
            || component instanceof JButton b && key.equals(b.getText())))
      return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type, key);
        if (found != null) return found;
      }
    return null;
  }

  private static void layoutTwice(Component component) {
    for (int pass = 0; pass < 3; pass++) layoutAll(component);
  }

  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private static void capture(View3dPane pane, String name) {
    var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      pane.printAll(g);
    } finally {
      g.dispose();
    }
    try {
      Files.createDirectories(OUT);
      ImageIO.write(image, "png", OUT.resolve("preview-" + name + ".png").toFile());
    } catch (java.io.IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  private static void onEdt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  private static final class Empty implements SceneSource {
    @Override
    public TextureAtlas atlas() {
      return null;
    }

    @Override
    public List<TileMesh> meshes() {
      return List.of();
    }

    @Override
    public void onChange(Runnable listener) {}
  }
}
