package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.JSlider;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.schematic.SchematicView.Role;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.PaneContent;
import org.junit.jupiter.api.Test;

class SlicePaneControlsTest {
  private static SliceSource source() {
    return source(new SliceSource.Extent(0, 8, 3, 12, 8, 3));
  }

  private static SliceSource source(SliceSource.Extent extent) {
    return new SliceSource() {
      public Slice slice(Plane plane, int at, int limit) {
        var runs = new ArrayList<CellRun>();
        for (var kind : CellRun.Kind.values())
          runs.add(new CellRun(kind.ordinal() * 3, 8, 3, 1, kind, List.of("floor"), "stone"));
        return new Slice(runs, false);
      }

      public Optional<Extent> extent() {
        return Optional.of(extent);
      }

      public int nearest(Plane plane, int middle) {
        return plane == Plane.LAYER ? 8 : 3;
      }

      public void onChange(Runnable listener) {}
    };
  }

  /// A design with blocks to place in the slice and held cells somewhere else.
  private static SliceSource placingOnlyHere() {
    return placingOnlyHere(false, false);
  }

  private static SliceSource placingOnlyHere(boolean truncated, boolean loading) {
    return new SliceSource() {
      public boolean loading() {
        return loading;
      }

      public Slice slice(Plane plane, int at, int limit) {
        var run = new CellRun(0, 8, 3, 4, CellRun.Kind.WRITE, List.of("floor"), "stone");
        return new Slice(List.of(run), truncated);
      }

      public Set<CellRun.Kind> kinds() {
        return Set.of(CellRun.Kind.WRITE, CellRun.Kind.HELD);
      }

      public Optional<Extent> extent() {
        return Optional.of(new Extent(0, 8, 3, 12, 9, 3));
      }

      public int nearest(Plane plane, int middle) {
        return plane == Plane.LAYER ? 8 : 3;
      }

      public void onChange(Runnable listener) {}
    };
  }

  /// The role items of the menu Top opens. The view's package keeps the menu to itself.
  private static List<String> roleItems(SlicePane pane) {
    try {
      var menuAt = SchematicView.class.getDeclaredMethod("menuAt", int.class, int.class);
      menuAt.setAccessible(true);
      var menu = (JPopupMenu) menuAt.invoke(pane.view(), 60, 40);
      return Arrays.stream(menu.getComponents())
          .filter(JCheckBoxMenuItem.class::isInstance)
          .map(item -> ((JCheckBoxMenuItem) item).getText())
          .toList();
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void theMenuListsTheRolesOfTheDesignNotOnlyOfTheSlice() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new SlicePane(ignored -> {}, ignored -> {});
      try {
        pane.useSource(placingOnlyHere());
        pane.enter(Mode.PLAN, 8, 3);
        assertEquals(
            List.of(
                "Show blocks to place", "Show cells the engine left alone (none in this layer)"),
            roleItems(pane));
        assertEquals("Cells the engine left alone", box(pane, "previewRole.held").getText());

        var lost = new CellRun(1, 9, 3, 2, CellRun.Kind.TAKEN, List.of("floor"), "stone");
        pane.useTaken(List.of(lost), false);
        assertTrue(
            roleItems(pane).contains("Show cells lost to a later element (none in this layer)"),
            roleItems(pane).toString());

        pane.showConflict("floor", List.of(new Run(20, 3, 0, 2, "conflict", "stone")));
        pane.enter(Mode.PLAN, 8, 3);
        assertTrue(
            roleItems(pane).contains("Show cells in conflict (none in this layer)"),
            roleItems(pane).toString());

        // A plan's cells are all held by the view, so the design behind it adds no role.
        pane.showPlan(List.of());
        assertEquals(List.of(), roleItems(pane));
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void theMenuSaysNoneOnlyOfALayerItHoldsWhole() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var unknown = List.of("Show blocks to place", "Show cells the engine left alone");
      var pane = new SlicePane(ignored -> {}, ignored -> {});
      try {
        pane.useSource(placingOnlyHere(true, false));
        pane.enter(Mode.PLAN, 8, 3);
        assertEquals(unknown, roleItems(pane), "a layer cut off at the limit");

        pane.useSource(placingOnlyHere(false, true));
        pane.enter(Mode.PLAN, 8, 3);
        assertEquals(unknown, roleItems(pane), "a layer still being read");

        pane.useSource(placingOnlyHere());
        pane.enter(Mode.PLAN, 8, 3);
        assertEquals(
            "Show cells the engine left alone (none in this layer)", roleItems(pane).get(1));

        pane.useTaken(List.of(), true);
        assertEquals(unknown, roleItems(pane), "lost cells cut off at their limit");
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void firstTopLayerUsesTheWorkHeightWhenOutlinesArriveBeforeCells() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new SlicePane(ignored -> {}, ignored -> {});
      try {
        var outlines = new OutlineLayer();
        outlines.siteBounds(OutlineFramingTest.SITE);
        pane.outlines(outlines, () -> {});
        outlines.use(OutlineFramingTest.fixtureDeclarations());
        pane.outlinesChanged();
        pane.enter(Mode.PLAN);
        assertEquals(-60, pane.view().layerY());

        // Once the builder moves the cut, late arrivals must leave it alone.
        pane.view().setLayerY(-57);
        pane.useSource(source());
        assertEquals(-57, pane.view().layerY());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void lostCellsCutShortAreReportedInTheSliceNote() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var notes = new java.util.ArrayList<String>();
      var pane = new SlicePane(notes::add, ignored -> {});
      try {
        pane.useSource(source());
        pane.enter(Mode.PLAN, 8, 3);
        pane.useTaken(List.of(), true);
        assertTrue(notes.getLast().contains("lost to a later element"), notes.toString());
        assertTrue(notes.getLast().contains("4,096"), notes.getLast());
        pane.useTaken(List.of(), false);
        assertEquals("", notes.getLast());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void resettingFiltersRestoresDefaultsIncludingTheLayerBelow() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new SlicePane(ignored -> {}, ignored -> {});
      var outlines = new OutlineLayer();
      pane.outlines(
          outlines,
          () -> {
            outlines.toggle();
            pane.outlinesChanged();
          });
      try {
        pane.useSource(source());
        pane.enter(Mode.PLAN, 8, 3);
        for (var role : Role.values()) {
          pane.view().setShown(role, role == Role.ADOPT || role == Role.HELD);
        }
        pane.view().setLayerBelow(false);
        option(pane.visibilityOptions(), "previewOutlines").doClick(0);
        assertFalse(outlines.shown());
        ((JCheckBox) option(pane.visibilityOptions(), "previewWorld")).doClick();
        option(pane.visibilityOptions(), "previewResetFilters").doClick();
        assertTrue(option(pane.visibilityOptions(), "previewWorld").isSelected());
        assertTrue(outlines.shown());
        assertTrue(pane.view().layerBelow());
        for (var role : Role.values()) {
          boolean expected = role != Role.ADOPT && role != Role.HELD;
          assertEquals(expected, box(pane, "previewRole." + role.label()).isSelected());
          assertEquals(expected, pane.view().isShown(role));
        }
        assertFalse(pane.view().visible().isEmpty());
      } finally {
        pane.close();
      }
    });
  }

  private static javax.swing.JButton button(Container root, String text) {
    for (var child : root.getComponents()) {
      if (child instanceof javax.swing.JButton button && text.equals(button.getText()))
        return button;
      if (child instanceof Container nested) {
        var found = button(nested, text);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void visibleRoleFiltersFollowBothModesAndViewChanges() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new SlicePane(ignored -> {}, ignored -> {});
      pane.useSource(source());
      for (var mode : Mode.values()) {
        pane.enter(mode, 8, 3);
        for (var role : Role.values()) {
          var box = box(pane, "previewRole." + role.label());
          assertTrue(box.isVisible());
          assertEquals(
              role != Role.ADOPT && role != Role.HELD || mode == Mode.ELEVATION, box.isSelected());
          pane.view().setShown(role, true);
          assertTrue(box.getAccessibleContext().getAccessibleName().startsWith("Show "));
          assertTrue(pane.view().visible().stream().anyMatch(mark -> mark.role() == role));
          box.doClick();
          assertFalse(pane.view().isShown(role));
          assertTrue(pane.view().visible().stream().noneMatch(mark -> mark.role() == role));
          pane.view().setShown(role, true);
          assertTrue(box.isSelected());
        }
      }
      pane.close();
    });
  }

  @Test
  void historicalPlansKeepTheAdoptRoleDiscoverable() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new SlicePane(ignored -> {}, ignored -> {});
      try {
        pane.showPlan(List.of());
        pane.enter(Mode.PLAN, 0, 0);
        var adopt = box(pane, "previewRole.adopt");
        assertEquals("Blocks taken over from the world", adopt.getText());
        assertEquals(
            "Show blocks taken over from the world",
            adopt.getAccessibleContext().getAccessibleName());
        assertTrue(adopt.getToolTipText().contains("keeps the existing block"));
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void planRecoveryUsesTheRevisionsCellsAtTheCoordinateLimit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new SlicePane(ignored -> {}, ignored -> {});
      try {
        int end = Integer.MAX_VALUE;
        var start = writeAtSection(end - 4);
        var removed = writeAtSection(end - 1);
        var last = writeAtSection(end);
        pane.enter(Mode.ELEVATION);
        pane.showPlan(List.of(start, removed, last));
        var row = (SliceCutBar) pane.getComponent(0);
        var slider = (JSlider) row.getComponent(1);
        slider.setValue(removed.z());

        pane.showPlan(List.of(start, last));
        assertEquals(removed.z(), slider.getValue());
        assertEquals(start.z(), slider.getMinimum());
        assertEquals(end, slider.getMaximum());
        assertTrue(pane.view().visible().isEmpty());
        var jump = button(pane, "Jump to Z " + end);
        assertNotNull(jump);
        jump.doClick(0);
        assertEquals(end, slider.getValue());
        assertEquals(last, pane.view().visible().getFirst().planCell());

        pane.showPlan(List.of());
        assertEquals(0, slider.getValue());
        assertFalse(pane.hasNearestChangedLayer());
        assertTrue(pane.view().visible().isEmpty());
      } finally {
        pane.close();
      }
    });
  }

  private static PlanCells.Cell writeAtSection(int z) {
    return new PlanCells.Cell(
        0, 0, z, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, null);
  }

  @Test
  void previewModeControlsFitInsideNarrowPanes() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (var theme : Theme.values()) {
        StudioTheme.install(theme);
        var pane = new View3dPane(new TestScene(), ignored -> {});
        try {
          for (int width : new int[] {200, 239, 430}) {
            pane.setSize(width, 480);
            layout(pane);
            layout(pane);
            var bar =
                (Container)
                    ((java.awt.BorderLayout) pane.getLayout())
                        .getLayoutComponent(java.awt.BorderLayout.NORTH);
            for (var child : bar.getComponents()) {
              if (child.isVisible() && child instanceof javax.swing.AbstractButton) {
                assertTrue(child.getY() + child.getHeight() <= bar.getHeight());
                assertTrue(child.getX() + child.getWidth() <= bar.getWidth());
              }
            }
          }
        } finally {
          pane.close();
        }
      }
    });
  }

  @Test
  void sliderAndKeyboardAccessibleVisibilityMenuStayInOneRowInEveryTheme() throws Exception {
    for (var theme : Theme.values()) {
      var images = new java.util.LinkedHashMap<String, BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var pane = new SlicePane(ignored -> {}, ignored -> {});
        pane.useSource(source());
        for (var mode : Mode.values()) {
          pane.enter(mode, 8, 3);
          int wide = checkSliceRow(pane, mode, 480, images);
          int narrow = checkSliceRow(pane, mode, 300, images);
          assertTrue(wide > narrow, "The slider takes extra width");
        }
        pane.close();
      });
      for (var image : images.entrySet())
        View3dPaneTest.write(image.getValue(), image.getKey() + "-" + theme.id());
    }
  }

  @Test
  void narrowCutRetainsExactValuesAndBothWaysToAdjust() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (var theme : Theme.values()) {
        StudioTheme.install(theme);
        var pane = new SlicePane(ignored -> {}, ignored -> {});
        try {
          pane.useSource(
              source(new SliceSource.Extent(0, Integer.MIN_VALUE, Integer.MIN_VALUE, 12, 8, 3)));
          checkCutAtNarrowAndWideWidths(pane, Mode.PLAN);
          checkCutAtNarrowAndWideWidths(pane, Mode.ELEVATION);
        } finally {
          pane.close();
        }
      }
    });
  }

  private static void checkCutAtNarrowAndWideWidths(SlicePane pane, Mode mode) {
    pane.enter(mode, 8, 3);
    // The labeled rail leaves this width in a 250 px Preview.
    pane.setSize(148, 320);
    setCut(pane, mode, Integer.MIN_VALUE);
    layout(pane);
    var row = (SliceCutBar) pane.getComponent(0);
    var adjust = (JComponent) row.getComponent(3);
    var slider = (JSlider) row.getComponent(1);
    var layers = (JButton) row.getComponent(4);
    assertTrue(adjust.isVisible());
    assertFalse(slider.isVisible());
    assertEquals("", layers.getText());
    assertEquals("Show or hide slice layers", layers.getAccessibleContext().getAccessibleName());
    assertTrue(layers.isFocusable());
    assertTrue(adjust.getWidth() >= adjust.getPreferredSize().width, adjust.getBounds().toString());
    assertTrue(adjust.isFocusable());
    assertContained(adjust, pane);
    var drawing = pane.view().drawingBounds();

    press(adjust, "RIGHT");
    assertEquals(Integer.MIN_VALUE + 1, cut(pane, mode));
    press(adjust, "LEFT");
    assertEquals(Integer.MIN_VALUE, cut(pane, mode));
    press(adjust, "LEFT");
    assertEquals(Integer.MIN_VALUE, cut(pane, mode));
    assertEquals(drawing, pane.view().drawingBounds());

    setCut(pane, mode, Integer.MAX_VALUE);
    layout(pane);
    assertTrue(adjust.isVisible());
    assertTrue(adjust.getWidth() >= adjust.getPreferredSize().width);
    assertEquals(drawing, pane.view().drawingBounds());

    pane.setSize(320, 320);
    layout(pane);
    assertFalse(adjust.isVisible());
    assertTrue(slider.isVisible());
    assertEquals(Integer.MAX_VALUE, slider.getValue());
    assertTrue(slider.getWidth() >= slider.getMinimumSize().width);
    var value = (JLabel) row.getComponent(2);
    assertEquals(Integer.toString(Integer.MAX_VALUE), value.getText());
    assertTrue(value.getWidth() >= value.getPreferredSize().width);
    assertEquals(drawing.y, pane.view().drawingBounds().y);
  }

  @Test
  void theInlineTrackStaysPutAcrossDigitBoundariesAndRespondsToTheMouse() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new SlicePane(ignored -> {}, ignored -> {});
      try {
        pane.useSource(source(new SliceSource.Extent(0, 0, 3, 12, 80, 3)));
        pane.enter(Mode.PLAN, 9, 3);
        pane.setSize(218, 320);
        layout(pane);
        var row = (SliceCutBar) pane.getComponent(0);
        var slider = (JSlider) row.getComponent(1);
        assertTrue(slider.isVisible());
        assertEquals(new Rectangle(slider.getSize()), slider.getVisibleRect());
        var track = slider.getBounds();
        press(slider, "RIGHT");
        assertEquals(10, pane.view().layerY());
        layout(pane);
        assertEquals(track, slider.getBounds());
        clickTrack(slider, slider.getWidth() - 1);
        assertTrue(pane.view().layerY() > 10);
        press(slider, "HOME");
        assertEquals(slider.getMinimum(), pane.view().layerY());
        layout(pane);
        assertEquals(track, slider.getBounds());
      } finally {
        pane.close();
      }
    });
  }

  private static void clickTrack(JSlider slider, int x) {
    int y = slider.getHeight() / 2;
    slider.dispatchEvent(
        new MouseEvent(slider, MouseEvent.MOUSE_PRESSED, 0, 0, x, y, 1, false, MouseEvent.BUTTON1));
    slider.dispatchEvent(
        new MouseEvent(
            slider, MouseEvent.MOUSE_RELEASED, 0, 0, x, y, 1, false, MouseEvent.BUTTON1));
  }

  private static void press(JComponent control, String key) {
    var binding = control.getInputMap().get(KeyStroke.getKeyStroke(key));
    assertNotNull(binding, key);
    control.getActionMap().get(binding).actionPerformed(new ActionEvent(control, 0, key));
  }

  private static int cut(SlicePane pane, Mode mode) {
    return mode == Mode.PLAN ? pane.view().layerY() : pane.view().sectionZ();
  }

  private static void setCut(SlicePane pane, Mode mode, int at) {
    if (mode == Mode.PLAN) pane.view().setLayerY(at);
    else pane.view().setSectionZ(at);
  }

  @Test
  void showPopoverInEachTheme() throws Exception {
    for (var theme : Theme.values()) {
      var image = new java.awt.image.BufferedImage[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var pane = new SlicePane(ignored -> {}, ignored -> {});
        try {
          pane.useSource(source());
          pane.enter(Mode.PLAN, 8, 3);
          var popover = pane.visibilityOptions();
          popover.setSize(popover.getPreferredSize());
          layout(popover);
          image[0] =
              new java.awt.image.BufferedImage(
                  popover.getWidth(),
                  popover.getHeight(),
                  java.awt.image.BufferedImage.TYPE_INT_ARGB);
          var g = image[0].createGraphics();
          try {
            popover.printAll(g);
          } finally {
            g.dispose();
          }
        } finally {
          pane.close();
        }
      });
      View3dPaneTest.write(image[0], "preview-show-" + theme.id());
    }
  }

  @Test
  void sceneShowUsesCheckedActionsAndSliceOptionsDispatchRegisteredIds() throws Exception {
    var layerIds =
        List.of(
            "scene.toggle-world",
            "scene.toggle-design",
            "scene.toggle-plan",
            "scene.toggle-findings",
            "scene.toggle-outlines");
    var layerNames = List.of("World", "Design", "Plan changes", "Finding markers", "Outlines");
    for (var theme : Theme.values()) {
      var image = new BufferedImage[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var pane = new View3dPane(new TestScene(), ignored -> {});
        var selected = new java.util.HashSet<>(List.of(layerIds.get(1), layerIds.get(4)));
        var runs = new ArrayList<String>();
        try {
          pane.attachActions(
              new ActionContext() {
                public void run(String id) {
                  runs.add(id);
                  if (id.startsWith("slice.")) {
                    pane.runSliceFilter(id);
                  } else if (!selected.remove(id)) {
                    selected.add(id);
                  }
                }

                public String commandLine(String id) {
                  return null;
                }

                public void status(String text) {}

                public String unavailableReason(String id) {
                  return id.equals(layerIds.getFirst()) ? "No world loaded." : null;
                }

                public boolean isActionSelected(String id) {
                  return selected.contains(id);
                }
              });
          var menu = pane.sceneVisibilityMenu();
          assertEquals(layerIds.size() + 2, menu.getComponentCount());
          var archive =
              assertInstanceOf(javax.swing.JMenuItem.class, menu.getComponent(layerIds.size() + 1));
          assertEquals("scene.choose-assets", archive.getClientProperty("studio.actionId"));
          assertEquals("Choose asset archive…", archive.getText());
          for (int i = 0; i < layerIds.size(); i++) {
            var layer = assertInstanceOf(javax.swing.JCheckBoxMenuItem.class, menu.getComponent(i));
            assertEquals(layerNames.get(i), layer.getText());
            assertEquals(layerIds.get(i), layer.getClientProperty("studio.actionId"));
            assertEquals(selected.contains(layerIds.get(i)), layer.isSelected());
          }
          assertFalse(menu.getComponent(0).isEnabled());
          ((AbstractButton) menu.getComponent(1)).doClick(0);
          assertFalse(((AbstractButton) pane.sceneVisibilityMenu().getComponent(1)).isSelected());
          pane.setMode(ViewMode.PLAN);
          var option =
              option(pane.slicePane().visibilityOptions(), "previewRole." + Role.WRITE.label());
          option.doClick(0);
          assertFalse(pane.sliceView().isShown(Role.WRITE));
          var reset = option(pane.slicePane().visibilityOptions(), "previewResetFilters");
          reset.doClick(0);
          assertTrue(pane.sliceView().isShown(Role.WRITE));
          assertEquals(
              List.of("scene.toggle-design", "slice.toggle-write", "slice.reset-filters"), runs);
          menu.setSize(menu.getPreferredSize());
          layout(menu);
          image[0] =
              new BufferedImage(menu.getWidth(), menu.getHeight(), BufferedImage.TYPE_INT_ARGB);
          var graphics = image[0].createGraphics();
          try {
            menu.printAll(graphics);
          } finally {
            graphics.dispose();
          }
        } finally {
          pane.close();
        }
      });
      View3dPaneTest.write(image[0], "preview-scene-show-" + theme.id());
    }
  }

  @Test
  void conflictRevealKeepsDesignAndReenablesItsVisibleFilterWithoutASource() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new SlicePane(ignored -> {}, ignored -> {});
      pane.useSource(source());
      pane.enter(Mode.ELEVATION, 8, 3);
      pane.view().setShown(Role.CONFLICT, false);
      var conflict = new Run(8, 3, 1, 1, "conflict", "two structure parts");
      assertEquals(SchematicView.RevealResult.SHOWN, pane.showConflict("a", List.of(conflict)));
      assertEquals(Mode.PLAN, pane.view().mode());
      assertEquals(8, pane.view().layerY());
      assertEquals("a", pane.view().selected());
      assertTrue(box(pane, "previewRole.conflict").isSelected());
      assertTrue(pane.view().visible().stream().anyMatch(mark -> mark.role() == Role.WRITE));
      assertTrue(pane.view().visible().stream().anyMatch(mark -> mark.element().equals("a")));
      pane.useSource(null);
      assertEquals(SchematicView.RevealResult.SHOWN, pane.showConflict("a", List.of(conflict)));
      assertFalse(pane.showsEmpty());
      assertEquals(SchematicView.RevealResult.NOT_FOUND, pane.showConflict("missing", List.of()));
      assertEquals("a", pane.view().selected());
      pane.close();
      assertEquals(
          SchematicView.RevealResult.UNAVAILABLE, pane.showConflict("a", List.of(conflict)));
    });
  }

  @Test
  void zoomKeyboardRechecksAvailabilityBeforeDispatch() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new SlicePane(ignored -> {}, ignored -> {});
      pane.useSource(source());
      var blocked = new boolean[] {true};
      var runs = new ArrayList<String>();
      var status = new String[1];
      pane.view()
          .bindActions(
              new ActionContext() {
                public void run(String id) {
                  runs.add(id);
                }

                public String commandLine(String id) {
                  return null;
                }

                public void status(String text) {
                  status[0] = text;
                }

                public String unavailableReason(String id) {
                  return blocked[0] ? "Unavailable" : null;
                }
              });
      pane.view().getActionMap().get("EQUALS").actionPerformed(null);
      assertTrue(runs.isEmpty());
      assertEquals("Unavailable", status[0]);
      blocked[0] = false;
      pane.view().getActionMap().get("EQUALS").actionPerformed(null);
      assertEquals(List.of("view.zoom-in"), runs);
      blocked[0] = true;
      pane.view().getActionMap().get("MINUS").actionPerformed(null);
      pane.view().getActionMap().get("0").actionPerformed(null);
      assertEquals(List.of("view.zoom-in"), runs);
      pane.close();
    });
  }

  private static JCheckBox box(SlicePane pane, String name) {
    return (JCheckBox) option(pane.visibilityOptions(), name);
  }

  private static AbstractButton option(Container parent, String name) {
    for (var item : parent.getComponents()) {
      if (item instanceof AbstractButton button && name.equals(button.getName())) return button;
      if (item instanceof Container nested) {
        var found = option(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static int checkSliceRow(
      SlicePane pane, Mode mode, int width, java.util.Map<String, BufferedImage> images) {
    pane.setSize(width, 320);
    layout(pane);
    var row = (SliceCutBar) pane.getComponent(0);
    var axis = (JLabel) row.getComponent(0);
    var slider = (JSlider) axis.getLabelFor();
    var show = button(pane, "Layers");
    assertTrue(show.isFocusable());
    assertContained(show, pane);
    assertEquals("Show or hide slice layers", show.getAccessibleContext().getAccessibleName());
    assertNotNull(option(pane.visibilityOptions(), "previewWorld"));
    var start = SwingUtilities.convertPoint(axis, 0, 0, pane);
    var end = SwingUtilities.convertPoint(show, show.getWidth(), 0, pane);
    assertEquals(PaneContent.inset(), start.x);
    assertEquals(width - PaneContent.inset(), end.x);
    for (JComponent item : new JComponent[] {axis, slider, show}) {
      var center = SwingUtilities.convertPoint(item, 0, item.getHeight() / 2, row);
      assertEquals(row.getHeight() / 2, center.y);
    }
    var image = new BufferedImage(width, pane.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      pane.printAll(g);
    } finally {
      g.dispose();
    }
    int y = row.getY() + row.getHeight() / 2;
    int color = StudioTheme.color("surface-header").getRGB();
    assertEquals(color, image.getRGB(0, y));
    assertEquals(color, image.getRGB(width - 1, y));
    images.put((mode == Mode.PLAN ? "preview-top-" : "preview-side-") + width, image);
    return slider.getWidth();
  }

  private static void layout(Container container) {
    container.doLayout();
    for (var child : container.getComponents())
      if (child instanceof Container nested) layout(nested);
  }

  private static void assertContained(Component child, Container root) {
    for (var parent = child.getParent(); parent != null; parent = parent.getParent()) {
      var bounds = SwingUtilities.convertRectangle(child.getParent(), child.getBounds(), parent);
      assertTrue(bounds.x >= 0 && bounds.y >= 0);
      assertTrue(bounds.x + bounds.width <= parent.getWidth());
      assertTrue(bounds.y + bounds.height <= parent.getHeight());
      if (parent == root) break;
    }
  }
}
