package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.AlphaComposite;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ExtensionOverlayTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void eachPrimitiveProducesVisibleTokenColoredPixelsWithoutStartingGl(Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var pane = pane();
      try {
        var baseline = paint(pane);
        var line = pane.extensionOverlay("line", () -> overlay(line()));
        var image = paint(pane);
        assertEquals(StudioTheme.color("accent").getRGB(), image.getRGB(320, 240));
        assertNotEquals(baseline.getRGB(320, 240), image.getRGB(320, 240));
        line.close();

        var shape = pane.extensionOverlay("shape", () -> overlay(square(3)));
        image = paint(pane);
        assertEquals(StudioTheme.color("accent").getRGB(), image.getRGB(320, 240));
        assertEquals(StudioTheme.color("accent").getRGB(), image.getRGB(340, 260));
        shape.close();

        var column =
            pane.extensionOverlay(
                "column",
                () ->
                    overlay(
                        new Viewport.ShadedColumn(point(-2, -2, -2), point(2, 2, 2), "accent")));
        image = paint(pane);
        assertNotEquals(baseline.getRGB(320, 240), image.getRGB(320, 240));
        assertNotEquals(
            StudioTheme.color("accent").getRGB(),
            image.getRGB(320, 240),
            "A shaded column remains translucent even with an opaque color token");
        assertNotEquals(baseline.getRGB(340, 260), image.getRGB(340, 260));
        assertEquals(columnPixel(baseline.getRGB(320, 240)), image.getRGB(320, 240));
        column.close();
        assertEquals(0, differences(baseline, paint(pane)));
        assertFalse(pane.isRendering());
        assertFalse(pane.hasFrame());
      } finally {
        pane.close();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void paintsTheSnapshotKeyInTheSceneAndRemovesItWithTheOverlay(Theme theme) throws Exception {
    var shot = new AtomicReference<BufferedImage>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var pane = pane();
      try {
        var baseline = paint(pane);
        var geometry =
            List.<Viewport.Primitive>of(
                new Viewport.Line(
                    point(-6, -2, 0), point(0, 2, 0), "earth-cut", "stroke-selection"),
                new Viewport.Line(
                    point(0, 2, 0), point(6, -1, 0), "earth-fill", "stroke-selection"));
        var entries =
            List.of(
                new Viewport.LegendEntry("Cut", "earth-cut"),
                new Viewport.LegendEntry("Fill", "earth-fill"));
        var snapshot = new AtomicReference<>(new Viewport.Overlay(geometry));
        var registration = pane.extensionOverlay("earthworks", snapshot::get);
        var geometryOnly = paint(pane);
        snapshot.set(new Viewport.Overlay(geometry, entries));
        pane.moveTo(pane.camera());
        var image = paint(pane);
        shot.set(image);

        var scene = ((BorderLayout) pane.getLayout()).getLayoutComponent(BorderLayout.CENTER);
        var bounds = scene.getBounds();
        int cut = StudioTheme.color("earth-cut").getRGB();
        int fill = StudioTheme.color("earth-fill").getRGB();
        int firstCutRow = -1;
        int firstFillRow = -1;
        boolean text = false;
        for (int y = 0; y < image.getHeight(); y++) {
          for (int x = 0; x < image.getWidth(); x++) {
            int rgb = image.getRGB(x, y);
            if (rgb == geometryOnly.getRGB(x, y)) continue;
            assertTrue(bounds.contains(x, y), "The key must stay inside the scene");
            if (rgb == cut && firstCutRow < 0) firstCutRow = y;
            if (rgb == fill && firstFillRow < 0) firstFillRow = y;
            if (rgb == StudioTheme.color("text-primary").getRGB()) text = true;
          }
        }
        assertTrue(firstCutRow >= 0 && firstFillRow > firstCutRow, "Ordered token swatches");
        assertTrue(text, "The key contains label text");
        snapshot.set(new Viewport.Overlay(geometry));
        pane.moveTo(pane.camera());
        assertEquals(0, differences(geometryOnly, paint(pane)));
        snapshot.set(new Viewport.Overlay(geometry, entries));
        registration.close();
        assertEquals(0, differences(baseline, paint(pane)));
      } finally {
        pane.close();
      }
    });
    View3dPaneTest.write(
        shot.get(), "extension-overlay-legend-" + theme.name().toLowerCase(Locale.ROOT));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void paintsOnlyOneLegendWhenTheFirstLayoutMovesItBetweenCorners(Theme theme) throws Exception {
    var shot = new AtomicReference<BufferedImage>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var layer = new ExtensionOverlayLayer(() -> {}, ignored -> {});
      var image = new BufferedImage(420, 280, BufferedImage.TYPE_INT_ARGB);
      var g = image.createGraphics();
      try {
        var drawing = new java.awt.Rectangle(0, 0, image.getWidth(), image.getHeight());
        var viewport = drawing.getSize();
        var obstacles = List.of(new java.awt.Rectangle(0, 190, 420, 90));
        var entries = List.of(new Viewport.LegendEntry("Fill", "earth-fill"));
        var dirty = new AtomicReference<java.awt.Rectangle>();
        var empty = new java.awt.Rectangle();
        int fill = StudioTheme.color("earth-fill").getRGB();
        paintLegendFrame(g, drawing);
        layer.paintChrome(
            g, drawing, empty, obstacles, empty, viewport, entries, true, false, dirty::set);
        int swatch = countPixels(image, fill);
        assertTrue(swatch > 0);

        // A partial canvas repaint reaches the new location but cannot clear the old one.
        paintLegendFrame(g, new java.awt.Rectangle(0, 140, 420, 140));
        layer.paintChrome(
            g, drawing, empty, List.of(), empty, viewport, entries, true, false, dirty::set);
        assertTrue(dirty.get().y < 140 && dirty.get().getMaxY() > 140);
        assertEquals(swatch, countPixels(image, fill));

        paintLegendFrame(g, dirty.get());
        layer.paintChrome(
            g, drawing, empty, List.of(), empty, viewport, entries, true, false, dirty::set);
        assertEquals(swatch, countPixels(image, fill));
        assertEquals(StudioTheme.color("surface-canvas").getRGB(), image.getRGB(373, 25));
        shot.set(image);
      } finally {
        g.dispose();
      }
    });
    View3dPaneTest.write(shot.get(), "prompt-single-fill-key-" + theme.id());
  }

  /// The Fill key once painted over the tool palette's Select button: with the coordinate row shown
  /// and the selected area toward the lower right, the key took the top-left corner, under the
  /// palette. Sizes come from the 1440x900 and 1280x800 windows the walkthrough captured, in the
  /// pane's coordinates.
  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void theLegendLaysOutBesideTheToolPalette(int compact) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var size = compact == 1 ? new Dimension(500, 620) : new Dimension(632, 704);
      var layer = new ExtensionOverlayLayer(() -> {}, ignored -> {});
      var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
      var g = image.createGraphics();
      try {
        var drawing = new java.awt.Rectangle(0, 32, size.width, size.height - 32 - 120);
        var palette = new java.awt.Rectangle(8, 40, 108, Math.min(535, drawing.height - 8));
        var shape =
            new java.awt.Rectangle(
                size.width * 2 / 5, 180, size.width * 3 / 5 - 50, drawing.height - 160);
        var entries = List.of(new Viewport.LegendEntry("Fill", "earth-fill"));
        var empty = new java.awt.Rectangle();
        g.setClip(new java.awt.Rectangle(size));
        layer.paintChrome(
            g,
            ExtensionOverlayLayer.besideRail(drawing, palette),
            shape,
            List.of(),
            empty,
            size,
            entries,
            true,
            false,
            ignored -> {});
        var key = layer.paintedKeyBounds();
        assertNotNull(key, "the key shows over the view");
        assertFalse(key.intersects(palette), "the key " + key + " covers the palette " + palette);
        assertTrue(drawing.contains(key), "the key stays inside the drawing");
      } finally {
        g.dispose();
      }
    });
  }

  /// The Fill key moved from the lower right to the top left when the coordinate row raised the
  /// guide strip, because the lifted key then touched the selected area's bounds. While drawing it
  /// keeps the lower right corner and rises by exactly what the strip grew, beside the palette.
  @Test
  void theKeyHoldsItsCornerWhileTheGuideStripGrows() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var size = new Dimension(632, 704);
      var palette = new java.awt.Rectangle(8, 40, 108, 535);
      // The selected area's bounds end just above the key's place with the strip alone.
      var shape = new java.awt.Rectangle(176, 170, 424, 390);
      var entries = List.of(new Viewport.LegendEntry("Fill", "earth-fill"));
      int inset = StudioTheme.px("space-12");
      java.awt.Rectangle previous = null;
      for (int strip : new int[] {86, 121}) {
        var layer = new ExtensionOverlayLayer(() -> {}, ignored -> {});
        var drawing = new java.awt.Rectangle(0, 32, size.width, size.height - 32 - strip);
        var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
          g.setClip(new java.awt.Rectangle(size));
          layer.paintChrome(
              g,
              ExtensionOverlayLayer.besideRail(drawing, palette),
              ExtensionOverlayLayer.keyAvoids(new java.awt.Rectangle(shape), true),
              List.of(),
              new java.awt.Rectangle(),
              size,
              entries,
              true,
              false,
              ignored -> {});
        } finally {
          g.dispose();
        }
        var key = layer.paintedKeyBounds();
        assertNotNull(key, "the key shows over the view");
        assertEquals(drawing.x + drawing.width - inset, key.x + key.width, "right edge");
        assertEquals(drawing.y + drawing.height - inset, key.y + key.height, "above the strip");
        assertFalse(key.intersects(palette), "the key " + key + " covers the palette");
        if (previous != null) {
          assertEquals(previous.x, key.x, "the key keeps its corner");
          assertEquals(121 - 86, previous.y - key.y, "the key rises by what the strip grew");
        }
        previous = key;
      }
      assertNotNull(previous);
      assertTrue(previous.intersects(shape), "the lifted key reaches the area's bounds");
      assertEquals(shape, ExtensionOverlayLayer.keyAvoids(shape, false), "outside a drawing");
    });
  }

  private static void paintLegendFrame(java.awt.Graphics2D g, java.awt.Rectangle clip) {
    g.setClip(clip);
    g.setColor(StudioTheme.color("surface-canvas"));
    g.fill(clip);
  }

  private static int countPixels(BufferedImage image, int color) {
    int count = 0;
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) if (image.getRGB(x, y) == color) count++;
    return count;
  }

  @Test
  void lineWidthComesFromTheSuppliedSizeToken() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var baseline = paint(pane);
        var registration =
            pane.extensionOverlay(
                "wide line",
                () ->
                    overlay(
                        new Viewport.Line(point(-3, 0, 0), point(3, 0, 0), "accent", "space-8")));
        var image = paint(pane);
        assertEquals(StudioTheme.color("accent").getRGB(), image.getRGB(320, 243));
        assertEquals(baseline.getRGB(320, 246), image.getRGB(320, 246));
        registration.close();
        pane.extensionOverlay(
            "thin line",
            () ->
                overlay(
                    new Viewport.Line(
                        point(-3, 0, 0), point(3, 0, 0), "accent", "stroke-hairline")));
        assertEquals(baseline.getRGB(320, 243), paint(pane).getRGB(320, 243));
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void snapshotsFollowCameraAndOnlyPaintInsideTheSceneCenter() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var calls = new AtomicInteger();
        var baseline = paint(pane);
        var registration =
            pane.extensionOverlay(
                "wide",
                () -> {
                  calls.incrementAndGet();
                  return overlay(square(100));
                });
        var image = paint(pane);
        var center = ((BorderLayout) pane.getLayout()).getLayoutComponent(BorderLayout.CENTER);
        int changed = 0;
        for (int y = 0; y < image.getHeight(); y++) {
          for (int x = 0; x < image.getWidth(); x++) {
            if (image.getRGB(x, y) == baseline.getRGB(x, y)) continue;
            changed++;
            assertTrue(center.getBounds().contains(x, y), "Overlay must not cover controls");
          }
        }
        assertTrue(changed > 10_000);
        registration.close();
        var position = new AtomicReference<>(point(0, 0, 0));
        pane.extensionOverlay(
            "moving",
            () -> {
              var p = position.get();
              return overlay(
                  new Viewport.Line(
                      point(p.x() - 1, 0, 0),
                      point(p.x() + 1, 0, 0),
                      "accent",
                      "stroke-selection"));
            });
        assertEquals(StudioTheme.color("accent").getRGB(), paint(pane).getRGB(320, 240));
        position.set(point(5, 0, 0));
        pane.moveTo(pane.camera());
        assertEquals(baseline.getRGB(320, 240), paint(pane).getRGB(320, 240));
        pane.moveTo(new Camera(5, 0, 0, Math.PI, 0, 20));
        assertEquals(StudioTheme.color("accent").getRGB(), paint(pane).getRGB(320, 240));
        pane.setMode(ViewMode.PROFILE);
        int before = calls.get();
        var hiddenCalls = new AtomicInteger();
        pane.extensionOverlay(
            "hidden",
            () -> {
              hiddenCalls.incrementAndGet();
              return overlay(square(100));
            });
        paintNow(pane);
        assertEquals(0, hiddenCalls.get());
        assertEquals(before, calls.get());
        assertFalse(pane.isRendering());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void registrationRemovalAndPaneCloseStopCallbacksAndAllowIdReuse() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      var calls = new AtomicInteger();
      try {
        var baseline = paint(pane);
        var first =
            pane.extensionOverlay(
                "owned",
                () -> {
                  calls.incrementAndGet();
                  return overlay(line());
                });
        assertThrows(
            IllegalArgumentException.class,
            () -> pane.extensionOverlay("owned", () -> overlay(square(3))));
        assertTrue(differences(baseline, paint(pane)) > 0);
        assertEquals(1, calls.get());
        first.close();
        first.close();
        assertEquals(0, differences(baseline, paint(pane)));
        assertEquals(1, calls.get());
        pane.extensionOverlay(
            "owned",
            () -> {
              calls.incrementAndGet();
              return overlay(line());
            });
        first.close();
        assertTrue(differences(baseline, paint(pane)) > 0);
        assertEquals(2, calls.get());
        pane.close();
        pane.close();
        paint(pane);
        assertEquals(2, calls.get());
        assertThrows(
            IllegalStateException.class,
            () -> pane.extensionOverlay("late", () -> overlay(line())));
      } finally {
        pane.close();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void failingSuppliersAndInvalidRenderingReportAndCanRetry(Theme theme) throws Exception {
    var screenshot = new AtomicReference<BufferedImage>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var pane = pane();
      try {
        var calls = new AtomicInteger();
        pane.extensionOverlay(
            "broken supplier",
            () -> {
              if (calls.incrementAndGet() > 1) return overlay(line());
              throw new IllegalStateException("Supplier refused");
            });
        var good = pane.extensionOverlay("good", () -> overlay(line()));
        assertEquals(StudioTheme.color("accent").getRGB(), paint(pane).getRGB(320, 240));
        assertNull(pane.overlayRetryUnavailable());
        good.close();
        layout(pane);
        screenshot.set(paint(pane));
        pane.extensionOverlay("good", () -> overlay(line()));
        assertEquals(1, calls.get(), "painting does not invoke a quarantined supplier");
        pane.retryOverlay();
        paint(pane);
        assertEquals(2, calls.get(), "Retry invokes the failed supplier again");

        var invalid =
            List.<Viewport.Primitive>of(
                new Viewport.Line(
                    point(Double.NaN, 0, 0), point(1, 0, 0), "accent", "stroke-selection"),
                new Viewport.Line(point(0, 0, 0), point(1, 0, 0), "accent", "unknown-size"),
                new Viewport.Shape(
                    List.of(point(0, 0, 0), point(1, 0, 0), point(0, 1, Double.POSITIVE_INFINITY)),
                    "accent"),
                new Viewport.Shape(
                    List.of(point(0, 0, 0), point(1, 0, 0), point(1, 1, 0), point(0, 1, 1)),
                    "accent"),
                new Viewport.Shape(
                    List.of(point(0, 0, 0), point(1, 0, 0), point(2, 0, 0)), "accent"),
                new Viewport.Shape(List.of(point(0, 0, 0), point(1, 0, 0)), "accent"),
                new Viewport.ShadedColumn(point(2, 0, 0), point(1, 1, 1), "accent"),
                new Viewport.Shape(square(3).vertices(), "unknown-color"));
        for (int i = 0; i < invalid.size(); i++) {
          var primitive = invalid.get(i);
          var registration = pane.extensionOverlay("invalid " + i, () -> overlay(primitive));
          assertEquals(StudioTheme.color("accent").getRGB(), paint(pane).getRGB(320, 240));
          paint(pane); // Publication of a paint failure happens after the frame.
          assertNull(pane.overlayRetryUnavailable());
          registration.close();
        }
        var nullSnapshot = pane.extensionOverlay("null snapshot", () -> null);
        paint(pane);
        assertNull(pane.overlayRetryUnavailable());
        nullSnapshot.close();
      } finally {
        pane.close();
      }
    });
    View3dPaneTest.write(screenshot.get(), "preview-extension-overlay-retry-" + theme.id());
  }

  @Test
  void removingOneFailedOverlayExposesTheNextAndRetryClearsTheNotice() throws Exception {
    var broken = new java.util.concurrent.atomic.AtomicBoolean();
    var first = new AtomicReference<Registration>();
    var layer = new AtomicReference<ExtensionOverlayLayer>();
    var notice = new AtomicReference<String>();
    var retry = new AtomicReference<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      var overlays =
          new ExtensionOverlayLayer(
              () -> {},
              (message, action) -> {
                notice.set(message);
                retry.set(action);
              });
      layer.set(overlays);
      first.set(overlays.register("raw-one", () -> withCaption("First Overlay", broken.get())));
      overlays.register("raw-two", () -> withCaption("Second Overlay", broken.get()));
    });
    SwingUtilities.invokeAndWait(() -> {
      broken.set(true);
      layer.get().invalidate();
    });
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(notice.get().endsWith("First Overlay"));
      first.get().close();
      assertTrue(notice.get().endsWith("Second Overlay"));
      broken.set(false);
      retry.get().run();
      assertNull(notice.get());
      assertNull(retry.get());
      layer.get().close();
    });
  }

  private static Viewport.Overlay withCaption(String caption, boolean broken) {
    if (broken) throw new IllegalStateException("Overlay unavailable");
    return new Viewport.Overlay(List.of(line()), List.of(), caption);
  }

  @Test
  void callbackCanRemoveItselfAndAnotherOverlayBeforeTheyRender() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var baseline = paint(pane);
        var self = new AtomicReference<Registration>();
        var other = new AtomicReference<Registration>();
        var calls = new AtomicInteger();
        self.set(
            pane.extensionOverlay(
                "self",
                () -> {
                  self.get().close();
                  other.get().close();
                  return overlay(square(3));
                }));
        other.set(
            pane.extensionOverlay(
                "other",
                () -> {
                  calls.incrementAndGet();
                  return overlay(line());
                }));
        assertEquals(0, differences(baseline, paint(pane)));
        assertEquals(0, calls.get());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void overlayRegistrationAndEarlyRemovalRequireEdt() throws Exception {
    var pane = new AtomicReference<View3dPane>();
    var registration = new AtomicReference<Registration>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane.set(pane());
      registration.set(pane.get().extensionOverlay("owned", () -> overlay(line())));
    });
    try {
      assertThrows(
          IllegalStateException.class,
          () -> pane.get().extensionOverlay("off thread", () -> overlay(line())));
      assertThrows(IllegalStateException.class, () -> registration.get().close());
    } finally {
      SwingUtilities.invokeAndWait(() -> pane.get().close());
    }
  }

  @Test
  void geometryBehindTheCameraDoesNotWrapOntoTheView() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = pane();
      try {
        var baseline = paint(pane);
        pane.extensionOverlay(
            "behind",
            () ->
                new Viewport.Overlay(
                    List.of(
                        new Viewport.Line(
                            point(-3, 0, 40), point(3, 0, 40), "accent", "stroke-selection"),
                        new Viewport.Shape(
                            List.of(
                                point(-3, -3, 40),
                                point(3, -3, 40),
                                point(3, 3, 40),
                                point(-3, 3, 40)),
                            "accent"),
                        new Viewport.ShadedColumn(point(-2, -2, 30), point(2, 2, 40), "accent"))));
        assertEquals(0, differences(baseline, paint(pane)));
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void slowSupplierKeepsItsLastSnapshotAndDoesNotBlockTheEdtAgainUntilEnabled() throws Exception {
    var clock = new AtomicLong();
    var calls = new AtomicInteger();
    var turnedOn = new AtomicReference<Runnable>();
    var notice = new AtomicReference<String>();
    var layer = new AtomicReference<ExtensionOverlayLayer>();
    var blocked = new CountDownLatch(1);
    var unblock = new CountDownLatch(1);
    var heartbeat = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      var overlays =
          new ExtensionOverlayLayer(
              () -> {},
              (text, action) -> {
                notice.set(text);
                turnedOn.set(action);
              },
              clock::get,
              1);
      layer.set(overlays);
      overlays.register(
          "Earthworks",
          () -> {
            if (calls.incrementAndGet() == 2) {
              blocked.countDown();
              try {
                if (!unblock.await(5, TimeUnit.SECONDS))
                  throw new AssertionError("Supplier not released");
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
              }
              clock.incrementAndGet();
              return new Viewport.Overlay(List.of());
            }
            return new Viewport.Overlay(
                List.of(new Viewport.ShadedColumn(point(0, 0, 0), point(2, 2, 2), "accent")),
                List.of(),
                "Earthworks Survey");
          });
    });
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(
          layer
              .get()
              .hasSliceContent(org.assemblyengine.studio.schematic.SchematicView.Mode.PLAN, 0));
      assertEquals(1, calls.get(), "slice availability does not call the supplier");
      layer.get().invalidate();
    });
    try {
      assertTrue(blocked.await(2, TimeUnit.SECONDS));
      SwingUtilities.invokeLater(heartbeat::countDown);
      assertEquals(1, heartbeat.getCount(), "the first blocking extension call still owns the EDT");
    } finally {
      unblock.countDown();
    }
    assertTrue(heartbeat.await(2, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("The extension overlay stopped responding: Earthworks Survey", notice.get());
      assertTrue(
          layer
              .get()
              .hasSliceContent(org.assemblyengine.studio.schematic.SchematicView.Mode.PLAN, 0));
      layer.get().invalidate();
      layer.get().invalidate();
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(2, calls.get(), "further invalidations cannot run the quarantined supplier");
      turnedOn.get().run();
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(3, calls.get());
      layer.get().close();
    });
  }

  private static View3dPane pane() {
    var pane = new View3dPane(new TestScene(), text -> {}, new Camera(0, 0, 0, Math.PI, 0, 20));
    pane.setSize(640, 480);
    layout(pane);
    return pane;
  }

  private static void layout(Container container) {
    container.doLayout();
    for (var child : container.getComponents()) {
      if (child instanceof Container nested) layout(nested);
    }
  }

  private static BufferedImage paint(JPanel pane) {
    // Snapshot publication is a separate event, not part of the paint under test.
    var boundary = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
    SwingUtilities.invokeLater(boundary::exit);
    boundary.enter();
    return paintNow(pane);
  }

  private static BufferedImage paintNow(JPanel pane) {
    var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      pane.paint(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static int differences(BufferedImage before, BufferedImage after) {
    int count = 0;
    for (int y = 0; y < before.getHeight(); y++) {
      for (int x = 0; x < before.getWidth(); x++) {
        if (before.getRGB(x, y) != after.getRGB(x, y)) count++;
      }
    }
    return count;
  }

  private static Workspace.Point point(double x, double y, double z) {
    return new Workspace.Point(x, y, z);
  }

  private static Viewport.Line line() {
    return new Viewport.Line(point(-3, 0, 0), point(3, 0, 0), "accent", "stroke-selection");
  }

  private static Viewport.Shape square(double radius) {
    return new Viewport.Shape(
        List.of(
            point(-radius, -radius, 0),
            point(radius, -radius, 0),
            point(radius, radius, 0),
            point(-radius, radius, 0)),
        "accent");
  }

  private static int columnPixel(int background) {
    var pixel = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
    var graphics = pixel.createGraphics();
    try {
      graphics.setColor(new Color(background));
      graphics.fillRect(0, 0, 1, 1);
      graphics.setColor(StudioTheme.color("accent"));
      graphics.setComposite(
          AlphaComposite.SrcOver.derive(StudioTheme.color("dock-overlay").getAlpha() / 255f));
      // An interior ray crosses the front and back surfaces of the translucent column.
      graphics.fillRect(0, 0, 1, 1);
      graphics.fillRect(0, 0, 1, 1);
    } finally {
      graphics.dispose();
    }
    return pixel.getRGB(0, 0);
  }

  private static Viewport.Overlay overlay(Viewport.Primitive primitive) {
    return new Viewport.Overlay(List.of(primitive));
  }
}
