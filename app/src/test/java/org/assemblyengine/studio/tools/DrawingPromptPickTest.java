package org.assemblyengine.studio.tools;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// When the prompt offers to pick elements, and what the button says and does.
class DrawingPromptPickTest {
  private static final ToolClient.PickSpec PIECE =
      new ToolClient.PickSpec("piece", List.of("test_piece"), 0, 1);
  private static final ToolClient.ToolInfo BOTH = tool(List.of(PIECE), true);

  /// A new element opens the compact strip and an existing one the full prompt, which lay their
  /// buttons out apart.
  private enum Element {
    NEW,
    EXISTING
  }

  @BeforeAll
  static void theme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @ParameterizedTest
  @ValueSource(strings = {"NEW", "EXISTING"})
  void aToolThatTakesBothOffersPickingByTheActionsNameAndKey(String element) throws Exception {
    var session = open(BOTH, Element.valueOf(element));
    SwingUtilities.invokeAndWait(() -> {
      var prompt = prompt(new DrawingPrompt(), session);
      var action = Actions.get("tools.pick");
      var button = pickButton(prompt);
      assertTrue(shown(button));
      assertTrue(button.isEnabled() && button.isFocusable());
      assertEquals(action.name(), button.getText());
      assertTrue(shown(pickKey(prompt)));
      assertEquals(action.keyText(), pickKey(prompt).getText());
      var said = action.name() + " (" + action.keyText() + ")";
      assertEquals(said, button.getToolTipText());
      assertEquals(action.name(), button.getAccessibleContext().getAccessibleName());
      assertEquals(said, button.getAccessibleContext().getAccessibleDescription());
    });
  }

  @Test
  void aToolThatTakesOnlyPointsOffersNoPicking() throws Exception {
    assertNotOffered(open(tool(List.of(), true), Element.NEW));
    assertNotOffered(open(tool(List.of(), true), Element.EXISTING));
  }

  @Test
  void aToolThatTakesOnlyElementsOffersNoPicking() throws Exception {
    var only = tool(List.of(new ToolClient.PickSpec("piece", List.of("test_piece"), 1, 1)), false);
    assertNotOffered(open(only, Element.NEW));
    assertNotOffered(open(only, Element.EXISTING));
  }

  @Test
  void aPickTakesTheOfferAwayUntilItIsCleared() throws Exception {
    var session = open(BOTH, Element.NEW);
    var prompt = new DrawingPrompt[1];
    SwingUtilities.invokeAndWait(() -> {
      prompt[0] = prompt(new DrawingPrompt(), session);
      assertTrue(shown(pickButton(prompt[0])));
      session.pick("piece", List.of("piece_1"), null);
    });
    LineWorker.pump();
    SwingUtilities.invokeAndWait(() -> {
      update(prompt[0], session);
      assertFalse(pickButton(prompt[0]).isVisible());
      assertFalse(pickKey(prompt[0]).isVisible());
      session.pick("piece", List.of(), null);
    });
    LineWorker.pump();
    SwingUtilities.invokeAndWait(() -> {
      update(prompt[0], session);
      assertTrue(shown(pickButton(prompt[0])));
    });
  }

  @Test
  void picksAreNotOfferedWhileTheToolIsBusy() throws Exception {
    var worker = new LineWorker(Map.of("road_a", LineWorker.curve()));
    worker.offer(BOTH);
    worker.holdPicks = true;
    var session = onEdt(worker::session);
    SwingUtilities.invokeAndWait(() -> {
      session.scratch(BOTH, "ends.ae", "test_carry", "carry_1", null);
      // Handed no refusals, the prompt asks the session, as the action does.
      var prompt = new DrawingPrompt();
      update(prompt, session);
      assertTrue(shown(pickButton(prompt)));
      session.pick("piece", List.of("piece_1"), null);
      assertTrue(session.picks().stream().allMatch(pick -> pick.elements().isEmpty()));
      update(prompt, session);
      assertFalse(pickButton(prompt).isVisible());
    });
  }

  @Test
  void theOfferFollowsWhatTheActionRefuses() throws Exception {
    var session = open(BOTH, Element.NEW);
    SwingUtilities.invokeAndWait(() -> {
      var prompt = new DrawingPrompt();
      prompt.commands(
          id -> "tools.pick".equals(id) ? "Finish this drawing first." : null, id -> {});
      update(prompt, session);
      assertFalse(pickButton(prompt).isVisible());
      assertFalse(pickKey(prompt).isVisible());
    });
  }

  @Test
  void theButtonRunsThePickAction() throws Exception {
    var session = open(BOTH, Element.NEW);
    SwingUtilities.invokeAndWait(() -> {
      var ran = new java.util.ArrayList<String>();
      var prompt = new DrawingPrompt();
      prompt.commands(id -> null, ran::add);
      update(prompt, session);
      pickButton(prompt).doClick(0);
      assertEquals(List.of("tools.pick"), ran);
    });
  }

  @Test
  void aChangedShortcutIsTheOneShown() throws Exception {
    var session = open(BOTH, Element.NEW);
    SwingUtilities.invokeAndWait(() -> {
      var changed = action("alt shift K");
      var prompt = prompt(new DrawingPrompt(changed), session);
      assertEquals(changed.keyText(), pickKey(prompt).getText());
      assertEquals(
          changed.name() + " (" + changed.keyText() + ")", pickButton(prompt).getToolTipText());
    });
  }

  @Test
  void anActionWithoutAShortcutShowsNoKey() throws Exception {
    var session = open(BOTH, Element.NEW);
    SwingUtilities.invokeAndWait(() -> {
      var unbound = action(null);
      var prompt = prompt(new DrawingPrompt(unbound), session);
      assertTrue(shown(pickButton(prompt)));
      assertFalse(pickKey(prompt).isVisible());
      assertEquals(unbound.name(), pickButton(prompt).getToolTipText());
    });
  }

  /// The button leads the row of Back and Cancel where they all fit, and takes a row above them
  /// where they don't.
  @ParameterizedTest
  @ValueSource(strings = {"NEW", "EXISTING"})
  void aNarrowPromptGivesThePickButtonItsOwnRow(String element) throws Exception {
    var session = open(BOTH, Element.valueOf(element));
    SwingUtilities.invokeAndWait(() -> {
      var wide = layOut(session, 900);
      var cancel = bounds(wide, button(wide, "Cancel"));
      var pick = bounds(wide, pickButton(wide));
      assertEquals(cancel.y, pick.y, "One row where there is room");
      assertFits(wide);
      var narrow = layOut(session, 240);
      cancel = bounds(narrow, button(narrow, "Cancel"));
      pick = bounds(narrow, pickButton(narrow));
      assertTrue(pick.y + pick.height <= cancel.y, "Its own row above Cancel: " + pick + cancel);
      assertFits(narrow);
    });
  }

  /// From the narrowest pane the dock allows, the finish button keeps its whole label beside the
  /// reason why it waits and the keys, also when picking has a longer shortcut.
  @ParameterizedTest
  @CsvSource({
    "NEW, alt shift P",
    "EXISTING, alt shift P",
    "NEW, ctrl alt shift meta P",
    "EXISTING, ctrl alt shift meta P"
  })
  void theFinishKeepsItsWholeLabelBesideItsReason(String element, String keys) throws Exception {
    var session = open(BOTH, Element.valueOf(element));
    var reason = "Place at least 2 points or pick an element first.";
    SwingUtilities.invokeAndWait(() -> {
      for (int width = 300; width <= 700; width++) {
        var prompt = new DrawingPrompt(action(keys));
        prompt.commands(id -> "tools.commit".equals(id) ? reason : null, id -> {});
        update(prompt, session);
        layOut(prompt, width);
        assertFits(prompt);
        var finish = button(prompt, "Save edit");
        var at = bounds(prompt, finish);
        assertTrue(new Rectangle(prompt.getSize()).contains(at), "Inside at " + width);
        finish.setPreferredSize(null);
        assertEquals(finish.getPreferredSize().width, at.width, "Not cut short at " + width);
      }
    });
  }

  private static DrawingPrompt layOut(ToolSession session, int width) {
    return layOut(prompt(new DrawingPrompt(), session), width);
  }

  private static DrawingPrompt layOut(DrawingPrompt prompt, int width) {
    var size = prompt.fit(width);
    prompt.setSize(width, size.height);
    layoutAll(prompt);
    return prompt;
  }

  // The button, its key, Cancel and Cancel's key where it has one are whole and clear of each
  // other.
  private static void assertFits(DrawingPrompt prompt) {
    var parts =
        Stream.<Component>of(
                pickButton(prompt),
                pickKey(prompt),
                button(prompt, "Cancel"),
                find(prompt, "drawingCancelKey", JLabel.class))
            .filter(DrawingPromptPickTest::shown)
            .toList();
    assertTrue(parts.contains(pickKey(prompt)));
    var whole = new Rectangle(prompt.getSize());
    for (int first = 0; first < parts.size(); first++) {
      var part = parts.get(first);
      var at = bounds(prompt, part);
      assertTrue(whole.contains(at), "Inside the prompt: " + at + " in " + whole);
      assertEquals(part.getPreferredSize().width, part.getWidth(), "Not cut short");
      for (var other : parts.subList(first + 1, parts.size()))
        assertFalse(at.intersects(bounds(prompt, other)), at + " overlaps");
    }
  }

  private static void assertNotOffered(ToolSession session) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var prompt = prompt(new DrawingPrompt(), session);
      assertTrue(session.tool() != null, "A tool is open");
      assertFalse(pickButton(prompt).isVisible());
      assertFalse(pickKey(prompt).isVisible());
    });
  }

  private static ToolSession open(ToolClient.ToolInfo tool, Element element) throws Exception {
    var worker = new LineWorker(Map.of("road_a", LineWorker.curve()));
    worker.offer(tool);
    var session = onEdt(worker::session);
    SwingUtilities.invokeAndWait(() -> {
      if (element == Element.NEW) session.scratch(tool, "ends.ae", "test_carry", "carry_1", null);
      else session.begin(tool, LineWorker.target());
    });
    LineWorker.pump();
    return session;
  }

  private static ToolClient.ToolInfo tool(List<ToolClient.PickSpec> picks, boolean drawn) {
    return new ToolClient.ToolInfo(
        "fixture.test",
        "carry",
        List.of("test_carry"),
        List.of(),
        picks,
        List.of(),
        drawn ? Optional.of(new ToolClient.Sequence(2, 16, false)) : Optional.empty());
  }

  private static StudioAction action(String keys) {
    var registered = Actions.get("tools.pick");
    return new StudioAction(
        registered.id(), registered.name(), keys, keys, null, StudioAction.WorldEffect.NONE);
  }

  private static DrawingPrompt prompt(DrawingPrompt prompt, ToolSession session) {
    prompt.commands(id -> null, id -> {});
    update(prompt, session);
    return prompt;
  }

  private static void update(DrawingPrompt prompt, ToolSession session) {
    prompt.update(session, false, false);
  }

  private static JButton pickButton(DrawingPrompt prompt) {
    return find(prompt, "drawingPick", JButton.class);
  }

  private static JLabel pickKey(DrawingPrompt prompt) {
    return find(prompt, "drawingPickKey", JLabel.class);
  }

  // Visible itself and in every panel up to the prompt.
  private static boolean shown(Component component) {
    for (var at = component; !(at instanceof DrawingPrompt); at = at.getParent())
      if (!at.isVisible()) return false;
    return true;
  }

  private static JButton button(Container root, String text) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button && text.equals(button.getText())) return button;
      if (child instanceof Container nested) {
        var found = button(nested, text);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static <T extends Component> T find(Container root, String name, Class<T> type) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child) && name.equals(child.getName())) return type.cast(child);
      if (child instanceof Container nested) {
        var found = find(nested, name, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static Rectangle bounds(Container root, Component component) {
    return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), root);
  }

  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }
}
