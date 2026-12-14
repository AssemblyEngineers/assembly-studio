package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// A sheet sits over the window that owns it and stays inside it: when its content grows taller
/// than the window its body scrolls, when the window moves or resizes it follows, and when only its
/// content changes a sheet the builder moved stays where they put it.
class SheetPlacementTest {
  private static final Rectangle SCREEN = new Rectangle(0, 25, 1440, 875);

  @Test
  void aSheetIsCentredOverTheContentOfItsWindow() {
    var owner = new Rectangle(100, 128, 1000, 700);
    var placed = centred(owner, new Dimension(640, 300));
    assertEquals(new Rectangle(280, 328, 640, 300), placed);
  }

  @Test
  void aSheetTallerThanItsWindowIsCutToTheWindow() {
    var owner = new Rectangle(100, 128, 1000, 500);
    var placed = centred(owner, new Dimension(640, 1400));
    assertEquals(owner.y, placed.y);
    assertEquals(owner.height, placed.height);
    assertTrue(owner.contains(placed), placed + " inside " + owner);
  }

  @Test
  void aSheetOverAWindowPartlyOffTheScreenStaysOnTheScreen() {
    var owner = new Rectangle(700, 500, 1000, 800);
    var placed = centred(owner, new Dimension(640, 600));
    assertTrue(SCREEN.contains(placed), placed + " on " + SCREEN);
    assertTrue(owner.contains(placed), placed + " inside " + owner);
  }

  @Test
  void onlyAWindowShorterThanTheSheetsLeastHeightLetsItOverhang() {
    var owner = new Rectangle(100, 800, 1000, 120);
    var placed = centred(owner, new Dimension(640, 600));
    assertEquals(240, placed.height);
    assertTrue(SCREEN.contains(placed), placed + " on " + SCREEN);
  }

  @Test
  void aSheetWiderThanItsWindowOverhangsBothSidesEvenly() {
    var owner = new Rectangle(400, 128, 500, 600);
    var placed = centred(owner, new Dimension(640, 300));
    assertEquals(owner.getCenterX(), placed.getCenterX(), 0.5);
    // Near the screen's edge the screen wins.
    var edge = centred(new Rectangle(0, 128, 500, 600), new Dimension(640, 300));
    assertEquals(SCREEN.x, edge.x);
  }

  @Test
  void aSheetTheBuilderMovedStaysWhereTheyPutItWhenItsContentChanges() {
    var owner = new Rectangle(100, 128, 1000, 700);
    var moved = new Point(150, 200);
    var kept = DialogScaffold.sheetBounds(owner, SCREEN, new Dimension(640, 350), 240, moved);
    assertEquals(new Rectangle(150, 200, 640, 350), kept);
    // Grown past the window's bottom, it moves up only as far as it must.
    var grown = DialogScaffold.sheetBounds(owner, SCREEN, new Dimension(640, 680), 240, moved);
    assertEquals(new Rectangle(150, 148, 640, 680), grown);
  }

  private static Rectangle centred(Rectangle owner, Dimension size) {
    return DialogScaffold.sheetBounds(owner, SCREEN, size, 240, null);
  }

  /// With a real window: a sheet whose details grow far past the bottom of its window is placed
  /// again, inside the window and the screen, and scrolls its body instead. Moved by the builder,
  /// it stays put while its content changes, and it follows its window when that moves or resizes.
  @Test
  void aSheetStaysInsideItsWindowWhenItsContentGrows() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    var frame = new AtomicReference<JFrame>();
    var sheet = new AtomicReference<JDialog>();
    var scaffold = new AtomicReference<DialogScaffold>();
    var details = new JPanel();
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var owner = new JFrame("Owner");
        owner.setBounds(120, 120, 900, 560);
        owner.setVisible(true);
        frame.set(owner);
        details.setPreferredSize(new Dimension(400, 120));
        var content = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
        content.heading("Choose a dimension");
        content.body(details);
        content.primary("Next");
        scaffold.set(content);
        sheet.set(content.show(owner, "New site from a server"));
      });
      waitFor(() -> sheet.get().isShowing(), "The sheet never showed.");
      SwingUtilities.invokeAndWait(() -> assertPlaced(frame.get(), sheet.get(), true));

      grow(details, scaffold.get(), 2400);
      SwingUtilities.invokeAndWait(() -> {
        var window = sheet.get();
        assertPlaced(frame.get(), window, false);
        assertTrue(window.getHeight() < 2400, "the sheet did not grow with its details");
        var host = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, details);
        assertTrue(
            host.getViewport().getHeight() < details.getHeight(),
            "the body scrolls: " + host.getViewport().getHeight());
      });

      // The builder drags a short sheet aside; a change of its content leaves it there.
      grow(details, scaffold.get(), 120);
      var dragged = new AtomicReference<Point>();
      SwingUtilities.invokeAndWait(() -> {
        var window = sheet.get();
        dragged.set(new Point(window.getX() - 40, window.getY() + 30));
        window.setLocation(dragged.get());
      });
      waitFor(() -> sheet.get().getLocation().equals(dragged.get()), "The sheet never moved.");
      grow(details, scaffold.get(), 160);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(dragged.get(), sheet.get().getLocation(), "the refit kept the drag");
        assertPlaced(frame.get(), sheet.get(), false);
      });

      // The window shrinks and moves: the sheet follows it and stays inside.
      grow(details, scaffold.get(), 2400);
      SwingUtilities.invokeAndWait(() -> frame.get().setBounds(260, 180, 760, 420));
      waitFor(
          () -> frame.get().getBounds().equals(new Rectangle(260, 180, 760, 420)),
          "The window never moved.");
      waitFor(() -> placed(frame.get(), sheet.get(), true), "The sheet did not follow.");
      SwingUtilities.invokeAndWait(() -> assertPlaced(frame.get(), sheet.get(), true));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        if (sheet.get() != null) sheet.get().dispose();
        if (frame.get() != null) frame.get().dispose();
      });
    }
  }

  /// Journey 12: on macOS a sheet's window is made without its title, and window lists named the
  /// Apply plan and Fetch world sheets "". The title is sent to the window again once it is open.
  @Test
  void aSheetSendsItsTitleToTheWindowOnceItIsOpen() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    org.junit.jupiter.api.Assumptions.assumeTrue(
        com.formdev.flatlaf.util.SystemInfo.isMacOS, "only macOS makes a sheet without its title");
    var frame = new AtomicReference<JFrame>();
    var sheet = new AtomicReference<JDialog>();
    var titles = new java.util.concurrent.CopyOnWriteArrayList<String>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var owner = new JFrame("Owner");
        owner.setBounds(120, 120, 900, 560);
        owner.setVisible(true);
        frame.set(owner);
        var content =
            new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
        content.heading("Choose the plan to apply.");
        content.primary("Next");
        var window = content.show(owner, "Apply plan");
        window.addPropertyChangeListener(
            "title", event -> titles.add((String) event.getNewValue()));
        sheet.set(window);
      });
      waitFor(() -> titles.size() == 2, "The title was not sent again: " + titles);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(java.util.List.of("", "Apply plan"), titles);
        assertEquals("Apply plan", sheet.get().getTitle());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        if (sheet.get() != null) sheet.get().dispose();
        if (frame.get() != null) frame.get().dispose();
      });
    }
  }

  private static void grow(JPanel details, DialogScaffold scaffold, int height) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      details.setPreferredSize(new Dimension(400, height));
      details.revalidate();
      scaffold.fit();
    });
  }

  /// Whether the sheet lies inside its window and the screen, and, when `centred`, is centred
  /// across the window.
  private static boolean placed(JFrame owner, JDialog sheet, boolean centred) {
    var frame = owner.getBounds();
    var usable = DialogScaffold.usableBounds(owner.getGraphicsConfiguration());
    var bounds = sheet.getBounds();
    return frame.intersection(usable).contains(bounds)
        && (!centred || Math.abs(frame.getCenterX() - bounds.getCenterX()) <= 1.0);
  }

  private static void assertPlaced(JFrame owner, JDialog sheet, boolean centred) {
    assertTrue(
        placed(owner, sheet, centred),
        sheet.getBounds() + " inside " + owner.getBounds() + (centred ? ", centred" : ""));
  }

  private static void waitFor(BooleanSupplier condition, String failure) throws Exception {
    long deadline = System.nanoTime() + 5_000_000_000L;
    while (true) {
      var holds = new boolean[1];
      SwingUtilities.invokeAndWait(() -> holds[0] = condition.getAsBoolean());
      if (holds[0]) return;
      if (System.nanoTime() > deadline) throw new AssertionError(failure);
      Thread.sleep(10);
    }
  }
}
