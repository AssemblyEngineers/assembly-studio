package org.assemblyengine.studio.workspace.inspector;

import java.util.Objects;
import org.assemblyengine.studio.workspace.site.ElementSelection;

/// Whether the Inspector shows the selection or keeps an element of its own.
///
/// Pinning the Inspector starts holding. A pane pinned while it shows nothing, or restored pinned
/// before a selection arrives, waits and holds the first element it shows after that.
sealed interface InspectorHold {
  Following FOLLOWING = new Following();
  Waiting WAITING = new Waiting();

  /// Shows the selection as it changes.
  record Following() implements InspectorHold {}

  /// Pinned with nothing shown yet: shows the selection until it names an element, then holds it.
  record Waiting() implements InspectorHold {}

  /// Keeps `element` until a deliberate pick replaces it or the pane returns to following.
  ///
  /// @param missing whether the element has left the design, which the pane says in words while its
  ///   form, and any draft in it, stay on show
  record Holding(ElementSelection.Pick element, boolean missing) implements InspectorHold {
    public Holding {
      Objects.requireNonNull(element);
    }

    public Holding(ElementSelection.Pick element) {
      this(element, false);
    }
  }
}
