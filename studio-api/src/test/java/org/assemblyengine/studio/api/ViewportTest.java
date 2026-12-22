package org.assemblyengine.studio.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ViewportTest {
  private static final Workspace.Point FROM = new Workspace.Point(0, 0, 0);
  private static final Workspace.Point TO = new Workspace.Point(1, 1, 1);
  private static final Viewport.Line LINE =
      new Viewport.Line(FROM, TO, "cad-dimension", "stroke-selection");

  @Test
  void aLineWithoutAStyleIsSolid() {
    assertEquals(Viewport.LineStyle.SOLID, LINE.style());
    assertThrows(
        NullPointerException.class,
        () -> new Viewport.Line(FROM, TO, "cad-dimension", "stroke-selection", null));
    assertThrows(
        NullPointerException.class,
        () -> new Viewport.Outline(FROM, TO, "cad-snap", "stroke-selection", null));
  }

  @Test
  void aLabelIsOneLineOfText() {
    for (String text : new String[] {"", "  ", "two\nlines", "two\rlines"}) {
      assertThrows(
          IllegalArgumentException.class,
          () -> new Viewport.Label(FROM, text, "cad-dimension", "ui-caption"),
          text);
    }
    assertThrows(
        NullPointerException.class,
        () -> new Viewport.Label(FROM, null, "cad-dimension", "ui-caption"));
  }

  @Test
  void aPickableKeepsItsPartsAndSaysWhatPickingThemDoes() {
    var parts = new ArrayList<Viewport.Primitive>(List.of(LINE));
    var item = new Viewport.Pickable(parts, "Show the support", () -> {});
    parts.clear();
    assertEquals(List.of(LINE), item.parts());
    assertThrows(
        IllegalArgumentException.class,
        () -> new Viewport.Pickable(List.of(), "Show the support", () -> {}));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Viewport.Pickable(List.of(item), "Show the support", () -> {}));
    assertThrows(
        IllegalArgumentException.class, () -> new Viewport.Pickable(List.of(LINE), " ", () -> {}));
    assertThrows(
        NullPointerException.class,
        () -> new Viewport.Pickable(List.of(LINE), "Show the support", null));
  }
}
