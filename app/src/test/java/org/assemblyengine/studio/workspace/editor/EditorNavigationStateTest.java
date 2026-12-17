package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.Destination;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.LoadMode;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.Location;
import org.junit.jupiter.api.Test;

class EditorNavigationStateTest {
  @Test
  void newerSelectionAllowsAPlainOpenButAbandonsAJump() {
    var navigation = new EditorNavigation();
    var source = Path.of("source.ae");
    var target = Path.of("target.ae");
    navigation.advance();
    var open = navigation.startLoading(source, navigation.intent(), LoadMode.OPEN_IN_BACKGROUND);
    var jump = navigation.startLoading(target, navigation.intent(), LoadMode.CURRENT_ONLY);
    assertNotNull(open);
    assertNotNull(jump);
    assertNull(navigation.startLoading(source, navigation.intent(), LoadMode.OPEN_IN_BACKGROUND));

    navigation.advance();

    assertEquals(Destination.BACKGROUND, navigation.finishLoading(open));
    assertEquals(Destination.ABANDON, navigation.finishLoading(jump));
    assertFalse(navigation.opening());
  }

  @Test
  void completingASupersededJumpDoesNotCancelTheNextSelection() {
    var navigation = new EditorNavigation();
    var target = Path.of("target.ae");
    navigation.advance();
    var jump = navigation.startLoading(target, navigation.intent(), LoadMode.CURRENT_ONLY);
    assertNotNull(jump);

    navigation.advance();
    var next =
        navigation.startLoading(Path.of("next.ae"), navigation.intent(), LoadMode.CURRENT_ONLY);

    assertEquals(Destination.ABANDON, navigation.finishLoading(jump));
    assertNotNull(next);
    assertEquals(Destination.SELECT, navigation.finishLoading(next));
  }

  @Test
  void aHistoryMoveCommitsOnlyWhenTheDestinationArrives() {
    var navigation = new EditorNavigation();
    var first = Path.of("first.ae");
    var second = Path.of("second.ae");
    navigation.record(new Location(first, 1, 1));
    var remembered = new Location(first, 4, 2);
    navigation.remember(remembered);
    navigation.record(new Location(second, 1, 1));

    var back = navigation.move(-1);
    assertEquals(remembered, back.location());
    assertFalse(navigation.canGoForward());
    navigation.arrived(back);
    assertTrue(navigation.canGoForward());

    navigation.record(new Location(first, 8, 3));
    assertFalse(navigation.canGoForward());
  }

  @Test
  void nestedQuietNavigationRetainsFocusThroughDelayedDelivery() {
    var navigation = new EditorNavigation();
    var file = Path.of("target.ae");
    navigation.withoutFocus(() -> {
      assertFalse(navigation.intent().takesFocus());
      navigation.withoutFocus(() -> assertFalse(navigation.intent().takesFocus()));
      assertFalse(navigation.intent().takesFocus());
    });

    var read = new java.util.concurrent.atomic.AtomicReference<EditorNavigation.PendingOpen>();
    navigation.withoutFocus(
        () -> read.set(navigation.startLoading(file, navigation.intent(), LoadMode.CURRENT_ONLY)));
    assertTrue(navigation.intent().takesFocus());
    assertEquals(Destination.SELECT, navigation.finishLoading(read.get()));
    assertFalse(read.get().intent().takesFocus());
  }
}
