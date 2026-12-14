package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class EmptyStateTest {
  @Test
  void aShortPaneDropsTheIconBeforeItClipsTheAction() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fix = Buttons.secondary("Engine settings…");
      var empty =
          new EmptyState("command", new JLabel("No commands have run"), new JLabel("Output."), fix);
      empty.setBorder(null);
      var stack = fix.getParent();
      var glyph = (JLabel) stack.getComponent(0);
      empty.setSize(480, 400);
      layout(empty);
      assertTrue(glyph.isVisible());
      int tall = stack.getPreferredSize().height;
      empty.setSize(480, tall - 10);
      layout(empty);
      layout(empty);
      assertFalse(glyph.isVisible(), "the icon gives way first");
      var bounds = SwingUtilities.convertRectangle(stack, fix.getBounds(), empty);
      assertTrue(bounds.getMaxY() <= empty.getHeight(), "the action is whole");
      empty.setSize(480, 400);
      layout(empty);
      layout(empty);
      assertTrue(glyph.isVisible(), "room brings the icon back");
    });
  }

  @Test
  void iconHeadingExplanationAndWorkingActionStayCenteredAcrossAndHighUpInEveryTheme()
      throws Exception {
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var calls = new AtomicInteger();
        var title = new JLabel("No design file open");
        var message = new JLabel("Choose a design file to start editing.");
        var fix = Buttons.secondary("Open design file…");
        fix.addActionListener(event -> calls.incrementAndGet());
        var empty = new EmptyState("design-file", title, message, fix);
        empty.setSize(640, 400);
        layout(empty);
        assertEquals(StudioTheme.font("ui-heading"), title.getFont());
        assertEquals(StudioTheme.color("text-secondary"), message.getForeground());
        var stack = title.getParent();
        assertEquals(320, stack.getX() + stack.getWidth() / 2, 1);
        assertTrue(stack.getY() + stack.getHeight() / 2 < 200, "upper part, not the middle");
        assertEquals(title.getX() + title.getWidth() / 2, fix.getX() + fix.getWidth() / 2, 1);
        assertTrue(title.getY() < message.getY());
        assertTrue(message.getY() < fix.getY());
        assertEquals(StudioTheme.px("space-32"), empty.getInsets().left);
        assertEquals(0, empty.getMinimumSize().width);
        fix.doClick();
        assertEquals(1, calls.get());
        message.setText("The full explanation stays available when the pane is narrow.");
        assertEquals(message.getText(), message.getToolTipText());
        empty.setSize(240, 320);
        layout(empty);
        var bounds =
            SwingUtilities.convertRectangle(message.getParent(), message.getBounds(), empty);
        assertTrue(bounds.x >= empty.getInsets().left);
        assertTrue(bounds.getMaxX() <= empty.getWidth() - empty.getInsets().right);
        assertTrue(message.getHeight() > message.getFontMetrics(message.getFont()).getHeight());
        assertTrue(message.getY() + message.getHeight() <= fix.getY());
        assertEquals(
            "The full explanation stays available when the pane is narrow.", message.getText());
        empty.setSize(640, 400);
        layout(empty);
        assertEquals(message.getFontMetrics(message.getFont()).getHeight(), message.getHeight());
      });
    }
  }

  @Test
  void initiallyBlankExplanationKeepsItsLineWhenTheStateArrives() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var message = new JLabel("");
      var empty =
          new EmptyState(
              "agent",
              Ui.heading("No agent connected"),
              message,
              Buttons.secondary("Set up agent"));
      message.setText("Choose an agent executable to begin.");
      empty.setSize(240, 320);
      layout(empty);
      assertTrue(message.getHeight() >= message.getFontMetrics(message.getFont()).getHeight());
    });
  }

  @Test
  void wrappedExplanationsRemeasureOnThemeSwitchAndResize() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      String text = "Select an element to see its settings, cells and findings.";
      for (boolean html : new boolean[] {false, true}) {
        for (var from : Theme.values()) {
          for (var to : Theme.values()) {
            if (from == to) continue;
            StudioTheme.install(from);
            var message =
                new JLabel(html ? "<html><div align='center'>" + text + "</div></html>" : text);
            var action = Buttons.secondary("Go to element…");
            var empty =
                new EmptyState("inspect", Ui.heading("No element selected"), message, action);
            empty.setSize(220, 400);
            layout(empty);
            assertExplanationFits(empty, message, action, text, html);
            StudioTheme.switchTo(to);
            StudioTheme.refreshTree(empty);
            layout(empty);
            assertExplanationFits(empty, message, action, text, html);
            for (int width : new int[] {300, 180, 220}) {
              empty.setSize(width, 400);
              layout(empty);
              assertExplanationFits(empty, message, action, text, html);
            }
          }
        }
      }
    });
  }

  private static void assertExplanationFits(
      EmptyState empty, JLabel message, javax.swing.JButton action, String text, boolean html) {
    String markup = html ? message.getText() : "<html><center>" + Html.escape(text) + "</center>";
    var measured = javax.swing.plaf.basic.BasicHTML.createHTMLView(message, markup);
    measured.setSize(message.getWidth(), Float.MAX_VALUE);
    int needed = (int) Math.ceil(measured.getPreferredSpan(javax.swing.text.View.Y_AXIS));
    assertTrue(
        message.getHeight() >= needed,
        "wrapped message is clipped at "
            + empty.getWidth()
            + ": "
            + message.getHeight()
            + " < "
            + needed
            + " pref="
            + message.getPreferredSize()
            + " stack="
            + empty.stack().getPreferredSize()
            + " (html="
            + html
            + ")");
    assertTrue(message.getY() + message.getHeight() <= action.getY(), "message overlaps action");
    assertTrue(empty.getPreferredSize().height >= empty.stack().getPreferredSize().height);
  }

  @Test
  void successfulEmptyResultNeedsNoFixButton() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var title = new JLabel("No changes");
      var empty = new EmptyState("check", title, new JLabel("Nothing needs attention."), null);
      assertEquals(5, title.getParent().getComponentCount());
      assertFalse(empty.isOpaque());
    });
  }

  private static void layout(Container root) {
    root.doLayout();
    for (Component child : root.getComponents())
      if (child instanceof Container nested) layout(nested);
  }
}
