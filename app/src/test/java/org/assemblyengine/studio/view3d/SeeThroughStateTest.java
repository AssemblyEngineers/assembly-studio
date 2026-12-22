package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.HashSet;
import java.util.Set;
import org.assemblyengine.studio.view3d.SeeThroughState.Shown;
import org.junit.jupiter.api.Test;

/// Which see-through wins: the user's choice, or a module's request.
class SeeThroughStateTest {
  private final Set<String> drawn = new HashSet<>(Set.of("tunnel", "adit", "shaft"));
  private final Set<String> deleted = new HashSet<>();
  private final SeeThroughState.Design design =
      new SeeThroughState.Design() {
        @Override
        public boolean hasCells(String element) {
          return drawn.contains(element);
        }

        @Override
        public boolean gone(String element) {
          return deleted.contains(element);
        }
      };
  private final SeeThroughState state = new SeeThroughState();

  private Shown shown() {
    return state.shown(design);
  }

  private static Shown chosen(String element) {
    return new Shown(false, element, null);
  }

  private static Shown asked(String element, String extension) {
    return new Shown(false, element, extension);
  }

  @Test
  void theUsersChoiceIsNearbyTerrainOrOneElementOrNothing() {
    assertEquals(Shown.OFF, shown());
    state.chooseElement("tunnel");
    assertEquals(chosen("tunnel"), shown());
    state.chooseNearby();
    assertEquals(Shown.NEARBY, shown());
    assertNull(state.chosenElement());
    state.chooseElement("adit");
    assertEquals(chosen("adit"), shown());
    state.turnOff(design);
    assertEquals(Shown.OFF, shown());
  }

  @Test
  void theNewestOpenRequestShows() {
    state.request("tunnel", "earthworks");
    var newest = state.request("adit", "rail");
    assertEquals(asked("adit", "rail"), shown());
    newest.close();
    assertEquals(asked("tunnel", "earthworks"), shown());
    newest.close();
    assertEquals(asked("tunnel", "earthworks"), shown());
  }

  @Test
  void anUnknownElementShowsNothingUntilItExists() {
    state.request("tunnel", "earthworks");
    state.request("gallery", "earthworks");
    assertEquals(Shown.OFF, shown(), "the newest names nothing, and no older one stands in");
    drawn.add("gallery");
    assertEquals(asked("gallery", "earthworks"), shown());
  }

  @Test
  void requestsWaitWhileTheUserHasSeeThroughOn() {
    state.chooseNearby();
    state.request("tunnel", "earthworks");
    assertEquals(Shown.NEARBY, shown());
    state.turnOff(design);
    assertEquals(asked("tunnel", "earthworks"), shown(), "turning off your own choice keeps it");

    state.chooseElement("gallery");
    assertEquals(Shown.OFF, shown(), "a choice with no cells yet still holds the request back");
  }

  @Test
  void turningOffWhatARequestShowsEndsEveryRequestAndRefusesThatElement() {
    var older = state.request("adit", "rail");
    state.request("tunnel", "earthworks");
    state.turnOff(design);
    assertEquals(Shown.OFF, shown(), "the older request ended too");
    older.close();

    state.request("tunnel", "earthworks");
    assertEquals(Shown.OFF, shown(), "that element is refused");
    state.request("adit", "rail");
    assertEquals(asked("adit", "rail"), shown(), "another element is not");
    state.turnOff(design);

    state.chooseElement("tunnel");
    state.turnOff(design);
    state.request("tunnel", "earthworks");
    assertEquals(asked("tunnel", "earthworks"), shown(), "the user turned it on, which lifts it");
  }

  @Test
  void aGoneElementFallsBackToOff() {
    state.chooseElement("tunnel");
    drawn.remove("tunnel");
    state.forgetGone(design);
    assertEquals("tunnel", state.chosenElement(), "not gone while the design has not said so");
    deleted.add("tunnel");
    state.forgetGone(design);
    assertNull(state.chosenElement());
    drawn.add("tunnel");
    assertEquals(Shown.OFF, shown(), "it does not come back with the name");
  }

  @Test
  void restoringASavedChoiceEndsNoRequest() {
    state.request("adit", "rail");
    state.restore(false, null);
    assertEquals(asked("adit", "rail"), shown());
    state.restore(false, "tunnel");
    assertEquals(chosen("tunnel"), shown());
    state.restore(true, null);
    assertEquals(Shown.NEARBY, shown());
  }
}
