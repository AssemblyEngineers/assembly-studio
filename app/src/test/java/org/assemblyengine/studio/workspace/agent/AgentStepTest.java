package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The rail's rows put the icon, the chevron and the first line of their text on one center. This
/// is the regression test for rows of the thread whose chevron sat off the line of their words.
///
/// A scale of 2 doubles every size Studio scales (icons, gaps, controls) and, as a display at 200%
/// does, the text with it, so the first line of the text and the icon cell move together.
class AgentStepTest {
  private static final String SHORT = "Read 1 file";
  private static final String LONG =
      "Read 3 files · Ran 4 commands · Searched 2 times · Fetched 1 page · Deleted 1 file ·"
          + " Moved 2 files";

  @BeforeEach
  void install() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @AfterEach
  void unscale() throws Exception {
    SwingUtilities.invokeAndWait(() -> UIScale.setZoomFactor(1f));
  }

  private static void scale(float zoom) {
    UIScale.setZoomFactor(zoom);
  }

  /// A step as wide as a narrow pane, laid out until its wrapped text settles.
  private static void layout(JComponent step, int width) {
    step.setSize(width, 10);
    for (int pass = 0; pass < 6; pass++) {
      step.setSize(width, step.getPreferredSize().height);
      relayout(step);
    }
  }

  private static void relayout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) relayout(child);
  }

  private static double center(Component part, Container step) {
    var box = SwingUtilities.convertRectangle(part.getParent(), part.getBounds(), step);
    return box.y + box.height / 2.0;
  }

  /// The vertical center of the first line of `text`, which the view says where it draws.
  private static double firstLine(JTextComponent text, Container step) throws BadLocationException {
    var box = text.modelToView2D(0);
    var top = SwingUtilities.convertPoint(text, 0, (int) Math.floor(box.getY()), step);
    return top.y + box.getHeight() / 2.0;
  }

  private static Prose words(String text, float zoom) {
    var prose = Prose.small(text, "text-primary");
    if (zoom != 1f) prose.setFont(prose.getFont().deriveFont(Font.PLAIN, 12f * zoom));
    return prose;
  }

  private static AgentStep step(String text, float zoom, boolean chevron) {
    var step = new AgentStep();
    step.icon("tick", "text-secondary");
    var prose = words(text, zoom);
    step.content(prose);
    if (chevron)
      step.trailing(
          Buttons.quietToggle(Icons.get("chevron-right"), "Open", Buttons.Height.COMPACT));
    return step;
  }

  @ParameterizedTest
  @ValueSource(floats = {1f, 2f})
  void theIconAndTheFirstLineOfAOneLineAndAThreeLineStepShareACenter(float zoom) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      scale(zoom);
      for (var chevron : List.of(false, true)) {
        var one = step(SHORT, zoom, chevron);
        layout(one, Math.round(360 * zoom));
        var many = step(LONG, zoom, chevron);
        layout(many, Math.round(220 * zoom));
        var words = (Prose) many.content();
        try {
          int height = words.getFontMetrics(words.getFont()).getHeight();
          assertTrue(words.getHeight() >= 3 * height, "the long step takes three lines or more");
          for (var step : List.of(one, many)) {
            var text = (JTextComponent) step.content();
            double line = firstLine(text, step);
            assertEquals(line, center(step.marker(), step), 1.0, "the icon, scale " + zoom);
            if (chevron)
              assertEquals(line, center(step.trailing(), step), 1.0, "the chevron, scale " + zoom);
          }
        } catch (BadLocationException impossible) {
          throw new AssertionError(impossible);
        }
      }
    });
  }

  @ParameterizedTest
  @ValueSource(floats = {1f, 2f})
  void theRowsOfARunKeepTheirChevronsAndIconsOnTheirFirstLine(float zoom) throws Exception {
    var thread = new AgentThread[1];
    SwingUtilities.invokeAndWait(() -> {
      scale(zoom);
      thread[0] = new AgentThread(failure -> {}, () -> null, () -> {});
      thread[0].setSize(Math.round(300 * zoom), 900);
      thread[0].nextTurn();
      thread[0].said("You", "Go");
      thread[0].callFor(
          ToolCall.of(Map.of("toolCallId", "r", "kind", "read", "status", "completed")));
      thread[0].callFor(
          ToolCall.of(
              Map.of(
                  "toolCallId",
                  "x",
                  "kind",
                  "execute",
                  "status",
                  "failed",
                  "rawInput",
                  Map.of("command", "ae check --json pavilion.ae"))));
      thread[0].text(
          "Agent", org.assemblyengine.studio.agent.AgentSaid.of("Checked.\n\nAll clear."));
      var run = (AgentActivity) named(thread[0], AgentActivity.class).getFirst();
      run.setExpanded(true);
      layout(thread[0], Math.round(300 * zoom));
      for (var step : named(thread[0], AgentStep.class)) {
        if (!step.isVisible() || step.getHeight() == 0) continue;
        double line = firstLineOf((AgentStep) step);
        if (((AgentStep) step).marker() != null)
          assertEquals(
              line, center(((AgentStep) step).marker(), (Container) step), 1.0, step.getName());
        if (((AgentStep) step).trailing() != null)
          assertEquals(
              line, center(((AgentStep) step).trailing(), (Container) step), 1.0, step.getName());
      }
      assertTrue(named(thread[0], AgentStep.class).size() >= 4);
    });
  }

  /// The center of the first line of what a row says: of its text, or of the line of parts that
  /// stands first in it, whose parts are centered on one another.
  private static double firstLineOf(AgentStep step) {
    try {
      if (step instanceof AgentThread.CallRow row) return center(row.title, step);
      if (step.content() instanceof JTextComponent text) return firstLine(text, step);
      var first = step.content() instanceof Container box ? box.getComponent(0) : step.content();
      if (first instanceof JTextComponent text) return firstLine(text, step);
      return center(first, step);
    } catch (BadLocationException impossible) {
      throw new AssertionError(impossible);
    }
  }

  @Test
  void aRunOfStepsIsJoinedByALineThatStopsAtTheFirstAndLastStep() throws Exception {
    float zoom = 1f;
    SwingUtilities.invokeAndWait(() -> {
      var column = new JPanel();
      column.setLayout(new javax.swing.BoxLayout(column, javax.swing.BoxLayout.Y_AXIS));
      var first = step(SHORT, zoom, false);
      var second = step(SHORT, zoom, false);
      var third = step(SHORT, zoom, false);
      for (var step : List.of(first, second, third)) column.add(step);
      column.setSize(360, 300);
      layout(column, 360);
      var ink = StudioTheme.color("border-subtle");
      int x = first.getInsets().left + (UIScale.scale(StudioTheme.px("icon-md")) - 1) / 2;
      assertFalse(inked(first, x, ink, 0), "nothing joins the first step to what is above it");
      assertTrue(inked(first, x, ink, first.getHeight() - 1), "the first step joins the next");
      assertTrue(inked(second, x, ink, 0), "the second step joins the first");
      assertTrue(inked(second, x, ink, second.getHeight() - 1), "and the third");
      assertTrue(inked(third, x, ink, 0));
      assertFalse(inked(third, x, ink, third.getHeight() - 1), "the last step ends the rail");
      second.setVisible(false);
      assertTrue(inked(third, x, ink, 0), "a step that folds away leaves no gap in the line");
    });
  }

  /// Whether the line of the rail is drawn at `x`, `y` of a step.
  private static boolean inked(AgentStep step, int x, java.awt.Color ink, int y) {
    var image = new BufferedImage(step.getWidth(), step.getHeight(), BufferedImage.TYPE_INT_ARGB);
    Graphics2D graphics = image.createGraphics();
    step.paint(graphics);
    graphics.dispose();
    return new java.awt.Color(image.getRGB(x, y), true).getAlpha() > 0;
  }

  private static List<Component> named(Container root, Class<? extends Component> type) {
    var found = new ArrayList<Component>();
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) found.add(child);
      if (child instanceof Container inner) found.addAll(named(inner, type));
    }
    return found;
  }

  @Test
  void aDotMarksOnlyTheAgentsOwnWords() throws Exception {
    float zoom = 1f;
    SwingUtilities.invokeAndWait(() -> {
      var plain = step(SHORT, zoom, false);
      assertFalse(plain.agents());
      var said = new AgentStep();
      said.dot();
      said.content(new JLabel("Done"));
      assertTrue(said.agents());
      assertNotNull(said.marker());
    });
  }
}
