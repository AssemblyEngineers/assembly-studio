package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.HashSet;
import java.util.List;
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
    state.turnOff(shown());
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
  void aRequestWithNothingToShowLeavesAnOlderOneShowingUntilItHasCells() {
    state.request("gallery", "earthworks");
    assertEquals(Shown.OFF, shown(), "it names nothing yet");
    state.request("tunnel", "earthworks");
    state.request("gallery", "rail");
    assertEquals(asked("tunnel", "earthworks"), shown(), "the newer one does not hide it");
    drawn.add("gallery");
    assertEquals(asked("gallery", "rail"), shown());
  }

  @Test
  void requestsWaitWhileTheUserHasSeeThroughOn() {
    state.chooseNearby();
    state.request("tunnel", "earthworks");
    assertEquals(Shown.NEARBY, shown());
    state.chooseElement("gallery");
    assertEquals(Shown.OFF, shown(), "a choice with no cells yet still holds the request back");
  }

  @Test
  void movingTheUsersSeeThroughIsNotTurningItOff() {
    state.request("shaft", "rail");
    state.chooseNearby();
    state.chooseElement("tunnel");
    state.chooseElement("adit");
    state.chooseNearby();
    state.restore(false, null);
    assertEquals(asked("shaft", "rail"), shown(), "it waited through every move");
  }

  @Test
  void turningOffAChosenElementEndsEveryRequestAndRefusesWhatWasShownAndAskedFor() {
    state.chooseElement("tunnel");
    state.request("adit", "rail");
    state.turnOff(shown());
    assertEquals(Shown.OFF, shown(), "the waiting request does not take its place");
    state.request("tunnel", "earthworks");
    assertEquals(Shown.OFF, shown(), "the element that was shown is refused");
    state.request("adit", "rail");
    assertEquals(Shown.OFF, shown(), "so is the one an ended request asked for");
    state.request("shaft", "rail");
    assertEquals(asked("shaft", "rail"), shown(), "a later request for another element shows");
  }

  @Test
  void turningOffNearbyTerrainEndsEveryRequestAndRefusesWhatEachAskedFor() {
    state.chooseNearby();
    state.request("tunnel", "earthworks");
    state.request("adit", "rail");
    state.turnOff(shown());
    assertEquals(Shown.OFF, shown());
    state.request("adit", "rail");
    state.request("tunnel", "earthworks");
    assertEquals(Shown.OFF, shown(), "both are refused");
    state.request("shaft", "rail");
    assertEquals(asked("shaft", "rail"), shown());
  }

  @Test
  void turningOffWhenNothingShowsLeavesRequestsWaiting() {
    state.request("gallery", "earthworks");
    state.turnOff(shown());
    drawn.add("gallery");
    assertEquals(asked("gallery", "earthworks"), shown());
  }

  @Test
  void turningOffWhatARequestShowsEndsEveryRequestAndRefusesWhatEachAskedFor() {
    var older = state.request("adit", "rail");
    state.request("tunnel", "earthworks");
    state.request("gallery", "earthworks");
    assertEquals(asked("tunnel", "earthworks"), shown());
    state.turnOff(shown());
    assertEquals(Shown.OFF, shown(), "the older request ended too");
    older.close();

    drawn.add("gallery");
    for (var element : List.of("tunnel", "adit", "gallery")) state.request(element, "rail");
    assertEquals(Shown.OFF, shown(), "shown or waiting, what was asked for is refused");
    state.request("shaft", "rail");
    assertEquals(asked("shaft", "rail"), shown(), "another element is not");
    state.turnOff(shown());

    state.chooseElement("tunnel");
    state.request("tunnel", "earthworks");
    state.restore(false, null);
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
