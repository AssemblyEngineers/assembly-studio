package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.junit.jupiter.api.Test;

/// What is out of view is named, with a way to it, and never chased.
class LiveCameraOutOfViewTest extends LiveCameraSupport {
  /// An element made since the site opened, such as by Move block or the agent, is placed where its
  /// design says, often out of the frame the builder holds. Nothing moves the camera to it, but the
  /// notice names it as new, with a button that frames it.
  @Test
  void aNewElementOutOfViewIsNamedAsNewWithAWayToIt() throws Exception {
    var fixture = fixture();
    var live = openWorkspace(Theme.DARK, fixture);
    var view = live.view();
    try {
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      layoutWindow(view);
      await(() -> edt(view.view3dPane()::cameraFramed));
      SwingUtilities.invokeAndWait(
          () -> view.view3dPane().moveTo(new Camera(400, 0, 400, AWAY_FROM_SITE, 0.5, 20)));
      var marker = Path.of("bay/marker.ae");
      Files.writeString(
          fixture.site().resolve(marker),
          """
          cells marker {
            box = { min = [2, -64, 2] max = [4, -64, 4] }
            block = "minecraft:stone"
          }
          """);
      live.engine().watchedFilesChanged();
      awaitReported(live, List.of("bay.marker"), List.of());
      revealMarker(live, marker);
      assertDistantMarkerHasShowAction(view);
      SwingUtilities.invokeAndWait(
          () -> view.view3dPane().moveTo(new Camera(400, 0, 400, AWAY_FROM_SITE, 0.5, 20)));
      await(
          () -> "The new element bay.marker is out of view".equals(outOfView(view)),
          () ->
              "No new element notice: "
                  + outOfView(view)
                  + " / "
                  + edt(view.view3dPane()::selectionOutOfView)
                  + " / "
                  + live.engine().elements().stream()
                      .filter(e -> e.name().equals("bay.marker"))
                      .findFirst()
                      .map(e -> String.valueOf(e.box()))
                      .orElse("none")
                  + " / "
                  + edt(view.view3dPane()::camera)
                  + " / "
                  + edt(() -> shownTexts(view.view3dPane())));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 6; pass++) layout(view);
      });
      ReviewScreenshotTest.shootEveryTheme("camera-new-element-out-of-view", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        var button = (AbstractButton) named(view.view3dPane(), "previewShowNewElements");
        assertEquals(View3dPane.SHOW_NEW_ELEMENT, button.getText());
        // The menu, palette and button agree on the singular action label.
        var command = Actions.get("view.show-new-elements");
        assertEquals(button.getText(), view.actionName(command));
        assertEquals(button.getText(), view.paletteActionName(command));
        click(view, button);
      });
      await(() -> outOfView(view) == null, () -> "Show the new element left the notice");
      // Once seen, it is an element like the others.
      SwingUtilities.invokeAndWait(
          () -> view.view3dPane().moveTo(new Camera(400, 0, 400, AWAY_FROM_SITE, 0.5, 20)));
      await(
          () -> outOfView(view) != null && !outOfView(view).startsWith("The new element"),
          () -> "Still new after it was shown: " + outOfView(view));
      // Grade was there when the site opened, so it is never new.
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      await(
          () -> outOfView(view) != null && !outOfView(view).startsWith("The new element"),
          () -> "Grade named new: " + outOfView(view));
      // An element the builder has seen is left alone however far away they take the camera.
      SwingUtilities.invokeAndWait(() -> view.reveal("bay.marker"));
      SwingUtilities.invokeAndWait(
          () -> view.view3dPane().moveTo(new Camera(3, -64, 3, 2, 0.5, 4000)));
      await(
          () -> outOfView(view) == null, () -> "A seen element named far away: " + outOfView(view));
    } finally {
      live.close();
    }
  }

  private static void revealMarker(Earthwork live, Path marker) throws Exception {
    var view = live.view();
    // The file list can lag behind the check. Repeating a reveal replaces its pending read.
    await(
        () ->
            edt(() -> {
              var editor = view.editorPanel();
              if (!live.model().designFiles().contains(marker)
                  || editor.opening()
                  || editor.isBusy()) return false;
              view.reveal("bay.marker");
              return true;
            }),
        () -> "The editor was not ready to reveal " + marker);
    await(
        () ->
            edt(() -> {
              var members = view.elementInspector().currentMembers();
              return members != null && members.members().element().name().equals("bay.marker");
            }),
        () -> "Marker was not selected: " + outOfView(view));
  }

  /// A repeated Move block and unselected agent additions each get a notice that frames them.
  @Test
  void everyMovedBlockAndTheAgentsNewElementsAreNamedAndShownFromFarAway() throws Exception {
    var fixture = fixture();
    var live = openWorkspace(Theme.DARK, fixture);
    var view = live.view();
    var far = new Camera(3, -64, 3, 2, 0.5, 4000);
    try {
      prepareMarkerMove(live, fixture);
      for (int move = 1; move <= 2; move++) {
        int which = move;
        moveTheMarkerFromFarAway(live, far, which);
        pressNotice(view, View3dPane.SHOW_NEW_ELEMENT);
        await(
            () -> edt(() -> view.view3dPane().camera().distance()) < 100,
            () -> "Show the new element left the camera at " + edt(view.view3dPane()::camera));
        await(
            () -> outOfView(view) == null,
            () -> "Move " + which + ": the shown element is still named: " + outOfView(view));
        if (which == 1) {
          // Undo puts the block back in site.ae, unsaved, ready to be moved a second time.
          var undone = edt(() -> view.editorPanel().replayDesign(false)).get(20, TimeUnit.SECONDS);
          assertEquals(Optional.empty(), undone);
          await(() -> !Files.exists(fixture.site().resolve("bay/marker.ae")));
          await(
              () ->
                  edt(() ->
                      named(view.view3dPane(), "designMessageAction") instanceof AbstractButton b
                          && b.getText().equals("Move block…")),
              () ->
                  "Undo left the repair offering "
                      + edt(() ->
                          named(view.view3dPane(), "designMessageAction")
                                  instanceof AbstractButton b
                              ? b.getText()
                              : "nothing"));
        }
      }

      SwingUtilities.invokeAndWait(() -> view.view3dPane().moveTo(far));
      openAgentPosts(view, fixture, true);
      awaitAgentPlan(live);
      keepAgentPosts(view);
      // Keep preserves the selection and reports the agent's unseen elements.
      assertEquals("bay.marker", edt(view::selectedElementForTest));
      await(
          () -> "2 new elements are too far away to see".equals(outOfView(view)),
          () -> "The agent's new elements were not named: " + outOfView(view));
      // Move the caret away from marker before clearing its selection so the plan stands alone.
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("bay/assembly.ae")));
      await(() -> edt(() -> view.caretPlace().startsWith("bay/assembly.ae:")));
      SwingUtilities.invokeAndWait(() -> view.selectElementForTest(null));
      await(
          () -> edt(view::selectedPlanId) != null && edt(view::selectedElementForTest) == null,
          () ->
              "Studio didn’t select the agent’s plan alone: "
                  + edt(view::selectedPlanId)
                  + " / "
                  + edt(view::selectedElementForTest));
      await(
          () -> "2 new elements are too far away to see".equals(outOfView(view)),
          () -> "The agent's new elements were not named with a plan selected: " + outOfView(view));
      showAgentPostsFromFarAway(view, far);
    } finally {
      live.close();
    }
  }

  /// Undo clears the moved block's notice even while the engine still holds its last good check.
  /// Keeping an agent proposal then counts only the agent's additions.
  @Test
  void undoOfMoveBlockEndsItsNoticeAndKeepCountsOnlyTheAgentsElements() throws Exception {
    var fixture = fixture();
    var live = openWorkspace(Theme.DARK, fixture);
    var view = live.view();
    var far = new Camera(3, -64, 3, 2, 0.5, 4000);
    try {
      prepareMarkerMove(live, fixture);
      moveTheMarkerFromFarAway(live, far, 1);
      SwingUtilities.invokeAndWait(() -> {
        JMenu viewMenu = null;
        var bar = MenuBars.build(view);
        for (int i = 0; i < bar.getMenuCount(); i++)
          if ("View".equals(bar.getMenu(i).getText())) viewMenu = bar.getMenu(i);
        assertNotNull(viewMenu);
        JMenu preview = null;
        for (var part : viewMenu.getMenuComponents())
          if (part instanceof JMenu child && "Preview".equals(child.getText())) preview = child;
        assertNotNull(preview);
        for (var listener : preview.getMenuListeners())
          listener.menuSelected(new MenuEvent(preview));
        var item = find(preview.getPopupMenu(), JMenuItem.class, "view.show-new-elements");
        assertNotNull(item);
        assertEquals(
            View3dPane.SHOW_NEW_ELEMENT,
            item.getText(),
            "The View menu named the command for more than one");
      });
      var undone = edt(() -> view.editorPanel().replayDesign(false)).get(20, TimeUnit.SECONDS);
      assertEquals(Optional.empty(), undone);
      await(() -> !Files.exists(fixture.site().resolve("bay/marker.ae")));
      await(
          () -> outOfView(view) == null,
          () ->
              "Undo left the notice for a block that is gone: "
                  + outOfView(view)
                  + " / elements "
                  + live.engine().elements().stream().map(e -> e.name() + "@" + e.path()).toList()
                  + " / current "
                  + live.engine().designCurrent());

      // Redo puts back an element the builder already saw, so it stays out of the notice.
      var redone = edt(() -> view.editorPanel().replayDesign(true)).get(20, TimeUnit.SECONDS);
      assertEquals(Optional.empty(), redone);
      awaitReported(live, List.of("bay.grade", "bay.marker"), List.of());
      var saved = new CompletableFuture<EditorPanel.SaveOutcome>();
      SwingUtilities.invokeAndWait(() -> view.editorPanel().saveAll(saved::complete));
      assertNull(saved.get(20, TimeUnit.SECONDS).error(), "the design was not saved");
      await(() -> !edt(() -> view.editorPanel().isBusy()));
      awaitReported(live, List.of("bay.grade", "bay.marker"), List.of());
      assertNull(outOfView(view), "Redo named the block again");

      openAgentPosts(view, fixture, false);
      keepAgentPosts(view);
      await(
          () -> "2 new elements are too far away to see".equals(outOfView(view)),
          () -> "Keep did not name only the agent’s 2 elements: " + outOfView(view));
    } finally {
      live.close();
    }
  }

  /// Repairing a file the engine could not read at open or renaming an existing element preserves
  /// its identity for new-element notices.
  @Test
  void elementsThereAtOpenAreNotNewAfterAFileInErrorIsFixedOrOneIsRenamed() throws Exception {
    var fixture = fixture();
    var site = fixture.site();
    var design = FixtureSite.inAssembly(site, "grade.ae");
    var grade = Files.readString(design);
    Files.writeString(design, grade + "\ncells broken {\n");
    Files.writeString(FixtureSite.inAssembly(site, "marker.ae"), MARKER.strip() + "\n");
    var live =
        openWorkspace(
            Theme.DARK,
            fixture,
            engine ->
                engine.diagnostics().stream()
                    .anyMatch(d -> d.error() && d.file().endsWith("grade.ae")));
    var view = live.view();
    var far = new Camera(3, -64, 3, 2, 0.5, 4000);
    try {
      layoutWindow(view);
      SwingUtilities.invokeAndWait(() -> view.view3dPane().moveTo(far));
      // The builder fixes grade.ae: its elements were there all along.
      Files.writeString(site.resolve("bay/grade.ae"), grade);
      awaitReported(live, List.of("bay.grade", "bay.marker"), List.of());
      // The builder renames marker: it is the same element.
      Files.writeString(
          site.resolve("bay/marker.ae"), MARKER.strip().replace("marker", "beacon") + "\n");
      awaitReported(live, List.of("bay.grade", "bay.beacon"), List.of("bay.marker"));
      assertNull(outOfView(view), "an element that was there before is named as new");
      // Only an element that was not there before is new.
      Files.writeString(
          site.resolve("bay/posts.ae"),
          """
          cells east_post {
            box = { min = [12, -64, 2] max = [12, -62, 2] }
            block = "minecraft:stone"
          }
          """);
      await(
          () -> "The new element bay.east_post is too far away to see".equals(outOfView(view)),
          () -> "Not only the new element was named: " + outOfView(view));
      // A new element written where a deleted one started, as the agent writes one in place of a
      // block, is new: it is not the same thing renamed.
      Files.writeString(
          site.resolve("bay/marker.ae"),
          """
          cells tower {
            box = { min = [2, -64, 2] max = [2, -60, 2] }
            block = "minecraft:stone"
          }
          """);
      awaitReported(live, List.of("bay.grade", "bay.tower"), List.of("bay.beacon"));
      await(
          () -> "2 new elements are too far away to see".equals(outOfView(view)),
          () -> "The element written in place of another was not named new: " + outOfView(view));
    } finally {
      live.close();
    }
  }

  /// Panning off site preserves the builder's camera until Fit to site brings the site back.
  @Test
  void aViewTakenOffTheSiteSaysSoAndFitsTheSiteBack() throws Exception {
    var live = openWorkspace(Theme.DARK, fixture());
    var view = live.view();
    try {
      layoutWindow(view);
      await(() -> edt(view.view3dPane()::cameraFramed));
      assertNull(outOfView(view), "the site is in view when it opens");
      var away = new Camera(1000, -64, 1000, AWAY_FROM_SITE, 0.5, 100);
      SwingUtilities.invokeAndWait(() -> view.view3dPane().moveTo(away));
      await(
          () -> edt(() -> siteOutOfViewShown(view)),
          () ->
              "Nothing said the site was out of view: "
                  + edt(() -> shownTexts(view.view3dPane()))
                  + " / "
                  + edt(view.view3dPane()::camera));
      assertEquals(away, edt(view.view3dPane()::camera), "nothing moved the camera back");
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 6; pass++) layout(view);
      });
      ReviewScreenshotTest.shootEveryTheme("camera-site-out-of-view", view, WINDOW);
      // The empty view offers Fit to site while the status row keeps the camera distance.
      assertFalse(
          edt(() ->
              named(view.view3dPane(), "previewOutOfView") instanceof JTextArea row
                  && shownIn(view.view3dPane(), row)),
          "The row under the view says it as well");
      var fit = (AbstractButton) edt(() -> named(view.view3dPane(), "previewFitToSite"));
      assertEquals("view.zoom-reset", edt(() -> fit.getClientProperty("studio.actionId")));
      assertEquals("Fit to site", edt(fit::getText));
      await(
          () ->
              edt(() -> {
                for (int pass = 0; pass < 3; pass++) layout(view);
                return clickIfReady(view, fit);
              }),
          () -> "Fit to site could not be clicked");
      await(
          () -> !edt(() -> siteOutOfViewShown(view)) && outOfView(view) == null,
          () ->
              "Fit to site left the notice: "
                  + outOfView(view)
                  + " / "
                  + edt(() -> siteOutOfViewShown(view))
                  + " / "
                  + edt(view.view3dPane()::camera));
      assertTrue(
          edt(() ->
              Math.hypot(view.view3dPane().camera().x() - 8, view.view3dPane().camera().z() - 8))
              < 64);
    } finally {
      live.close();
    }
  }

  @Test
  void aSelectionOutOfViewIsSaidAndNeverChased() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION, ViewMode.SCENE)) {
        show(view, mode);
        var area = new ShapeId("areas", 0, "box");
        pickMember(live, area);
        assertNull(outOfView(view), "In sight in " + mode + ": " + outOfView(view));
        // The builder looks somewhere else.
        SwingUtilities.invokeAndWait(() -> {
          if (mode == ViewMode.SCENE)
            view.view3dPane()
                .moveTo(
                    new org.assemblyengine.studio.view3d.Camera(
                        400, 0, 400, AWAY_FROM_SITE, 0.5, 20));
          else view.view3dPane().sliceView().panBy(5000, 0);
        });
        var panned = frame(view);
        await(
            () -> "Area 1 is out of view".equals(outOfView(view)),
            () -> "No notice in " + mode + ": " + edt(() -> previewState(view)));
        // Another shape is named for what it is.
        pickMember(live, new ShapeId("pads", 0, "box"));
        await(
            () -> "Pad 1 is out of view".equals(outOfView(view)),
            () -> "Pad 1 in " + mode + ": " + outOfView(view));
        pickMember(live, area);
        await(
            () -> "Area 1 is out of view".equals(outOfView(view)),
            () -> "Selecting Area 1 again in " + mode + ": " + outOfView(view));
        SwingUtilities.invokeAndWait(() -> layoutWorkspace(view));
        frame(view).assertSame(panned, "Changing the selection out of view in " + mode);
        ReviewScreenshotTest.shootEveryTheme(
            "camera-out-of-view-" + mode.name().toLowerCase(), view, WINDOW);
        var away = frame(view);
        // Selecting moved nothing; only Show in view does, from the notice's own button.
        SwingUtilities.invokeAndWait(() -> {
          var button = named(view.view3dPane(), "previewShowSelection");
          assertNotNull(button);
          assertNull(view.unavailableReason("view.show-selection"), "The notice has an action");
          click(view, button);
        });
        await(() -> outOfView(view) == null, () -> "Show in view left the notice in " + mode);
        var shown = frame(view);
        assertNotEquals(
            away.pixels().get(0)[0], shown.pixels().get(0)[0], "Show in view moved " + mode);
        if (mode != ViewMode.SCENE)
          SwingUtilities.invokeAndWait(() -> {
            var slice = view.view3dPane().sliceView();
            for (var pixel : shown.pixels().subList(0, 2))
              assertTrue(slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]));
          });
        holds(view, shown, "After Show in view in " + mode);
        if (mode == ViewMode.SCENE) revealsWhatACutawayHides(view);
        // Out again, then back by the builder's own pan: the notice clears when it is in view.
        if (mode != ViewMode.SCENE) {
          SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().panBy(5000, 0));
          await(() -> outOfView(view) != null, () -> "No notice again in " + mode);
          SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().panBy(-5000, 0));
          await(() -> outOfView(view) == null, () -> "The notice stayed in " + mode);
        }
      }
    } finally {
      live.close();
    }
  }
}
