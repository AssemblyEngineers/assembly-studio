package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/// Read-only workspace snapshots and requests to navigate, never Engine implementation objects.
public interface Workspace {
  /// The engine's state for one solved member in a retained design.
  enum SolveState {
    /// No result file exists for this member.
    ABSENT,
    /// The saved result matches the design and inputs the engine checked.
    CURRENT,
    /// The saved result no longer matches those inputs.
    STALE,
    /// The saved result cannot be read as a valid solve result.
    INVALID
  }

  /// An element's stable identity, optional site-relative source file and solved facts.
  ///
  /// @param solved state by declared solved member name, never text or paths; empty when there are
  ///   no solved members or the engine has not supplied facts for this selection
  record Element(String id, Optional<String> file, Map<String, SolveState> solved) {
    public Element {
      solved = Map.copyOf(solved);
    }

    public Element(String id, Optional<String> file) {
      this(id, file, Map.of());
    }
  }

  /// A selection snapshot. The list does not change after delivery.
  record Selected(List<Element> elements) {
    public Selected {
      elements = List.copyOf(elements);
    }
  }

  /// Selection reads and context-owned change notifications; no selection mutation authority.
  interface Selection {
    Selected current();

    /// Notifies on selection changes and subsequent changes to the selected elements' solved facts.
    Registration listen(Consumer<Selected> listener);
  }

  /// A source range in a site-relative file, in zero-based UTF-16 coordinates, end exclusive.
  record Range(String file, int startLine, int startCharacter, int endLine, int endCharacter) {}

  /// A compile finding attributed to an element. Severity is the engine's `"error"`, `"warning"` or
  /// `"info"`; `pendingSolve` is independent of that severity. For example, older engines report an
  /// out-of-date solve as an error. The message is verbatim, and a finding without a source
  /// position has no range.
  record Finding(
      String code,
      String severity,
      String message,
      String element,
      Optional<Range> range,
      boolean pendingSolve) {
    public Finding(
        String code, String severity, String message, String element, Optional<Range> range) {
      this(code, severity, message, element, range, false);
    }
  }

  /// Reads and subscriptions are EDT operations. Snapshots are immutable.
  interface Findings {
    /// Returns current findings attributed to the exact element name; unknown names yield none.
    List<Finding> current(String element);

    /// Notifies on subsequent live data updates, including an empty replacement. Read current
    /// separately for the initial state. Unchanged snapshots may also be delivered.
    Registration listen(String element, Consumer<List<Finding>> listener);
  }

  /// A position in the viewport's world-coordinate system, not a cell or cell collection.
  record Point(double x, double y, double z) {}

  /// Camera eye and target positions.
  record CameraPlace(Point eye, Point target) {}

  /// Camera reads, notifications and a navigation request the host may constrain or refuse.
  interface Camera {
    CameraPlace current();

    Registration listen(Consumer<CameraPlace> listener);

    void requestMove(CameraPlace place);
  }
}
