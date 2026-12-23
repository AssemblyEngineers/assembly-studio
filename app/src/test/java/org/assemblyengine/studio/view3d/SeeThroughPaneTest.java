package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.demo.DemoLanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// See-through in the preview, over the recorded railway design: what the action and a module's
/// request show, what the preview says, and what they leave alone.
class SeeThroughPaneTest {
  private static final Path DESIGN =
      Path.of(System.getProperty("studio.root", "."), "demo/lsp/neotrains-east");

  private final DemoLanguageServer server = new DemoLanguageServer(DESIGN);
  private View3dPane pane;

  @BeforeEach
  void open() throws Exception {
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      pane = new View3dPane(new TestScene(), text -> {});
      pane.setSize(900, 600);
      layoutAll(pane);
      pane.useElements(server);
    });
  }

  @AfterEach
  void close() throws Exception {
    onEdt(pane::close);
  }

  @Test
  void theActionStaysWithItsElementMovesToAnotherAndTurnsOffOnItsOwn() throws Exception {
    onEdt(() -> {
      pane.seeThroughSelection();
      assertFalse(pane.isSeeThrough(), "nothing is selected");
      assertEquals(
          "Select an element to see through to it.", pane.seeThroughSelectionUnavailable());

      select("platform_deck");
      pane.setMode(ViewMode.PLAN);
      assertNull(pane.seeThroughSelectionUnavailable());
      pane.seeThroughSelection();
      assertEquals(ViewMode.SCENE, pane.mode());
      assertEquals("platform_deck", pane.seeThroughElementChosen());
      assertTrue(pane.seesThroughToSelection());
      var deck = pane.params().element();
      assertFalse(deck.isEmpty(), "the frame is drawn with its cells");
      assertEquals(0f, pane.params().seeThrough(), "and with no sphere");

      select("old_shed");
      assertSame(deck, pane.params().element(), "it stays with the element it was turned on for");
      assertFalse(pane.seesThroughToSelection());
      pane.seeThroughSelection();
      assertEquals("old_shed", pane.seeThroughElementChosen(), "it moves to the selection");

      pane.seeThroughSelection();
      assertFalse(pane.isSeeThrough(), "the action turns its own element off");
      assertTrue(pane.params().element().isEmpty());
    });
  }

  @Test
  void showBuriedCellsTurnsEitherOffAndNearbyReplacesTheElement() throws Exception {
    onEdt(() -> {
      select("platform_deck");
      pane.seeThroughSelection();
      pane.setSeeThrough(false);
      assertFalse(pane.isSeeThrough());
      assertNull(pane.seeThroughElementChosen());

      pane.seeThroughSelection();
      pane.setSeeThrough(true);
      assertTrue(pane.nearbySeeThroughChosen());
      assertNull(pane.seeThroughElementChosen());
      assertEquals(View3dPane.SEE_THROUGH_RADIUS, pane.params().seeThrough());
      assertTrue(pane.params().element().isEmpty());
    });
  }

  @Test
  void showBuriedCellsTurnedOffLeavesTheGroundWholeWithARequestWaiting() throws Exception {
    onEdt(() -> {
      pane.setSeeThrough(true);
      pane.requestSeeThrough("old_shed", "earthworks");
      pane.setSeeThrough(false);
      assertFalse(pane.isSeeThrough());
      assertTrue(pane.params().element().isEmpty());
      pane.requestSeeThrough("old_shed", "earthworks");
      assertFalse(pane.isSeeThrough(), "what the ended request asked for is refused");
      pane.requestSeeThrough("platform_deck", "earthworks");
      assertTrue(pane.isSeeThrough(), "a later request for another element shows");
    });
  }

  @Test
  void theSelectionActionTurnedOffLeavesTheGroundWholeWithARequestWaiting() throws Exception {
    onEdt(() -> {
      select("platform_deck");
      pane.seeThroughSelection();
      pane.requestSeeThrough("old_shed", "earthworks");
      pane.seeThroughSelection();
      assertFalse(pane.isSeeThrough());
      pane.requestSeeThrough("old_shed", "earthworks");
      pane.requestSeeThrough("platform_deck", "earthworks");
      assertFalse(pane.isSeeThrough(), "both elements are refused");
    });
  }

  @Test
  void movingSeeThroughLeavesARequestWaiting() throws Exception {
    onEdt(() -> {
      select("platform_deck");
      pane.seeThroughSelection();
      pane.requestSeeThrough("old_shed", "earthworks");
      pane.setSeeThrough(true);
      pane.seeThroughSelection();
      // Putting back a view with no see-through is not the user turning it off.
      pane.restoreSeeThrough(false, null);
      assertEquals("Earthworks made terrain in front of old_shed partly transparent.", notice());
    });
  }

  @Test
  void anElementWithoutCellsMakesTheActionUnavailableAndSaysWhy() throws Exception {
    onEdt(() -> {
      select("ghost");
      assertEquals("ghost has no cells to see through to.", pane.seeThroughSelectionUnavailable());
      pane.seeThroughSelection();
      assertNull(pane.seeThroughElementChosen());
    });
  }

  @Test
  void aChosenElementACurrentDesignDropsFallsBackToOff() throws Exception {
    onEdt(() -> {
      var current = new AtomicBoolean();
      pane.useElements(current(current));
      pane.restoreSeeThrough(false, "demolished");
      assertEquals("demolished", pane.seeThroughElementChosen(), "a check in flight says nothing");
      current.set(true);
      pane.elementsChanged();
      assertNull(pane.seeThroughElementChosen());
      assertFalse(pane.isSeeThrough());
    });
  }

  @Test
  void aRequestShowsWithoutMovingAnythingAndIsNeverTheUsersChoice() throws Exception {
    onEdt(() -> {
      select("old_shed");
      pane.setMode(ViewMode.PLAN);
      var camera = pane.camera();
      var request = pane.requestSeeThrough("platform_deck", "earthworks");
      assertTrue(pane.isSeeThrough());
      assertFalse(pane.params().element().isEmpty());
      assertEquals(ViewMode.PLAN, pane.mode());
      assertEquals(camera, pane.camera());
      assertFalse(pane.seesThroughToSelection(), "the selection stays");
      assertFalse(pane.nearbySeeThroughChosen());
      assertNull(pane.seeThroughElementChosen(), "nothing to save");
      assertNull(notice(), "Top shows no see-through");

      pane.setMode(ViewMode.SCENE);
      assertEquals(
          "Earthworks made terrain in front of platform_deck partly transparent.", notice());

      request.close();
      assertFalse(pane.isSeeThrough());
      assertNull(notice());
    });
  }

  @Test
  void theNoticeNamesTheElementAndItsActionTurnsItOff() throws Exception {
    onEdt(() -> {
      select("platform_deck");
      pane.seeThroughSelection();
      assertEquals("Terrain in front of platform_deck is partly transparent.", notice());
      toggle("Hide buried cells").doClick();
      assertFalse(pane.isSeeThrough());
      assertNull(notice());

      pane.requestSeeThrough("old_shed", "earthworks");
      toggle("Hide buried cells").doClick();
      assertFalse(pane.isSeeThrough());
      pane.requestSeeThrough("old_shed", "earthworks");
      assertFalse(pane.isSeeThrough(), "turning it off refused the element");
    });
  }

  @Test
  void anUnknownElementShowsNothing() throws Exception {
    onEdt(() -> {
      pane.requestSeeThrough("demolished", "earthworks");
      assertFalse(pane.isSeeThrough());
      assertNull(notice());
      assertTrue(pane.params().element().isEmpty());
    });
  }

  // The recorded design never calls itself current, so the answer is the test's to give.
  private LanguageServer current(AtomicBoolean current) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, arguments) ->
                method.getName().equals("designCurrent")
                    ? current.get()
                    : method.invoke(server, arguments));
  }

  private void select(String element) {
    var box =
        server.elements().stream()
            .filter(found -> found.name().equals(element))
            .map(LanguageServer.Element::box)
            .findFirst()
            .orElse(null);
    pane.selectElement(element, box);
  }

  private String notice() {
    var text = find(pane, JTextComponent.class, "previewTerrainNotice");
    return text == null || !SwingUtilities.isDescendingFrom(text, pane) ? null : text.getText();
  }

  private AbstractButton toggle(String label) {
    var button = find(pane, AbstractButton.class, "previewToggleBuriedCells");
    assertEquals(label, button.getText());
    return button;
  }

  private static <T extends Component> T find(Component at, Class<T> type, String name) {
    if (type.isInstance(at) && name.equals(at.getName())) return type.cast(at);
    if (at instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type, name);
        if (found != null) return found;
      }
    return null;
  }

  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private static void onEdt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }
}
