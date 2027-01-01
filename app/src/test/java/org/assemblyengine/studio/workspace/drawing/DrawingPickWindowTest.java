package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The button for picking in a real window, wide and narrow, for a tool that also takes points.
class DrawingPickWindowTest {
  private static final List<Integer> WIDTHS = List.of(320, 420, 1000);

  private enum State {
    /// A new element, which has the compact strip.
    NEW,
    /// An existing one, which has the full prompt.
    EXISTING,
    /// The same while stations are being pointed at.
    STATIONS
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theButtonIsWholeAtEveryWidth(Theme theme) throws Exception {
    for (int width : WIDTHS) {
      for (var state : State.values()) {
        try (var bench = opened(state, theme)) {
          var frame = shown(bench, width);
          try {
            var name =
                "drawing-pick-" + state.name().toLowerCase() + "-" + width + "-" + theme.id();
            write(frame, name);
            bench.edt(() -> assertWhole(bench, name));
          } finally {
            bench.edt(frame::dispose);
          }
        }
      }
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void spaceOnTheFocusedButtonStartsPicking(Theme theme) throws Exception {
    try (var bench = opened(State.NEW, theme)) {
      var frame = shown(bench, 420);
      try {
        var button = onEdt(() -> pickButton(bench));
        await(frame::isFocused, "the window to take focus");
        bench.edt(button::requestFocusInWindow);
        await(() -> focusOwner() == button, "the button to take focus");
        write(frame, "drawing-pick-focused-420-" + theme.id());
        bench.press(button, KeyEvent.VK_SPACE, 0);
        bench.edt(() -> release(button, KeyEvent.VK_SPACE));
        await(
            () -> "Preview selection".equals(bench.finish().getText()), "picking to have started");
        bench.edt(frame::validate);
        write(frame, "drawing-pick-started-420-" + theme.id());
      } finally {
        bench.edt(frame::dispose);
      }
    }
  }

  private static StationBench opened(State state, Theme theme) throws Exception {
    var bench = new StationBench(ViewMode.PLAN, new ToolPanelHarness.CatalogLanguage(), theme);
    var tool = state == State.STATIONS ? tool("span") : tool();
    if (state == State.NEW) {
      bench.worker.offer(tool);
      bench.edt(
          () -> bench.ui.panel.session().scratch(tool, "ends.ae", "test_carry", "carry_1", null));
    } else {
      bench.worker.lineAtBegin = state == State.STATIONS;
      bench.begin(tool);
      if (state == State.STATIONS) bench.edt(() -> bench.ui.run("tools.stations"));
    }
    return bench;
  }

  private static ToolClient.ToolInfo tool(String... ranges) {
    return new ToolClient.ToolInfo(
        "fixture.test",
        "carry",
        List.of("test_carry"),
        List.of(),
        List.of(new ToolClient.PickSpec("piece", List.of("test_piece"), 0, 1)),
        Arrays.stream(ranges).map(ToolClient.RangeSpec::new).toList(),
        Optional.of(new ToolClient.Sequence(2, 16, false)));
  }

  // The button and its key are shown, at their full size and inside the prompt, and the keyboard
  // goes on from the button to Cancel.
  private static void assertWhole(StationBench bench, String name) {
    var button = pickButton(bench);
    var prompt = (DrawingPrompt) SwingUtilities.getAncestorOfClass(DrawingPrompt.class, button);
    var key =
        StationBench.all(bench.ui.view, JLabel.class).stream()
            .filter(label -> "drawingPickKey".equals(label.getName()))
            .findFirst()
            .orElseThrow();
    for (Component part : List.of(button, key)) {
      assertTrue(part.isShowing(), name);
      assertEquals(part.getPreferredSize(), part.getSize(), name);
      var at = SwingUtilities.convertRectangle(part.getParent(), part.getBounds(), prompt);
      assertTrue(prompt.getVisibleRect().contains(at), name + ": " + at);
    }
    var cancel =
        StationBench.all(bench.ui.view, AbstractButton.class).stream()
            .filter(other -> "Cancel".equals(other.getText()) && other.isShowing())
            .findFirst()
            .orElseThrow();
    var root = button.getFocusCycleRootAncestor();
    var policy = root.getFocusTraversalPolicy();
    Component next = button;
    for (int step = 0; step < 3 && next != cancel; step++)
      next = policy.getComponentAfter(root, next);
    assertSame(cancel, next, name);
  }

  private static AbstractButton pickButton(StationBench bench) {
    return StationBench.all(bench.ui.view, AbstractButton.class).stream()
        .filter(button -> "drawingPick".equals(button.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static void release(Component on, int key) {
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .redispatchEvent(
            on,
            new KeyEvent(
                on,
                KeyEvent.KEY_RELEASED,
                System.currentTimeMillis(),
                0,
                key,
                KeyEvent.CHAR_UNDEFINED));
  }

  private static Component focusOwner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  private static void await(BooleanSupplier condition, String what) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!onEdt(condition::getAsBoolean)) {
      if (System.nanoTime() > deadline) throw new AssertionError("Timed out waiting for " + what);
      Thread.onSpinWait();
    }
  }

  private static JFrame shown(StationBench bench, int width) throws Exception {
    var frame = onEdt(JFrame::new);
    bench.edt(() -> {
      frame.setUndecorated(true);
      bench.ui.view.setPreferredSize(new Dimension(width, 420));
      frame.getContentPane().add(bench.ui.view, BorderLayout.CENTER);
      frame.pack();
      frame.setVisible(true);
      frame.toFront();
    });
    bench.edt(frame::validate);
    return frame;
  }

  private static void write(JFrame frame, String name) throws Exception {
    var image =
        onEdt(() -> {
          var content = frame.getContentPane();
          var painted =
              new BufferedImage(
                  content.getWidth(), content.getHeight(), BufferedImage.TYPE_INT_RGB);
          var graphics = painted.createGraphics();
          content.paint(graphics);
          graphics.dispose();
          return painted;
        });
    var folder = Path.of(System.getProperty("studio.screenshots"));
    Files.createDirectories(folder);
    ImageIO.write(image, "png", folder.resolve(name + ".png").toFile());
  }
}
