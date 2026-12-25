package org.assemblyengine.studio.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class DrawingPromptStripTest {
  // The preview's width at a 1440 by 900 window with the editor open.
  private static final int PREVIEW_WIDTH = 630;
  private static final String REASON = "Place at least 2 points first.";

  /// The strip once showed "Enter · Esc" in a column of its own and broke this reason onto two
  /// lines. Each key now sits beside its button and the short lines stay whole.
  @Test
  void keysSitBesideTheirButtonsAndShortLinesStayWhole() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var session = boxSession();
      var prompt = layOut(session, REASON);
      var reason = area(prompt, REASON);
      assertEquals(lineHeight(reason), reason.getHeight(), "The reason keeps one line");
      var instruction = area(prompt, "Move the pointer or type the width.");
      assertEquals(lineHeight(instruction), instruction.getHeight(), "The step keeps one line");
      assertFalse(contains(prompt, "Enter · Esc"), "No key column stands apart");
      assertFollows(prompt, "Cancel", "drawingCancelKey");
      assertFalse(label(prompt, "drawingFinishKey").isVisible(), "Enter does not finish yet");
      var finish = button(prompt, "Add area");
      assertTrue(finish.getToolTipText().contains(REASON));
      assertTrue(finish.getAccessibleContext().getAccessibleDescription().contains(REASON));
      session.close();

      var ready = boxSession();
      var finishing = layOut(ready, null);
      assertFollows(finishing, "Cancel", "drawingCancelKey");
      assertFollows(finishing, "Add area", "drawingFinishKey");
      ready.close();
    });
  }

  /// A drawing's own sentence once showed only when a box was redrawn, so the box of a survey never
  /// said what it was for.
  @Test
  void aNewBoxSaysItsDrawingsOwnSentenceAtTheFirstCorner() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var session = new ToolSession(quietChannel(), recordedHost());
      session.beginDrawing(
          new ToolSession.HostDraft(
              "Survey box",
              "The survey reads what the box covers.",
              false,
              new ToolClient.Box(),
              List.of(),
              (points, done) -> {},
              null,
              "Use this box"));
      var prompt = new DrawingPrompt();
      prompt.commands(id -> null, id -> {});
      prompt.update(session, false, false);
      assertTrue(contains(prompt, "The survey reads what the box covers."));

      session.addCell(new Point(1, 2, 3));
      prompt.update(session, false, false);
      assertFalse(contains(prompt, "The survey reads what the box covers."), "Only at the start");
      session.close();
    });
  }

  private static DrawingPrompt layOut(ToolSession session, String refusal) {
    var prompt = new DrawingPrompt();
    prompt.commands(id -> "tools.commit".equals(id) ? refusal : null, id -> {});
    prompt.measurement(
        new MeasurementModel.State(true, MeasurementModel.Dimension.WIDTH, "Width", 1, null, null),
        false);
    prompt.update(session, false, false);
    var size = prompt.fit(PREVIEW_WIDTH);
    prompt.setSize(PREVIEW_WIDTH, size.height);
    layoutAll(prompt);
    return prompt;
  }

  private static void assertFollows(Container prompt, String buttonText, String keyName) {
    var button = bounds(prompt, button(prompt, buttonText));
    var key = label(prompt, keyName);
    assertTrue(key.isVisible(), keyName);
    var keyBounds = bounds(prompt, key);
    assertTrue(keyBounds.x >= button.x + button.width, keyName + " follows " + buttonText);
    assertTrue(
        keyBounds.x - (button.x + button.width) <= StudioTheme.px("space-8"),
        keyName + " stays beside " + buttonText);
    assertTrue(
        keyBounds.y >= button.y && keyBounds.y + keyBounds.height <= button.y + button.height,
        keyName + " sits on " + buttonText + "'s row");
  }

  private static int lineHeight(JTextArea area) {
    var insets = area.getInsets();
    return area.getFontMetrics(area.getFont()).getHeight() + insets.top + insets.bottom;
  }

  private static Rectangle bounds(Container root, Component component) {
    return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), root);
  }

  private static JTextArea area(Container root, String text) {
    for (var child : visible(root))
      if (child instanceof JTextArea area && text.equals(area.getText())) return area;
    throw new AssertionError("No visible text " + text);
  }

  private static boolean contains(Container root, String text) {
    for (var child : visible(root))
      if (child instanceof JTextArea area && area.getText().contains(text)) return true;
    return false;
  }

  private static JButton button(Container root, String text) {
    for (var child : visible(root))
      if (child instanceof JButton button && text.equals(button.getText())) return button;
    throw new AssertionError("No visible button " + text);
  }

  private static JLabel label(Container root, String name) {
    for (var child : descendants(root))
      if (child instanceof JLabel label && name.equals(label.getName())) return label;
    throw new AssertionError("No label " + name);
  }

  private static List<Component> visible(Container root) {
    var result = new ArrayList<Component>();
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      result.add(child);
      if (child instanceof Container nested) result.addAll(visible(nested));
    }
    return result;
  }

  private static List<Component> descendants(Container root) {
    var result = new ArrayList<Component>();
    for (var child : root.getComponents()) {
      result.add(child);
      if (child instanceof Container nested) result.addAll(descendants(nested));
    }
    return result;
  }

  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private static ToolSession boxSession() {
    var session = new ToolSession(quietChannel(), recordedHost());
    session.beginDrawing(
        new ToolSession.HostDraft(
            "Add area",
            new ToolClient.Box(),
            List.of(),
            (points, done) -> {
              throw new AssertionError("The strip does not finish the drawing");
            }));
    assertNotNull(session.placement());
    return session;
  }

  private static ToolSession.Host recordedHost() {
    return new ToolSession.Host() {
      @Override
      public String text(String path) {
        return "";
      }

      @Override
      public void apply(WorkspaceEdit edit, Consumer<String> done) {
        done.accept(null);
      }
    };
  }

  private static ServeChannel quietChannel() {
    return new ServeChannel() {
      @Override
      public CompletableFuture<Object> request(String method, Map<String, Object> params) {
        return CompletableFuture.completedFuture(null);
      }

      @Override
      public boolean notify(String method, Map<String, Object> params, Object key) {
        return true;
      }

      @Override
      public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
        return () -> {};
      }
    };
  }
}
