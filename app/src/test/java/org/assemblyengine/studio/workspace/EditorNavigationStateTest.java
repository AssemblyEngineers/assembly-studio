package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.assemblyengine.studio.workspace.EditorNavigation.Destination;
import org.assemblyengine.studio.workspace.EditorNavigation.Location;
import org.junit.jupiter.api.Test;

class EditorNavigationStateTest {
  @Test
  void newerSelectionAllowsAPlainOpenButAbandonsAJump() {
    var navigation = new EditorNavigation();
    var source = Path.of("source.ae");
    var target = Path.of("target.ae");
    navigation.advance();
    var open = navigation.startLoading(source, true);
    var jump = navigation.startLoading(target, false);
    assertNotNull(open);
    assertNotNull(jump);
    assertNull(navigation.startLoading(source, true));

    navigation.selectTab();

    assertEquals(Destination.BACKGROUND, navigation.finishLoading(open));
    assertEquals(Destination.ABANDON, navigation.finishLoading(jump));
    assertFalse(navigation.opening());
  }

  @Test
  void cancelingALanguageJumpDoesNotCancelTheNextSelection() {
    var navigation = new EditorNavigation();
    var target = Path.of("target.ae");
    navigation.startLanguageJump();
    var jump = navigation.startLoading(target, false);
    assertNotNull(jump);

    navigation.cancelLanguageJump();
    long next = navigation.generation();
    navigation.cancelLanguageJump();

    assertEquals(next, navigation.generation());
    assertEquals(Destination.ABANDON, navigation.finishLoading(jump));
    var retry = navigation.startLoading(target, false);
    assertNotNull(retry);
    assertEquals(Destination.SELECT, navigation.finishLoading(retry));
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
    navigation.withoutFocus(() -> {
      navigation.advance();
      navigation.withoutFocus(navigation::advance);
      navigation.advance();
      assertFalse(navigation.takesFocus(navigation.generation()));
    });

    assertFalse(navigation.takesFocus(navigation.generation()));
    navigation.advance();
    assertTrue(navigation.takesFocus(navigation.generation()));
  }
}
