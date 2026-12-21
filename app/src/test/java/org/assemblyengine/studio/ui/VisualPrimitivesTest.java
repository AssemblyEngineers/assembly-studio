package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class VisualPrimitivesTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void sharedControlsReadTheirDensityAndTypeFromTokens(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      assertEquals(
          StudioTheme.font("ui-body").getSize(), UIManager.getFont("defaultFont").getSize());
      assertEquals(StudioTheme.px("radius-md") * 2, UIManager.getInt("Button.arc"));
      assertEquals(StudioTheme.px("control-height"), UIManager.getInt("Button.minimumHeight"));
      assertEquals(StudioTheme.px("row-height"), UIManager.getInt("Tree.rowHeight"));
      assertEquals(StudioTheme.px("header-height"), UIManager.getInt("TabbedPane.tabHeight"));
      assertEquals(StudioTheme.font("ui-heading"), Ui.heading("Heading").getFont());
      assertEquals(StudioTheme.font("ui-small"), Ui.small("Detail", "text-secondary").getFont());
      assertTrue(
          Buttons.primary("Continue").getPreferredSize().height
              >= StudioTheme.px("control-height"));
      var header = Ui.toolHeader("Site");
      assertEquals(StudioTheme.px("header-height"), header.getPreferredSize().height);
      assertEquals(0, header.getBorder().getBorderInsets(header).bottom);
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void splittersLeaveTheGapBetweenCardsClearAtRest(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var split = new Splitter(JSplitPane.HORIZONTAL_SPLIT, new JPanel(), new JPanel(), 0.5);
      assertEquals(StudioTheme.px("pane-gap"), split.getDividerSize());
      var row = paintDividerRow(split);
      for (int x = 0; x < row.length; x++) {
        assertEquals(0xff000000, row[x], "nothing drawn at " + x);
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void regionSplittersDrawTheirHairlineAtRest(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var split = Splitter.region(JSplitPane.HORIZONTAL_SPLIT, new JPanel(), new JPanel(), 0.5);
      assertEquals(StudioTheme.px("pane-line"), split.getDividerSize());
      assertEquals(split.getDividerSize(), split.rest());
      var row = paintDividerRow(split);
      for (int x = 0; x < row.length; x++) {
        assertEquals(StudioTheme.color("border-subtle").getRGB(), row[x], "line at " + x);
      }
    });
  }

  /// Paints the divider alone at its resting size, over black, and returns its middle row.
  private static int[] paintDividerRow(Splitter split) {
    var divider = ((BasicSplitPaneUI) split.getUI()).getDivider();
    divider.setSize(split.getDividerSize(), StudioTheme.px("header-height"));
    var image =
        new BufferedImage(divider.getWidth(), divider.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      divider.paint(graphics);
    } finally {
      graphics.dispose();
    }
    var row = new int[image.getWidth()];
    for (int x = 0; x < row.length; x++) row[x] = image.getRGB(x, image.getHeight() / 2);
    return row;
  }

  @Test
  void aCompletedCountDisappearsWhenItsTotalIsUnknown() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var progress = Progress.bar("Loading world");

      progress.setCount(7, OptionalLong.of(16), "tiles");
      assertTrue(hasCount(progress, "7 of 16 tiles"));

      progress.setCount(8, OptionalLong.empty(), "tiles");
      assertFalse(hasCount(progress, "7 of 16 tiles"));
      assertTrue(
          Arrays.stream(progress.getComponents())
              .noneMatch(component -> component instanceof JLabel && component.isVisible()));
      assertNull(progress.getComponent(0).getAccessibleContext().getAccessibleDescription());
    });
  }

  @Test
  void escapeDismissesThePopoverAndRequestsFocusOnItsAnchor() throws Exception {
    var state = new AtomicReference<>("open");
    SwingUtilities.invokeAndWait(() -> {
      var anchor =
          new JButton() {
            @Override
            public boolean isDisplayable() {
              return true;
            }

            @Override
            public boolean isShowing() {
              return true;
            }

            @Override
            public boolean requestFocusInWindow() {
              assertEquals("closed", state.get());
              state.set("anchor focused");
              return true;
            }
          };
      var escape = Popover.dismissOnEscape(anchor, null, () -> state.set("closed"));
      var focused = new JPanel();
      assertFalse(
          escape.dispatchKeyEvent(
              new KeyEvent(focused, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_TAB, '\t')));
      assertEquals("open", state.get());
      assertTrue(
          escape.dispatchKeyEvent(
              new KeyEvent(focused, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, '\u001b')));
    });
    SwingUtilities.invokeAndWait(() -> assertEquals("anchor focused", state.get()));
  }

  @Test
  void outsidePressDismissesPopover() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var anchor = new JPanel();
      var outside = new JPanel();
      var closed = new AtomicReference<>(false);
      var press =
          new java.awt.event.MouseEvent(
              outside, java.awt.event.MouseEvent.MOUSE_PRESSED, 0, 0, 0, 0, 1, false);
      assertTrue(
          Popover.dismissOnOutsidePress(press, null, anchor, () -> {}, () -> closed.set(true)));
      assertTrue(closed.get());
    });
  }

  @Test
  void windowFocusLossDismissesPopover() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var closed = new AtomicReference<>(false);
      Popover.dismissOnFocusLoss(() -> closed.set(true)).windowLostFocus(null);
      assertTrue(closed.get());
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void progressBadgesPopoversAndBannersInEveryTheme(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      int inset = StudioTheme.px("space-12");
      int gap = StudioTheme.px("space-8");
      int hairline = StudioTheme.px("stroke-hairline");
      // Two rows, so every state word fits the wide dialog width the specimen is painted at.
      var states = Arrays.stream(Chip.State.values()).map(Chip::new).toArray(Chip[]::new);
      int half = (states.length + 1) / 2;
      var badges =
          Ui.column(
              gap,
              Ui.row(gap, Arrays.copyOfRange(states, 0, half)),
              Ui.row(gap, Arrays.copyOfRange(states, half, states.length)));
      var counts = Progress.bar("Loading world");
      counts.setCount(7, OptionalLong.of(16), "tiles");
      var checking = new JPanel(new BorderLayout(gap, 0));
      checking.setOpaque(false);
      checking.add(Progress.bar("Checking design"), BorderLayout.CENTER);
      checking.add(Ui.small("Checking", "text-primary"), BorderLayout.LINE_END);
      var spinner = Progress.spinner("Saving");
      var strip = Progress.strip("Rendering");
      var progress =
          Ui.column(
              gap,
              counts,
              checking,
              Ui.row(gap, spinner, Ui.small("Saving", "text-primary"), strip));
      progress.setBorder(Ui.line(hairline, 0, 0, 0));
      var vocabulary = Ui.column(gap, Ui.title("Status vocabulary"), badges, progress);
      StudioTheme.bg(vocabulary, "surface-panel");
      vocabulary.setBorder(Ui.pad(inset, inset, inset, inset));

      var rendering = Progress.bar("Rendering views");
      rendering.setCount(1, OptionalLong.of(2), "views");
      var heading = Ui.column(0, Ui.title("1 task running"));
      heading.setBorder(Ui.pad(inset, inset, inset, inset));
      var task = Ui.column(StudioTheme.px("space-4"), Ui.title("Rendering views"), rendering);
      task.setBorder(
          javax.swing.BorderFactory.createCompoundBorder(
              Ui.line(hairline, 0, 0, 0), Ui.pad(inset, inset, inset, inset)));
      var popover = new Popover("tasks-popover-width", Ui.column(0, heading, task));
      var floating = new JPanel(new BorderLayout());
      floating.setOpaque(false);
      floating.add(popover, BorderLayout.LINE_START);

      var error =
          new Banner(
              Banner.Kind.ERROR,
              "Render failed.",
              "Open the findings for details.",
              null,
              null,
              Buttons.secondary("Show findings"));
      var warning =
          new Banner(
              Banner.Kind.WARN,
              "Out of date.",
              "The design changed after this plan.",
              null,
              null,
              Buttons.secondary("Create plan…"));
      var info =
          new Banner(
              Banner.Kind.INFO,
              "Review open.",
              "Decide every file before creating a plan.",
              null,
              null,
              Buttons.secondary("Show review"));

      var frame = Ui.column(inset, vocabulary, floating, Ui.column(gap, error, warning, info));
      StudioTheme.bg(frame, "surface-base");
      frame.setBorder(Ui.pad(inset, inset, inset, inset));
      Layouts.settle(frame, StudioTheme.px("dialog-width-wide"));
      assertEquals(
          StudioTheme.px("progress-height"), counts.getComponent(0).getPreferredSize().height);
      assertEquals(StudioTheme.px("progress-compact-height"), strip.getPreferredSize().height);
      assertEquals(StudioTheme.px("icon-sm"), spinner.getHeight());
      Layouts.paint(frame, "ui-primitives-" + theme.id());
    });
  }

  private static boolean hasCount(Progress progress, String text) {
    return Arrays.stream(progress.getComponents())
        .anyMatch(component ->
            component instanceof JLabel label && label.isVisible() && text.equals(label.getText()));
  }
}
