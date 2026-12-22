package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.api.Registration;

/// Which see-through the preview shows: the user's own choice, or the newest open request of a
/// module while the user has none. Call on the event thread.
///
/// The user's choice wins. A request made while the user has see-through on waits, even when that
/// choice has no cells to show yet. Turning off what a request shows is a refusal: it ends every
/// open request, and that element is not asked for again until the user turns see-through on to it.
/// Only the user's choice is saved with a view.
final class SeeThroughState {
  /// What the design says of an element named here.
  interface Design {
    /// Whether the element is declared and has cells to see through to.
    boolean hasCells(String element);

    /// Whether a current check no longer declares the element. A check that is still running or
    /// failed says nothing.
    boolean gone(String element);
  }

  /// What is shown.
  ///
  /// @param nearby whether the terrain near the camera's target is the see-through
  /// @param element the element seen through to, or null
  /// @param extension the module whose request shows the element, or null for the user's choice
  record Shown(boolean nearby, String element, String extension) {
    static final Shown OFF = new Shown(false, null, null);
    static final Shown NEARBY = new Shown(true, null, null);

    boolean on() {
      return nearby || element != null;
    }
  }

  // Compared by identity, so closing one of two equal requests leaves the other where it was.
  private static final class Request {
    final String element;
    final String extension;

    Request(String element, String extension) {
      this.element = element;
      this.extension = extension;
    }
  }

  private boolean nearby;
  private String element;
  private final List<Request> requests = new ArrayList<>();
  private final Set<String> refused = new HashSet<>();

  Shown shown(Design design) {
    if (nearby) return Shown.NEARBY;
    if (element != null) return showable(design, element, null);
    if (requests.isEmpty()) return Shown.OFF;
    var newest = requests.getLast();
    return showable(design, newest.element, newest.extension);
  }

  private static Shown showable(Design design, String element, String extension) {
    return design.hasCells(element) ? new Shown(false, element, extension) : Shown.OFF;
  }

  /// Whether the user's choice is the terrain near the camera's target.
  boolean chosenNearby() {
    return nearby;
  }

  /// The element the user chose to see through to, or null.
  String chosenElement() {
    return element;
  }

  void chooseNearby() {
    nearby = true;
    element = null;
  }

  void chooseElement(String name) {
    nearby = false;
    element = Objects.requireNonNull(name);
    refused.remove(name);
  }

  /// Puts back a saved choice. It is not the user turning anything off, so requests are left as
  /// they are.
  void restore(boolean savedNearby, String savedElement) {
    nearby = savedNearby;
    element = savedNearby ? null : savedElement;
  }

  void turnOff(Design design) {
    var shown = shown(design);
    if (shown.extension() != null) {
      requests.clear();
      refused.add(shown.element());
    }
    nearby = false;
    element = null;
  }

  /// Drops a choice of an element the design no longer declares. Requests keep their names, since
  /// one shows once its element exists.
  void forgetGone(Design design) {
    if (element != null && design.gone(element)) element = null;
  }

  /// Holds a module's request until the returned registration is closed. A request for an element
  /// the user refused is not held.
  Registration request(String name, String extension) {
    Objects.requireNonNull(name);
    Objects.requireNonNull(extension);
    if (refused.contains(name)) return () -> {};
    var request = new Request(name, extension);
    requests.add(request);
    return () -> requests.remove(request);
  }
}
