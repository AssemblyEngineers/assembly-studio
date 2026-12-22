package org.assemblyengine.studio.workspace.worldchange;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

public final class StagedReviewControls {
  private StagedReviewControls() {}

  public static void review(MutationPanel panel) throws Exception {
    var review = onEdt(() -> panel.button("mutationReview"));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(review.isEnabled(), review.getToolTipText());
      review.doClick(0);
    });
    awaitReview(panel);
  }

  public static void awaitReview(MutationPanel panel) throws Exception {
    var ack = onEdt(() -> acknowledge(panel));
    var review = onEdt(() -> panel.button("mutationReview"));
    awaitState(
        () -> {
          if (ack.isEnabled()) return true;
          assertFalse(review.isEnabled(), () -> text(panel, "mutationSummary").getText());
          return false;
        },
        "review preparation");
  }

  public static void whenSubmitEnabled(MutationPanel panel, Consumer<JButton> confirm)
      throws Exception {
    var submit = onEdt(() -> panel.button("mutationSubmit"));
    var attempted = new AtomicBoolean();
    awaitState(
        () -> {
          if (attempted.get()) return true;
          if (!submit.isEnabled()) return false;
          // File notifications can disable the review on the next EDT turn. Mark the action
          // before running it because the timer can poll again before it stops.
          attempted.set(true);
          confirm.accept(submit);
          return true;
        },
        "the review to allow the command");
  }

  public static List<String> stageRows(Container panel) {
    return components(panel).stream()
        .filter(JLabel.class::isInstance)
        .map(JLabel.class::cast)
        .filter(label -> label.getText().matches("Stage [1-9][0-9]*"))
        .map(label -> label.getText() + ": " + ((JTextComponent) label.getLabelFor()).getText())
        .toList();
  }

  public static JButton button(Container root, String name) {
    return named(root, JButton.class, c -> name.equals(c.getName()));
  }

  public static JComboBox<?> picker(Container root, String name) {
    return named(root, JComboBox.class, c -> name.equals(c.getName()));
  }

  public static JCheckBox acknowledge(Container root) {
    return named(root, JCheckBox.class, c -> "mutationAcknowledgement".equals(c.getName()));
  }

  public static JCheckBox stagedRollback(Container root) {
    return named(
        root,
        JCheckBox.class,
        c -> "Roll back all completed stages of the plan, last stage first".equals(c.getText()));
  }

  public static JTextComponent text(Container root, String name) {
    return named(root, JTextComponent.class, c -> name.equals(c.getName()));
  }

  public static <T extends Component> T named(Container root, Class<T> type, Predicate<T> match) {
    return components(root).stream()
        .filter(type::isInstance)
        .map(type::cast)
        .filter(match)
        .findFirst()
        .orElseThrow();
  }

  public static List<Component> components(Container root) {
    var pending = new ArrayDeque<Component>();
    var found = new ArrayList<Component>();
    pending.add(root);
    while (!pending.isEmpty()) {
      var next = pending.removeFirst();
      found.add(next);
      if (next instanceof Container container) pending.addAll(List.of(container.getComponents()));
    }
    return found;
  }
}
