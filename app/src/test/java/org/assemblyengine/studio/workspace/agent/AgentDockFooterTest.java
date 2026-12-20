package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.RepaintManager;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.agent.AgentProtocol;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// The dock's footer puts the chips between Attach and Send when they fit there, and on a line of
/// their own when they don't. These tests lay the footer out as a column above it would: the column
/// asks the footer's height, gives it a width and that height, then the footer lays itself out.
class AgentDockFooterTest {
  private static final int GAP = 6;

  private AgentOptions options;
  private AgentOptionChips chips;
  private JButton attach;
  private JButton send;
  private JPanel footer;
  private Asked asked;

  @BeforeEach
  void footer() throws Exception {
    var offered = AgentProtocol.configOptions(omp());
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      options = new AgentOptions(() -> null, () -> {}, line -> {});
      options.replace(offered);
      chips = new AgentOptionChips(options);
      attach = new JButton("Attach");
      send = new JButton("Send");
      footer = new JPanel(new AgentDockFooter(attach, chips, send, GAP));
      footer.add(attach);
      footer.add(chips);
      footer.add(send);
      // A footer with no parent never asks for a layout, so it gets one, as in the pane.
      new JPanel(null).add(footer);
      asked = new Asked(RepaintManager.currentManager(footer));
      RepaintManager.setCurrentManager(asked);
    });
  }

  @AfterEach
  void restore() throws Exception {
    SwingUtilities.invokeAndWait(() -> RepaintManager.setCurrentManager(asked.before));
  }

  @Test
  void theChipsShareTheRowWhenTheyFitAndTakeTheirOwnLineWhenTheyDoNot() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      int fits = fits();
      pass(fits);
      assertTrue(oneRow(), "the chips fit beside Attach and Send at " + fits);
      assertEquals(rowHeight(), footer.getHeight());
      pass(fits - 1);
      assertFalse(oneRow(), "the chips no longer fit at " + (fits - 1));
      assertEquals(0, chips.getY());
      assertEquals(chips.getHeight() + GAP + rowHeight(), footer.getHeight());
      pass(fits);
      assertTrue(oneRow(), "the chips come back to the row when it is wide enough again");
    });
  }

  /// The column asks the footer's height before it gives the footer a new width. When that width
  /// moves the chips off the row, the height it asked for is too short, so the footer asks for
  /// another pass, and only one.
  @Test
  void aWidthThatMovesTheChipsOffTheRowAsksForOneMorePass() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      pass(fits());
      int tall = footer.getPreferredSize().height;
      footer.setBounds(0, 0, fits() - 1, tall);
      asked.clear();
      footer.doLayout();
    });
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(asked.by(footer), "the footer asked for another pass");
      asked.clear();
      pass(fits() - 1);
      assertFalse(oneRow());
      assertEquals(chips.getHeight() + GAP + rowHeight(), footer.getHeight());
    });
    SwingUtilities.invokeAndWait(
        () -> assertFalse(asked.by(footer), "a pass that gave the footer its height is the last"));
  }

  /// A model name too long for the row moves the chips off it, with no change of width.
  @Test
  void chipsThatGrowPastTheRowAskForALayoutAndTakeTheirOwnLine() throws Exception {
    var longer = AgentProtocol.configOptions(withLongModelName());
    SwingUtilities.invokeAndWait(() -> {
      pass(fits());
      assertTrue(oneRow());
      asked.clear();
      options.replace(longer);
      chips.refresh();
      assertTrue(asked.within(chips), "the chips asked for a layout when they changed");
      pass(footer.getWidth());
      assertFalse(oneRow());
      assertEquals(chips.getHeight() + GAP + rowHeight(), footer.getHeight());
    });
  }

  /// The narrowest footer the chips fit in beside Attach and Send.
  private int fits() {
    var line = chips.preferredSizeAt(Integer.MAX_VALUE);
    return attach.getPreferredSize().width + GAP + line.width + GAP + send.getPreferredSize().width;
  }

  private int rowHeight() {
    return Math.max(attach.getPreferredSize().height, send.getPreferredSize().height);
  }

  /// One layout pass by the column above the footer, at a width it already knew.
  private void pass(int width) {
    footer.setBounds(0, 0, width, footer.getHeight());
    footer.setBounds(0, 0, width, footer.getPreferredSize().height);
    footer.doLayout();
  }

  /// Whether the chips sit between Attach and Send, on their row.
  private boolean oneRow() {
    boolean below = chips.getY() + chips.getHeight() <= Math.min(attach.getY(), send.getY());
    if (below) return false;
    assertTrue(attach.getX() + attach.getWidth() <= chips.getX());
    assertTrue(chips.getX() + chips.getWidth() <= send.getX());
    return true;
  }

  private static Object omp() throws Exception {
    try (InputStream input =
        AgentDockFooterTest.class.getResourceAsStream(
            "/org/assemblyengine/studio/agent/omp-config-options.json")) {
      return Json.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> withLongModelName() throws Exception {
    var all = new ArrayList<Map<String, Object>>();
    for (var option : (List<Map<String, Object>>) omp()) {
      var copy = new HashMap<>(option);
      if ("model".equals(copy.get("id"))) {
        copy.put("currentValue", "long");
        copy.put(
            "options",
            List.of(Map.of("value", "long", "name", "A model with a very long name indeed")));
      }
      all.add(copy);
    }
    return all;
  }

  /// Records what asks Swing for a layout. A footer off screen is never laid out by Swing, so the
  /// tests lay it out and check that it asked for each pass it needs.
  private static final class Asked extends RepaintManager {
    private final RepaintManager before;
    private final List<JComponent> components = new ArrayList<>();

    Asked(RepaintManager before) {
      this.before = before;
    }

    @Override
    public synchronized void addInvalidComponent(JComponent component) {
      components.add(component);
      before.addInvalidComponent(component);
    }

    synchronized void clear() {
      components.clear();
    }

    synchronized boolean by(JComponent component) {
      return components.contains(component);
    }

    /// Whether `container`, or something in it, asked.
    synchronized boolean within(JComponent container) {
      return components.stream()
          .anyMatch(component -> SwingUtilities.isDescendingFrom(component, container));
    }
  }
}
