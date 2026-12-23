package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// Top and Side show the bounded recorded site data, a click chooses an element and shows its
/// source, and selected plan cells replace the design. Mode actions reach the pane from any state.
public class WorkspaceModesTest {
  private static final String PLAN = "p-6078b9ce6df0ac89";

  private WorkspaceView view;
  private DemoSite site;

  @BeforeEach
  void open() throws Exception {
    site = DemoSite.open(Path.of("..", "demo", "sites", "neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view = new WorkspaceView(site);
      view.view3dPane().setSize(900, 600);
      layoutAll(view.view3dPane());
    });
    // The starting files open on a background thread, and a reveal in a file that is not open yet
    // moves no caret, so a test that reveals an element must not start before they are all open.
    WorkspaceTestSupport.awaitLoaded(view);
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }

  public static void layoutAll(java.awt.Component component) {
    component.doLayout();
    if (component instanceof java.awt.Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private void onEdt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  private static List<String> describe(List<SchematicView.Mark> marks) {
    var text = new ArrayList<String>();
    for (var mark : marks) text.add(mark.element() + " " + mark.role() + " " + mark.run());
    return text;
  }

  @Test
  void theAccessibleSliceDescriptionFollowsKeyboardAndSliderMovement() throws Exception {
    var result = PlanInspection.inspect(site.root(), PLAN);
    onEdt(() -> {
      view.run("scene.mode-plan");
      var pane = view.view3dPane();
      var plan = pane.sliceView();
      // Page up and down move the slice of the design, and of a selected plan's cells too.
      for (boolean selected : new boolean[] {false, true}) {
        if (selected) view.showInspectedPlan(PLAN, result);
        pane.setMode(ViewMode.PLAN);
        plan.getActionMap().get("PAGE_UP").actionPerformed(null);
        assertSlice(plan, "Top at Y " + plan.layerY());
        plan.getActionMap().get("PAGE_DOWN").actionPerformed(null);
        plan.getActionMap().get("PAGE_DOWN").actionPerformed(null);
        assertSlice(plan, "Top at Y " + plan.layerY());
        pane.setMode(ViewMode.ELEVATION);
        plan.getActionMap().get("PAGE_UP").actionPerformed(null);
        assertSlice(plan, "Side at Z " + plan.sectionZ());
        plan.setSectionZ(plan.sectionZ() + 2);
        assertSlice(plan, "Side at Z " + plan.sectionZ());
      }
    });
  }

  private static void assertSlice(SchematicView slice, String start) {
    String description = slice.getAccessibleContext().getAccessibleDescription();
    assertTrue(description.startsWith(start), description);
  }

  @Test
  void theModeActionsSwitchThePaneWhetherOrNotItShows() throws Exception {
    onEdt(() -> {
      assertEquals(ViewMode.SCENE, view.view3dPane().mode());
      view.run("scene.mode-plan");
      assertEquals(ViewMode.PLAN, view.view3dPane().mode());
      view.run("scene.mode-elevation");
      assertEquals(ViewMode.ELEVATION, view.view3dPane().mode());
      view.run("scene.mode-render");
      assertEquals(ViewMode.RENDER, view.view3dPane().mode());
      view.run("scene.mode-profile");
      assertEquals(ViewMode.PROFILE, view.view3dPane().mode());
      view.run("scene.mode-3d");
      assertEquals(ViewMode.SCENE, view.view3dPane().mode());
      view.run("scene.mode-plan");
      var seeThrough = org.assemblyengine.studio.actions.Actions.get("scene.toggle-see-through");
      assertEquals("Show buried cells", view.actionName(seeThrough));
      view.run("scene.toggle-see-through");
      assertTrue(view.view3dPane().isSeeThrough());
      assertEquals("Hide buried cells", view.actionName(seeThrough));
      assertEquals(ViewMode.SCENE, view.view3dPane().mode());
      view.run("scene.toggle-see-through");
      assertFalse(view.view3dPane().isSeeThrough());
    });
  }

  @Test
  void seeThroughSelectionShowsItsCheckAndShowBuriedCellsTurnsItOff() throws Exception {
    onEdt(() -> {
      var id = "scene.see-through-selection";
      view.reveal("platform_deck");
      assertNull(view.unavailableReason(id));
      assertFalse(view.isActionSelected(id));
      view.run(id);
      assertTrue(view.isActionSelected(id));
      assertEquals("platform_deck", view.view3dPane().seeThroughElementChosen());
      var seeThrough = org.assemblyengine.studio.actions.Actions.get("scene.toggle-see-through");
      assertEquals("Hide buried cells", view.actionName(seeThrough));
      view.run("scene.toggle-see-through");
      assertFalse(view.isActionSelected(id));
      assertFalse(view.view3dPane().isSeeThrough());
    });
  }

  @Test
  void topShowsEveryRecordedLayer() throws Exception {
    onEdt(() -> {
      view.run("scene.mode-plan");
      var plan = view.view3dPane().sliceView();
      plan.setShown(SchematicView.Role.ADOPT, true);
      var schematic = recordedReference();
      schematic.setMode(SchematicView.Mode.PLAN);
      int checked = 0;
      for (int y = plan.yRange()[0]; y <= plan.yRange()[1]; y++) {
        plan.setLayerY(y);
        schematic.setLayerY(y);
        // Compare against the recording, not another accessor of the same view.
        assertEquals(describe(schematic.visible()), describe(plan.visible()), "layer " + y);
        if (!plan.visible().isEmpty()) checked++;
      }
      assertTrue(checked > 0, "some layer of the recording has cells");
    });
  }

  @Test
  void sideShowsEveryRecordedSection() throws Exception {
    onEdt(() -> {
      view.run("scene.mode-elevation");
      var section = view.view3dPane().sliceView();
      section.setShown(SchematicView.Role.ADOPT, true);
      var schematic = recordedReference();
      schematic.setMode(SchematicView.Mode.ELEVATION);
      int checked = 0;
      for (int z = section.zRange()[0]; z <= section.zRange()[1]; z++) {
        section.setSectionZ(z);
        schematic.setSectionZ(z);
        assertEquals(describe(schematic.visible()), describe(section.visible()), "section " + z);
        if (!section.visible().isEmpty()) checked++;
      }
      assertTrue(checked > 0, "some section of the recording has cells");
    });
  }

  private SchematicView recordedReference() {
    var data = view.previewData();
    var reference = new SchematicView();
    reference.setSite(
        PreviewTestHooks.snapshot(data).elements(),
        PreviewTestHooks.snapshot(data).cells(),
        PreviewTestHooks.overlaps(data));
    return reference;
  }

  @Test
  void clickingARunSelectsItsElementAndShowsItsSource() throws Exception {
    var found = new String[2];
    onEdt(() -> {
      view.run("scene.mode-plan");
      var plan = view.view3dPane().sliceView();
      // The first layer with two different elements, so the caret can be moved off the first.
      for (int y = plan.yRange()[0]; y <= plan.yRange()[1] && found[0] == null; y++) {
        plan.setLayerY(y);
        var names = plan.visible().stream().map(SchematicView.Mark::element).distinct().toList();
        if (names.size() >= 2) {
          found[0] = names.get(0);
          found[1] = names.get(1);
        }
      }
      assertNotNull(found[0], "the recording has a layer with two elements");
      view.reveal(found[0]);
      view.reveal(found[1]);
      var before = view.caretPlace();
      view.reveal(found[0]);
      var wanted = view.caretPlace();
      view.reveal(found[1]);
      assertEquals(before, view.caretPlace());
      assertNotEquals(before, wanted);

      // Click on the first element's run, found by moving over the view.
      var target = found[0];
      clickOn(plan, target);
      assertEquals(wanted, view.caretPlace());
      assertEquals(target, plan.selected());
    });
  }

  private void clickOn(SchematicView plan, String element) {
    var underMouse = new java.util.concurrent.atomic.AtomicReference<SchematicView.Pointer>();
    plan.onPointer(underMouse::set);
    plan.setSize(900, 560);
    layoutAll(plan);
    for (int y = 40; y < plan.getHeight(); y += 2) {
      for (int x = 60; x < plan.getWidth(); x += 2) {
        plan.dispatchEvent(mouse(plan, MouseEvent.MOUSE_MOVED, x, y));
        var pointer = underMouse.get();
        if (pointer != null && pointer.mark() != null && element.equals(pointer.mark().element())) {
          plan.dispatchEvent(mouse(plan, MouseEvent.MOUSE_PRESSED, x, y));
          plan.dispatchEvent(mouse(plan, MouseEvent.MOUSE_RELEASED, x, y));
          return;
        }
      }
    }
    throw new AssertionError("No run of " + element + " under the pointer.");
  }

  private static MouseEvent mouse(java.awt.Component source, int id, int x, int y) {
    return new MouseEvent(
        source, id, System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1);
  }

  @Test
  void showPlanInPreviewRevealsAHiddenPreviewWithTheSelectedPlan() throws Exception {
    var result = PlanInspection.inspect(site.root(), PLAN);
    onEdt(() -> {
      view.showInspectedPlan(PLAN, result);
      view.view3dPane().setMode(ViewMode.PLAN);
      var dock = view.dockHost();
      assertTrue(dock.toggleBottom());
      var id = "plan.show-in-preview";
      var action = org.assemblyengine.studio.actions.Actions.get(id);
      assertEquals("Show plan in preview", view.paletteActionName(action));
      // Frame selection frames elements only, so a selected plan alone gives it nothing to frame.
      assertEquals("Select an element to frame.", view.unavailableReason("view.show-selection"));
      assertNull(view.unavailableReason(id));
      // The plan's own Show in preview button, in the Plans pane, runs the command.
      var button = (AbstractButton) ExtensionUiFixture.named(view.planPane(), "showPlanInPreview");
      assertTrue(button.isEnabled());
      assertEquals(id, button.getClientProperty("studio.actionId"));
      button.doClick();
      assertFalse(dock.bottomExpanded());
      assertEquals(ViewMode.PLAN, view.view3dPane().mode());
      assertEquals("The plan is already in the preview.", view.unavailableReason(id));
      assertTrue(
          view.view3dPane().sliceView().visible().stream().anyMatch(m -> m.planCell() != null));
    });
  }

  @Test
  void aSelectedPlanReplacesTheDesignAndLeftAndRightSelectItsCells() throws Exception {
    var result = PlanInspection.inspect(site.root(), PLAN);
    onEdt(() -> {
      view.run("scene.mode-plan");
      view.showInspectedPlan(PLAN, result);
      var plan = view.view3dPane().sliceView();
      assertNull(plan.selectedPlanCell());
      assertNotNull(view.unavailableReason("scene.plan-cell-details"));
      var marks = plan.visible();
      assertFalse(marks.isEmpty(), "the plan's cells are drawn");
      assertTrue(marks.stream().allMatch(m -> m.planCell() != null));
      plan.getActionMap().get("RIGHT").actionPerformed(null);
      assertNotNull(plan.selectedPlanCell());
      assertEquals(marks.getFirst().planCell(), plan.selectedPlanCell());
      assertNull(view.unavailableReason("scene.plan-cell-details"));
      plan.getActionMap().get("LEFT").actionPerformed(null);
      assertNotNull(plan.selectedPlanCell());

      view.view3dPane().setMode(ViewMode.RENDER);
      assertNotNull(view.unavailableReason("scene.plan-cell-details"));
      view.view3dPane().setMode(ViewMode.ELEVATION);

      view.clearInspectedPlan();
      assertNull(plan.selectedPlanCell());
      assertNotNull(view.unavailableReason("scene.plan-cell-details"));
      view.view3dPane().setMode(ViewMode.PLAN);
      assertTrue(plan.visible().stream().allMatch(m -> m.planCell() == null));
    });
  }
}
