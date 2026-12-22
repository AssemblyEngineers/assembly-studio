package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Top and Side draw the selected element's frame, with a handle at each corner and a name tag
/// above its top left corner. The selected shape's size caption is placed after them and must not
/// cover them.
class SliceCaptionClearanceTest {
  private static final String DECK = "deck";
  private static final WorkspaceEdit.Range RANGE =
      new WorkspaceEdit.Range(new WorkspaceEdit.Position(1, 0), new WorkspaceEdit.Position(1, 10));

  @ParameterizedTest
  @EnumSource(
      value = ViewMode.class,
      names = {"PLAN", "ELEVATION"})
  void sizeCaptionKeepsClearOfTheSelectionHandlesAndNameTag(ViewMode mode) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = selectedDeck(mode);
    });
    try {
      // Whether the caption's first place reaches the tag depends on the cell size, so each of
      // several zooms is checked. The zoom holds the deck's top left corner in place.
      for (int step = 0; step < 6; step++) {
        String name = mode.name().toLowerCase(Locale.ROOT) + "-" + step;
        View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "slice-caption-clearance-" + name);
        SwingUtilities.invokeAndWait(() -> {
          assertCaptionClear(pane[0], name);
          var view = pane[0].sliceView();
          var corner = view.shapePixel(112, 65, -36);
          view.zoomAt(0.8, (int) corner[0], (int) corner[1]);
        });
      }
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static void assertCaptionClear(View3dPane pane, String name) {
    var marks = pane.sliceView().selectionMarkBounds();
    assertFalse(marks.isEmpty(), "the slice draws the deck's frame handles and tag in " + name);
    var caption = pane.selectionCaptionForTest();
    assertNotNull(caption, "the deck's size caption in " + name);
    for (var mark : marks)
      assertFalse(caption.intersects(mark), caption + " covers " + mark + " in " + name);
    assertTrue(pane.sliceView().drawingBounds().contains(caption), name);
  }

  private static View3dPane selectedDeck(ViewMode mode) {
    var pane =
        new View3dPane(
            new SwitchingScene(null),
            text -> {},
            new Camera(128, 64, -36, Math.toRadians(145), Math.toRadians(30), 60));
    pane.setSize(632, 780);
    var box = new LanguageServer.Box(112, 64, -40, 143, 64, -32);
    var runs = new ArrayList<LanguageServer.Run>();
    IntStream.rangeClosed(-40, -32)
        .forEach(z -> runs.add(new LanguageServer.Run(64, z, 112, 32, "write", "stone")));
    var element = new LanguageServer.Element(DECK, "cells", "core", "east.ae", 0, 0, box);
    var members = members();
    pane.useOutlines(List.of(OutlineLayer.fromMembers(Path.of("east.ae"), members)));
    pane.selectElement(DECK);
    // The box's grips are left out, so only the slice's own frame marks can move the caption.
    new HandleLayer(
            pane,
            new ElementShapes(),
            ElementShapes::fallbackName,
            ignored -> "cells",
            (member, value, guard, done) -> {
              throw new AssertionError();
            })
        .show(
            new WorkspaceClient.ElementTarget("east.ae", RANGE.start()),
            members,
            false,
            Set.of("box"));
    pane.setMode(mode);
    // The cut is set where the site opens, the deck's middle, so giving the site moves no cut. A
    // moved cut asks the pane's slice source again, and that source has no cells.
    if (mode == ViewMode.PLAN) pane.sliceView().setLayerY(64);
    else pane.sliceView().setSectionZ(-36);
    pane.sliceView().setSite(List.of(element), Map.of(DECK, runs), List.of());
    // Away from the top edge, where the caption's first choice is above the deck's top left corner.
    pane.sliceView().panBy(0, 240);
    layout(pane);
    return pane;
  }

  private static WorkspaceClient.Members members() {
    var box = new MemberValue.BoxValue(new Span(new Point(112, 64, -40), new Point(143, 64, -32)));
    return new WorkspaceClient.Members(
        new Retained(2, "a".repeat(64), Map.of("east.ae", 2), false),
        new WorkspaceClient.ElementRef(DECK, "cells", "core"),
        List.of(
            new Member(
                "box",
                MemberType.BOX,
                true,
                List.of(),
                List.of(),
                Optional.of(new Member.Written(box, RANGE)))),
        Map.of(),
        Map.of(),
        List.of());
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
