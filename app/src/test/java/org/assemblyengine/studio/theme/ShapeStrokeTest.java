package org.assemblyengine.studio.theme;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ShapeStrokeTest {
  @Test
  void aLoneShapeIsTheSelectionAndSeveralAreToldApart() {
    assertEquals("cad-selection", ShapeStroke.ink(3, 1));
    assertEquals("cad-role-1", ShapeStroke.ink(1, 2));
    assertEquals("cad-role-3", ShapeStroke.ink(3, 4));
  }
}
