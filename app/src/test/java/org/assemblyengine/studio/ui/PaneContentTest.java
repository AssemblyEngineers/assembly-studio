package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PaneContentTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void oneInsetOnEverySideAndContentStartsAtTheTop(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var label = new JLabel("Top");
      var top = PaneContent.top(label);
      Layouts.settle(top, 300);
      top.setSize(300, 600);
      Layouts.layout(top);
      int inset = StudioTheme.px("space-12");
      assertEquals(inset, PaneContent.inset());
      assertEquals(inset, label.getX());
      assertEquals(inset, label.getY(), "short content stays at the top of a tall pane");
      assertEquals(300 - 2 * inset, label.getWidth());
      var field = new JTextField();
      var fill = PaneContent.fill(field);
      fill.setSize(300, 600);
      Layouts.layout(fill);
      assertEquals(600 - 2 * inset, field.getHeight());
      assertEquals(inset, field.getX());
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void anEmptyStateSitsInTheUpperThirdOfATallPaneAndCentersAcross(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var title = new JLabel("No plan selected");
      var message = new JLabel("Select a plan to see it here.");
      var action = Buttons.secondary("Plan");
      var empty = new EmptyState("plan", title, message, action);
      empty.setSize(320, 900);
      Layouts.layout(empty);
      var stack = empty.stack();
      int centre = stack.getY() + stack.getHeight() / 2;
      assertTrue(centre < 900 / 2.5, "the stack's centre " + centre + " is in the upper part");
      assertEquals(160, stack.getX() + stack.getWidth() / 2, 1);
      assertEquals(
          title.getX() + title.getWidth() / 2,
          action.getX() + action.getWidth() / 2 + 0,
          stack.getWidth());
      empty.setSize(320, empty.getPreferredSize().height);
      Layouts.layout(empty);
      assertEquals(StudioTheme.px("space-32"), stack.getY(), "a short pane starts at its inset");
      var framed = PaneContent.fill(empty);
      framed.setSize(320, 420);
      Layouts.layout(framed);
      Layouts.paint(framed, "empty-state-" + theme.id());
    });
  }

  @org.junit.jupiter.api.Test
  void aPrimaryActionIsOnlyForTheToolbarsCurrentStep() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var primary = Buttons.primary("Fetch world");
      org.junit.jupiter.api.Assertions.assertThrows(
          IllegalArgumentException.class,
          () -> new EmptyState("plan", new JLabel("a"), new JLabel("b"), primary));
      new EmptyState("plan", new JLabel("a"), new JLabel("b"), primary, true);
      new EmptyState("plan", new JLabel("a"), new JLabel("b"), Buttons.secondary("Plan"));
      new EmptyState("check", new JLabel("a"), new JLabel("b"), null);
    });
  }
}
