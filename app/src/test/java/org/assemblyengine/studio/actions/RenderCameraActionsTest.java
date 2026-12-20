package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.studio.ui.CameraActions;
import org.junit.jupiter.api.Test;

class RenderCameraActionsTest {
  @Test
  void everyCameraActionIsRegisteredWithAKeyOnBothPlatforms() {
    var registered =
        Actions.all().stream()
            .map(StudioAction::id)
            .filter(id -> id.startsWith("render."))
            .collect(Collectors.toSet());
    assertEquals(new HashSet<>(CameraActions.ids()), registered);
    for (var id : CameraActions.ids()) {
      var action = Actions.get(id);
      assertNotNull(action.mac(), id);
      assertNotNull(action.other(), id);
      assertEquals(StudioAction.WorldEffect.NONE, action.worldEffect(), id);
      assertTrue(KeyBindings.renderShortcut(id), id);
      assertFalse(KeyBindings.previewShortcut(id), id);
    }
  }

  @Test
  void theKeysDoNotCollideWithAnyOtherAction() {
    // The registry refuses a collision at load, so this guards the keys the render panel adds.
    for (boolean mac : new boolean[] {true, false}) {
      Set<String> seen = new HashSet<>();
      for (var action : Actions.all()) {
        var key = mac ? action.mac() : action.other();
        if (key != null) assertTrue(seen.add(key), action.id() + " repeats " + key);
      }
    }
  }

  @Test
  void theToolbarLabelsAreTheRegisteredNames() {
    CameraActions.ids();
    for (var id : List.of("render.orbit-left", "render.tilt-up", "render.reset-camera")) {
      assertNotNull(Actions.get(id).name());
    }
    assertEquals("Orbit left", Actions.get("render.orbit-left").name());
    assertEquals("Move closer", Actions.get("render.move-closer").name());
    assertEquals("Reset camera", Actions.get("render.reset-camera").name());
  }
}
