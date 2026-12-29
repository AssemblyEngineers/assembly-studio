package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.api.Registration;
import org.jspecify.annotations.Nullable;

/// Which see-through the preview shows: the user's own choice, or while the user has none the
/// newest open request of a module whose element has cells to show. Call on the event thread.
///
/// The user's choice wins. A request made while the user has see-through on waits, even when that
/// choice has no cells to show yet, and keeps waiting while the user moves their choice. Turning
/// see-through off ends every open request, so the ground is whole afterwards. It is also a refusal
/// of every element those requests asked for: a refused element is not asked for again until the
/// user turns see-through on to it. Only the user's choice is saved with a view.
final class SeeThroughState {
  /// What the design says of an element named here.
  interface Design {
    /// Whether the element has cells of its own to show now. It has none until they are read, or
    /// while later elements hold all of them.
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
  record Shown(boolean nearby, @Nullable String element, @Nullable String extension) {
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
  private @Nullable String element;
  private final List<Request> requests = new ArrayList<>();
  private final Set<String> refused = new HashSet<>();

  Shown shown(Design design) {
    if (nearby) return Shown.NEARBY;
    if (element != null)
      return design.hasCells(element) ? new Shown(false, element, null) : Shown.OFF;
    // A request with nothing to show must not hide an older one that has something.
    return requests.reversed().stream()
        .filter(request -> design.hasCells(request.element))
        .findFirst()
        .map(request -> new Shown(false, request.element, request.extension))
        .orElse(Shown.OFF);
  }

  /// Whether the user's choice is the terrain near the camera's target.
  boolean chosenNearby() {
    return nearby;
  }

  /// The element the user chose to see through to, or null.
  @Nullable String chosenElement() {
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
  void restore(boolean savedNearby, @Nullable String savedElement) {
    nearby = savedNearby;
    element = savedNearby ? null : savedElement;
  }

  /// The user turns see-through off, which ends every open request and refuses every element they
  /// asked for, since each of those would otherwise show at once or later.
  ///
  /// @param shown what the preview shows as drawn, which the user is answering, and which the
  ///   design may have left behind since
  void turnOff(Shown shown) {
    // With nothing chosen and nothing drawn there is nothing to turn off, and requests go on
    // waiting.
    if (!nearby && element == null && !shown.on()) return;
    if (element != null) refused.add(element);
    for (var request : requests) refused.add(request.element);
    requests.clear();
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
