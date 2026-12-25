package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/// Workspace selection, compile findings and camera navigation. Snapshots can be retained after
/// delivery. Read them again or subscribe for later observations.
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

  /// A selected element and the solved member states Studio has observed for it.
  ///
  /// @param id the exact element name in the design
  /// @param file the slash-separated site-relative design file, if known
  /// @param solved immutable map by declared solved member name. An empty map can mean Studio is
  ///   still waiting for the engine's reply or the element has no solved members.
  record Element(String id, Optional<String> file, Map<String, SolveState> solved) {
    /// Captures the solved member states for this observation.
    ///
    /// @param id the exact element name in the design
    /// @param file the source file, if known
    /// @param solved the states received for the element's solved members
    /// @throws NullPointerException if the map, a key or a state is null
    public Element {
      solved = Map.copyOf(solved);
    }

    /// Creates an element snapshot without solved member information.
    ///
    /// @param id the exact element name in the design
    /// @param file the site-relative design file, if known
    public Element(String id, Optional<String> file) {
      this(id, file, Map.of());
    }
  }

  /// An immutable selection snapshot.
  ///
  /// @param elements the selected elements, or an empty list if nothing is selected
  record Selected(List<Element> elements) {
    /// Copies the selected elements so the snapshot can be retained after the selection changes.
    ///
    /// @param elements the selected elements at the time of observation
    /// @throws NullPointerException if the list or an element is null
    public Selected {
      elements = List.copyOf(elements);
    }
  }

  /// Read access to Studio's selection on the EDT.
  interface Selection {
    /// {@return the current selection and the solved member states available for it}
    Selected current();

    /// Subscribes to subsequent changes to the selection, its solved member states or the data
    /// files its members name. Read [#current()] separately for the initial state.
    ///
    /// @param listener receives the replacement selection snapshot
    /// @return a registration that removes this subscription
    Registration listen(Consumer<Selected> listener);

    /// The data file a member of the selected element names, as a design writes it, such as
    /// `kits/stone.aekit` for a file under the site's `data`, or `library:kits/stone.aekit` for a
    /// file of a locked library. A member the design leaves out has its inherited value, or the
    /// default its component declares. Call on the EDT.
    ///
    /// Studio asks the engine for this, so empty can mean that the answer isn't there yet, as it is
    /// just after the selection or the design changes. A listener given to [#listen] then hears
    /// when it arrives, also when nothing else about the selection changes, and reads it here.
    /// Empty also means that `element` is not the one selected element, that it has no such member,
    /// that the member holds no data file and that the engine can't say. While the design has
    /// errors the value can be that of the last design the engine read, as the Inspector shows it.
    ///
    /// @param element the exact name of the selected element
    /// @param member the engine's name of the member, such as `kit`
    /// @return the value, or empty as described above
    default Optional<String> dataFile(String element, String member) {
      Objects.requireNonNull(element);
      Objects.requireNonNull(member);
      return Optional.empty();
    }
  }

  /// A source range with zero-based lines and UTF-16 columns.
  ///
  /// @param file the slash-separated design file path relative to the site
  /// @param startLine the line containing the inclusive start
  /// @param startCharacter the UTF-16 offset from the start of that line
  /// @param endLine the line containing the exclusive end
  /// @param endCharacter the UTF-16 offset from the start of the end line
  record Range(String file, int startLine, int startCharacter, int endLine, int endCharacter) {}

  /// A compile finding attributed to an element in the latest available diagnostic data.
  ///
  /// @param code the engine's diagnostic code
  /// @param severity Studio's severity label, `error`, `warning` or `info`
  /// @param message the verbatim diagnostic text
  /// @param element the exact name of the element Studio attributed the finding to
  /// @param range the location reported with the diagnostic, or empty if none was supplied
  /// @param pendingSolve whether the finding indicates a solve is needed, independently of
  ///   severity. For example, an older engine can report an out-of-date solve as an error.
  record Finding(
      String code,
      String severity,
      String message,
      String element,
      Optional<Range> range,
      boolean pendingSolve) {
    /// Creates a finding with no pending-solve classification.
    ///
    /// @param code the engine's diagnostic code
    /// @param severity the displayed severity
    /// @param message the verbatim diagnostic text
    /// @param element the exact name of the element that owns the finding
    /// @param range the reported location, if available
    public Finding(
        String code, String severity, String message, String element, Optional<Range> range) {
      this(code, severity, message, element, range, false);
    }
  }

  /// Reads and subscriptions are EDT operations. Snapshots are immutable.
  interface Findings {
    /// Uses the latest diagnostic data Studio has received. Locations can refer to an earlier
    /// version while the engine checks edited text.
    ///
    /// @param element the exact element name in the design
    /// @return the available findings for the element, or an empty list if the name does not
    ///   resolve uniquely or no findings can be attributed to it
    List<Finding> current(String element);

    /// Notifies on subsequent live data updates, including an empty replacement. Read current
    /// separately for the initial state. Unchanged snapshots may also be delivered.
    ///
    /// @param element the exact name to look up on each update
    /// @param listener receives the full list currently attributed to that element
    /// @return a registration that removes this subscription
    Registration listen(String element, Consumer<List<Finding>> listener);
  }

  /// A position in the viewport's world coordinates, measured in blocks.
  ///
  /// @param x the coordinate along the world's X axis
  /// @param y the vertical coordinate, increasing upward
  /// @param z the coordinate along the world's Z axis
  record Point(double x, double y, double z) {}

  /// The position and aim of the viewport camera.
  ///
  /// @param eye the world position the camera looks from
  /// @param target the world position the camera looks toward
  record CameraPlace(Point eye, Point target) {}

  /// Camera reads, notifications and navigation requests on the EDT.
  interface Camera {
    /// {@return the camera's actual position and aim at the time of the call}
    CameraPlace current();

    /// Subscribes to subsequent camera moves, including moves initiated by Studio. Read
    /// [#current()] separately for the starting pose.
    ///
    /// @param listener receives the actual camera pose after each reported move
    /// @return a registration that removes this subscription
    Registration listen(Consumer<CameraPlace> listener);

    /// Requests a camera move. Studio can constrain the eye's distance and pitch relative to the
    /// target. Read [#current()] or use a listener for the resulting pose.
    ///
    /// @param place the desired eye and target in world coordinates
    /// @throws IllegalArgumentException if coordinates are nonfinite or the separation is zero or
    ///   nonfinite
    void requestMove(CameraPlace place);

    /// Asks the preview to see through to one element of this site, so that terrain standing in
    /// front of its cells is drawn partly transparent. Call on the EDT.
    ///
    /// The request holds until it is closed, the module unloads or the site closes. The newest open
    /// request whose element has cells of its own to show is the one shown. A request for an
    /// unknown element, for one whose cells all belong to later elements, or for one whose cells
    /// are not read yet shows nothing and leaves an older request showing, and shows once its
    /// element has cells. The user's choice wins: while the user has see-through on, requests wait
    /// and show nothing, also while the user moves it elsewhere. A user who turns see-through off
    /// ends every open request, and later requests do nothing for any element an ended request
    /// asked for, or for the element the user had chosen. That lasts until the site closes or the
    /// user turns on see-through to the element. A request changes neither the preview's mode, the
    /// camera nor the selection, and is never saved.
    ///
    /// A host whose preview cannot see through does nothing.
    ///
    /// @param element the element's name as the design declares it
    /// @return the request, which closing withdraws
    default Registration seeThrough(String element) {
      Objects.requireNonNull(element);
      return () -> {};
    }
  }
}
