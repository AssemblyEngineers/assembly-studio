package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoublePredicate;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.PlanChangesView.Side;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlanChangesViewTest {
  // Ground that see-through dims nowhere.
  private static final DoublePredicate WHOLE = distance -> false;

  private final List<SliceSource.Extent> visited = new ArrayList<>();
  private PlanChangesView view;

  @BeforeEach
  void openView() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view = new PlanChangesView(PlanChangesView.Subject.PLAN, () -> {}, visited::add);
    });
  }

  private static PlanLayer.State plan(String id, boolean worldIsBefore, Change... cells) {
    return new PlanLayer.State(
        id, 0, 0, 0, false, true, PlanChangeIndex.of(List.of(cells)), worldIsBefore, null);
  }

  private static PlanLayer.State threeApart(String id) {
    return plan(
        id,
        true,
        PlanChanges.add(0, 0, 0),
        PlanChanges.replace(10, 0, 0),
        PlanChanges.remove(20, 0, 0));
  }

  private String count() {
    for (var part : view.bar().getComponents())
      if (part instanceof Container row)
        for (var child : row.getComponents())
          if (child instanceof JLabel label && "planChangesCount".equals(label.getName()))
            return label.getText();
    throw new AssertionError("The bar has no count");
  }

  private static Component named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested && named(nested, name) != null)
        return named(nested, name);
    }
    return null;
  }

  @Test
  void aPlansBarHasACloseButtonThatNamesItsKeys() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var dismissed = new ArrayList<String>();
      view.onDismiss(() -> dismissed.add("dismissed"));
      view.show(threeApart("p-1"), true);
      var close = (JButton) named(view.bar(), "planChangesClose");

      assertEquals("Close comparison", close.getAccessibleContext().getAccessibleName());
      var keys = Actions.get("scene.toggle-plan").keyText();
      assertFalse(keys.isBlank());
      assertEquals(
          "Close comparison. " + keys + " hides plan changes for every plan.",
          close.getToolTipText());
      assertEquals("scene.close-comparison", close.getClientProperty("studio.actionId"));
      close.doClick(0);
      assertEquals(List.of("dismissed"), dismissed);
    });
  }

  @Test
  void aReviewsBarHasNoCloseButton() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var review = new PlanChangesView(PlanChangesView.Subject.REVIEW, () -> {}, visited::add);
      assertNull(named(review.bar(), "planChangesClose"));
    });
  }

  @Test
  void theCountSaysWhenItIsOfTheCellsDrawnOnly() {
    var cells =
        List.of(PlanChanges.add(0, 0, 0), PlanChanges.add(10, 0, 0), PlanChanges.add(20, 0, 0));
    view.show(
        new PlanLayer.State("p-1", 3, 0, 0, true, true, PlanChangeIndex.of(cells), true, null),
        true);
    assertEquals("3 changes shown", count());
    view.next();
    assertEquals("1 of 3 shown", count());
  }

  @Test
  void aPlanOpensOnAfterAndAnotherPlanStartsAgain() {
    assertNotNull(view.unavailable());
    assertFalse(view.barShown());

    view.show(threeApart("p-1"), true);
    assertNull(view.unavailable());
    assertTrue(view.barShown());
    assertEquals(new ComparisonLook(0, true), view.look());
    view.choose(Side.BEFORE);
    view.next();
    assertEquals(new ComparisonLook(1, true), view.look());

    // The same plan read again, as when the world is captured, keeps the builder's place.
    view.show(threeApart("p-1"), true);
    assertEquals(Side.BEFORE, view.side());
    assertEquals("1 of 3", count());

    view.show(threeApart("p-2"), true);
    assertEquals(Side.AFTER, view.side());
    assertEquals("3 changes", count());
  }

  @Test
  void aHiddenLayerAndAnotherModeTakeTheBarAway() {
    view.show(threeApart("p-1"), false);
    assertFalse(view.barShown());
    assertNotNull(view.unavailable());
    view.show(threeApart("p-1"), true);
    view.sceneShown(false);
    assertFalse(view.barShown());
    assertNull(view.unavailable(), "the commands bring the 3D view back");
  }

  @Test
  void steppingGoesRoundInBothDirections() {
    view.show(threeApart("p-1"), true);
    view.previous();
    view.next();
    view.next();
    view.previous();

    assertEquals(List.of(20, 0, 10, 0), visited.stream().map(SliceSource.Extent::minX).toList());
    assertEquals("1 of 3", count());
  }

  private static Change of(String element, Change change) {
    return new Change(change.x(), change.y(), change.z(), element, change.from(), change.to());
  }

  @Test
  void goingToAnElementShowsAllOfItAndSteppingGoesOnFromThere() {
    // Chosen while the plan is still being read, so it waits for the plan.
    view.goToElement("wall");
    assertTrue(visited.isEmpty());
    view.show(
        plan(
            "p-1",
            true,
            of("deck", PlanChanges.add(0, 0, 0)),
            of("deck", PlanChanges.add(1, 0, 0)),
            of("deck", PlanChanges.add(2, 0, 0)),
            of("wall", PlanChanges.add(10, 0, 0)),
            of("wall", PlanChanges.add(20, 0, 0))),
        true);

    assertEquals(1, visited.size());
    assertEquals(10, visited.getFirst().minX());
    assertEquals(20, visited.getFirst().maxX());
    assertEquals("2 of 3", count());
    view.next();
    assertEquals(20, visited.getLast().minX());

    view.goToElement("gone");
    assertEquals(2, visited.size(), "an element the plan leaves alone has nowhere to go");
    view.goToAll();
    assertEquals(0, visited.getLast().minX());
    assertEquals(20, visited.getLast().maxX());
  }

  @Test
  void anElementPastTheCellsDrawnSaysWhyThereIsNoGoingToIt() {
    var unreached = new ArrayList<String>();
    view.onDrawn(() -> {}, unreached::add);
    var cells = List.of(of("deck", PlanChanges.add(0, 0, 0)), of("deck", PlanChanges.add(1, 0, 0)));
    view.show(
        new PlanLayer.State("p-1", 2, 0, 0, true, true, PlanChangeIndex.of(cells), true, null),
        true);

    String why =
        "3D draws only the first 2 changed cells, and none of this element’s are among them.";
    assertEquals(why, view.elementUnavailable("wall"));
    assertNull(view.elementUnavailable("deck"));
    view.goToElement("wall");
    assertEquals(List.of(why), unreached);
    assertTrue(visited.isEmpty());

    view.show(threeApart("p-2"), true);
    assertNull(view.elementUnavailable("wall"), "every changed cell is drawn");
  }

  private KeyEvent key(int id, long when) {
    return new KeyEvent(view.bar(), id, when, 0, KeyEvent.VK_F9, KeyEvent.CHAR_UNDEFINED);
  }

  /// Presses the flip key, repeats it as a held key does, and lets it go `held` milliseconds on.
  private void press(PlanChangesView view, long held) {
    long at = 1_000_000;
    for (long since = 0; since <= held; since += 50)
      view.flip(key(KeyEvent.KEY_PRESSED, at + since));
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .dispatchEvent(key(KeyEvent.KEY_RELEASED, at + held));
  }

  @Test
  void aTapFlipsTheSideAndAHeldKeyPutsItBack() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.show(threeApart("p-1"), true);
      press(view, 100);
      assertEquals(Side.BEFORE, view.side());
      press(view, 100);
      assertEquals(Side.AFTER, view.side());

      view.flip(key(KeyEvent.KEY_PRESSED, 0));
      view.flip(key(KeyEvent.KEY_PRESSED, 500));
      assertEquals(Side.BEFORE, view.side(), "a repeat is not another press");
      view.close();
      view.choose(Side.AFTER);
      press(view, 900);
      assertEquals(Side.AFTER, view.side());

      view.flip(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "menu"));
      view.flip(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "menu"));
      assertEquals(Side.AFTER, view.side(), "a menu has nothing to hold");
    });
  }

  @Test
  void pointingNamesWhatThePlanDoesOnTheSideThatShows() {
    view.show(plan("p-1", true, PlanChanges.add(0, 5, 0), PlanChanges.remove(0, 0, 0)), true);
    var down = new Ray(new double[] {0.5, 20, 0.5}, new double[] {0, -1, 0});

    var added =
        view.pick(down, 0.3, null, List.of(), WHOLE).orElseThrow().find(() -> false).orElseThrow();
    assertEquals(5, added.cell().y());
    assertTrue(added.change().endsWith(" added"), added.change());

    var cut = CutRegion.above(3);
    var removed =
        view.pick(down, 0.3, cut, List.of(), WHOLE).orElseThrow().find(() -> false).orElseThrow();
    assertEquals(0, removed.cell().y());
    assertTrue(removed.change().endsWith(" removed"), removed.change());

    view.choose(Side.BEFORE);
    assertTrue(
        view.pick(down, 0.3, null, List.of(), WHOLE).orElseThrow().find(() -> false).isEmpty(),
        "the world draws Before, and there is none here");

    view.show(null, true);
    assertTrue(view.pick(down, 0.3, null, List.of(), WHOLE).isEmpty());
  }

  @Test
  void aChangeUnderDimmedGroundIsReadWithTheGroundForTheCamera() {
    view.show(plan("p-1", true, PlanChanges.add(0, 5, 0)), true);
    var down = new Ray(new double[] {0.5, 20, 0.5}, new double[] {0, -1, 0});
    var ground =
        List.of(PickMeshes.tile("ground", 0, 0, List.of(PickMeshes.Box.block(0, 9, 0, 0xFF0000))));

    var covered = view.pick(down, 0.3, null, ground, WHOLE).orElseThrow().find(() -> false);
    assertEquals(9, covered.orElseThrow().cell().y());
    assertNull(covered.orElseThrow().change());

    DoublePredicate dimmed = distance -> distance < 14;
    var seen = view.pick(down, 0.3, null, ground, dimmed).orElseThrow().find(() -> false);
    assertEquals(5, seen.orElseThrow().cell().y());
    assertTrue(seen.orElseThrow().change().endsWith(" added"), seen.orElseThrow().change());
    assertEquals(9, seen.orElseThrow().solid().y());

    view.choose(Side.BEFORE);
    var before = view.pick(down, 0.3, null, ground, dimmed).orElseThrow().find(() -> false);
    assertEquals(9, before.orElseThrow().cell().y(), "Before does not draw an added block");
  }

  @Test
  void beforeOfAnotherSnapshotNamesTheRecordedBlocksAndNoAddedOnes() {
    view.show(plan("p-1", false, PlanChanges.add(0, 5, 0), PlanChanges.remove(0, 0, 0)), true);
    view.choose(Side.BEFORE);
    var down = new Ray(new double[] {0.5, 20, 0.5}, new double[] {0, -1, 0});

    var hit =
        view.pick(down, 0.3, null, List.of(), WHOLE).orElseThrow().find(() -> false).orElseThrow();
    assertEquals(0, hit.cell().y());
  }

  @Test
  void aNarrowBarKeepsTheSidesAndTheSteps() {
    view.show(threeApart("p-1"), true);
    int whole = view.bar().fit(Integer.MAX_VALUE).width;
    int narrower = view.bar().fit(whole - 1).width;
    int narrowest = view.bar().fit(narrower - 1).width;

    assertTrue(narrower < whole);
    assertTrue(narrowest < narrower);
    view.bar().fit(1);
    assertTrue(named(view.bar(), "planChangesClose").isVisible(), "the way out is never left out");
    assertEquals(whole, view.bar().fit(whole).width, "what was left out comes back");
  }

  @Test
  void inASplitEachHalfNamesItsOwnBlocksAndTheDividerStaysInReach() {
    view.show(plan("p-1", false, PlanChanges.add(0, 5, 0), PlanChanges.remove(0, 0, 0)), true);
    view.choose(Side.SPLIT);
    assertEquals(new ComparisonLook(0.5, true), view.look());
    assertTrue(view.divider().isVisible());
    var down = new Ray(new double[] {0.5, 20, 0.5}, new double[] {0, -1, 0});
    for (double across : new double[] {0.3, 0.7}) {
      var hit =
          view.pick(down, across, null, List.of(), WHOLE)
              .orElseThrow()
              .find(() -> false)
              .orElseThrow();
      assertEquals(across < 0.5 ? 0 : 5, hit.cell().y());
    }

    view.splitAt(-3);
    double least = view.split();
    assertTrue(least > 0 && least < 0.1);
    view.splitAt(2);
    assertEquals(1 - least, view.split(), 1e-9);

    view.choose(Side.AFTER);
    assertFalse(view.divider().isVisible());
  }

  @Test
  void theDividerFollowsADragAndTheArrowKeys() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.show(threeApart("p-1"), true);
      view.choose(Side.SPLIT);
      var canvas = new JPanel(null);
      canvas.setSize(1000, 400);
      var divider = view.divider();
      canvas.add(divider);
      divider.place(1000, 400, 40);
      int line = divider.getWidth() / 2;
      assertEquals(500, divider.getX() + line);
      assertTrue(divider.contains(line, 200));
      assertFalse(divider.contains(0, 45), "the names leave the pointer to the scene");

      // Taken a little off the line, the line keeps that distance and does not jump.
      divider.dispatchEvent(mouse(divider, MouseEvent.MOUSE_PRESSED, line + 3));
      divider.dispatchEvent(mouse(divider, MouseEvent.MOUSE_DRAGGED, line + 203));
      assertEquals(0.7, view.split(), 1e-9);
      divider.getActionMap().get("LEFT").actionPerformed(null);
      assertEquals(0.68, view.split(), 1e-9);
    });
  }

  private static MouseEvent mouse(Component target, int id, int x) {
    return new MouseEvent(
        target, id, 0, InputEvent.BUTTON1_DOWN_MASK, x, 200, 1, false, MouseEvent.BUTTON1);
  }
}
