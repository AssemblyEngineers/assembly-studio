package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/// Drawing tools run by Studio and vector overlays drawn in world coordinates.
public interface Viewport {
  /// A drawing command backed by a tool published by this module's component. Studio can edit a
  /// selected element of a kind the tool supports. When the tool supports a single kind, Studio can
  /// also start a new element of that kind in the open design file.
  ///
  /// @param id the module-local tool ID, also used by [ProposedEdits#oneUndoStep]
  /// @param title the builder-facing command name
  /// @param description the toolbar text explaining what the tool does
  /// @param icon the name of a Studio icon
  /// @param workerToolId the published name of the component's drawing tool
  /// @param actionId the module-local action ID for the toolbar and palette. Studio registers this
  ///   action when it registers the tool.
  /// @param unavailableReason a quick EDT check returning a module-specific reason to disable the
  ///   tool, or empty when the module permits it. Studio also checks host conditions.
  /// @param editsDesign whether Studio applies the worker's text replacement. For a points-only
  ///   tool, use false to leave the selection alone and receive a [Finished] with empty design.
  /// @param resultLabel a sentence-case finish button label, such as `Show section`. If null or
  ///   blank, Studio uses `Finish` followed by the lower-case tool title.
  record Tool(
      String id,
      String title,
      String description,
      String icon,
      String workerToolId,
      String actionId,
      Supplier<Optional<String>> unavailableReason,
      boolean editsDesign,
      String resultLabel) {
    /// Declares a tool using Studio's default finish button label.
    ///
    /// @param id the module-local tool ID
    /// @param title the builder-facing command name
    /// @param description what the tool does, for the toolbar
    /// @param icon the name of a Studio icon
    /// @param workerToolId the published name of the component's drawing tool
    /// @param actionId the module-local ID of the action Studio registers
    /// @param unavailableReason an EDT check for module-specific reasons to disable the tool
    /// @param editsDesign whether Studio applies the worker's text replacement
    public Tool(
        String id,
        String title,
        String description,
        String icon,
        String workerToolId,
        String actionId,
        Supplier<Optional<String>> unavailableReason,
        boolean editsDesign) {
      this(
          id,
          title,
          description,
          icon,
          workerToolId,
          actionId,
          unavailableReason,
          editsDesign,
          null);
    }
  }

  /// The effective document after Studio applies a drawing edit to the editor.
  ///
  /// @param file the slash-separated path relative to the site
  /// @param text the complete editor buffer at finish time, including unsaved text
  record DesignText(String file, String text) {}

  /// A completed drawing, with selection snapshots that can be kept after the callback.
  ///
  /// @param points an immutable copy of the drawing points in world coordinates. For a box these
  ///   are the minimum and maximum corners, in that order.
  /// @param before the selection captured at activation
  /// @param after the element selected after the edit, or the original snapshot for points only
  /// @param design the changed buffer at finish time, or empty for a points-only result
  record Finished(
      List<Workspace.Point> points,
      Workspace.Selected before,
      Workspace.Selected after,
      Optional<DesignText> design) {
    /// Captures the drawing points and the supplied selection and buffer snapshots.
    ///
    /// @param points the finished drawing's world coordinates
    /// @param before the selection at activation
    /// @param after the selection reported at finish
    /// @param design the buffer snapshot if the drawing applied an edit
    /// @throws NullPointerException if the point list or any point is null
    public Finished {
      points = List.copyOf(points);
    }
  }

  /// An installed tool and its action. Closing removes both and requests cancellation of its open
  /// drawing, if any.
  interface ToolRegistration extends Registration {
    /// {@return the reason the action is unavailable, or empty if it can run now}
    Optional<String> unavailableReason();

    /// Requests the same operation as the toolbar command. Switching tools discards the previous
    /// tool's open draft. Invoking the active tool again requests cancellation. Studio rechecks
    /// availability before switching, including whether a job or another operation owns the site.
    void requestActivation();

    /// Subscribes to successful finishes, including points-only finishes. Studio calls the listener
    /// synchronously on the EDT. For a text edit, the buffer and selection have already been
    /// updated. A [ProposedEdits#oneUndoStep] request made in the callback joins the drawing's undo
    /// step. Use [DesignText#text()] as the expected text for a [ProposedEdits.Replace].
    ///
    /// @param listener receives the completed drawing and its snapshots
    /// @return a registration that removes this listener
    Registration listenFinished(Consumer<Finished> listener);
  }

  /// Geometry specified in world coordinates. Use Studio [Tokens] for its colors and sizes. Studio
  /// checks the geometry and token names when it draws an overlay. An invalid primitive can disable
  /// the overlay until the builder retries.
  sealed interface Primitive permits Line, Shape, ShadedColumn {}

  /// A straight line with a screen-space stroke.
  ///
  /// @param from the finite world position where the line starts
  /// @param to the finite world position where the line ends
  /// @param colorToken the token for the stroke color
  /// @param sizeToken a size token that resolves to a positive stroke width in pixels
  record Line(Workspace.Point from, Workspace.Point to, String colorToken, String sizeToken)
      implements Primitive {}

  /// A filled planar polygon. Studio closes the outline between the last and first vertices.
  ///
  /// @param vertices an immutable copy of at least three finite vertices in boundary order, forming
  ///   a noncollinear planar shape
  /// @param colorToken the token for the fill color
  record Shape(List<Workspace.Point> vertices, String colorToken) implements Primitive {
    /// Copies the vertex list. Studio checks the polygon and resolves its color when drawing.
    ///
    /// @param vertices the polygon vertices in boundary order
    /// @param colorToken the token for the fill color
    /// @throws NullPointerException if the vertex list or any vertex is null
    public Shape {
      vertices = List.copyOf(vertices);
    }
  }

  /// A translucent axis-aligned volume. In a slice it appears when the plane crosses the column,
  /// including at the lower bound and excluding the upper bound on that axis.
  ///
  /// @param minimum the finite corner with the lowest coordinate on each axis
  /// @param maximum the finite corner at or above the minimum on every axis
  /// @param colorToken the token for the column color
  record ShadedColumn(Workspace.Point minimum, Workspace.Point maximum, String colorToken)
      implements Primitive {}

  /// Built-in design cell roles whose display names a module can set with
  /// [StudioContext#cellRoleNames].
  enum CellRole {
    /// Cells the plan would fill or replace.
    WRITES,
    /// Cells the plan would clear.
    CLEARS,
    /// Cells the element claims without changing their blocks.
    ADOPTED,
    /// Cells held out of the proposed changes.
    HELD,
    /// Cells where the plan reports a conflict.
    CONFLICTS
  }

  /// A swatch in the viewport key.
  ///
  /// @param label the builder-facing meaning of the swatch
  /// @param colorToken the token shared with the geometry this swatch describes
  record LegendEntry(String label, String colorToken) {}

  /// An immutable snapshot drawn over the design. Only [ShadedColumn] geometry appears in slices.
  /// Studio shows the key where space permits, with swatches for geometry drawn in the current
  /// view.
  ///
  /// @param primitives the geometry in drawing order, copied on construction
  /// @param legend the swatches in key order, copied on construction
  /// @param caption the short text shown with the key, or an empty string for no caption
  record Overlay(List<Primitive> primitives, List<LegendEntry> legend, String caption) {
    /// Captures both lists so the snapshot can be reused across paints.
    ///
    /// @param primitives the geometry in drawing order
    /// @param legend the swatches in key order
    /// @param caption the short text for the key, or an empty string
    /// @throws NullPointerException if an argument or a list entry is null
    public Overlay {
      primitives = List.copyOf(primitives);
      legend = List.copyOf(legend);
      Objects.requireNonNull(caption);
    }

    /// Creates an overlay with an uncaptioned key.
    ///
    /// @param primitives the geometry in drawing order
    /// @param legend the swatches in key order
    public Overlay(List<Primitive> primitives, List<LegendEntry> legend) {
      this(primitives, legend, "");
    }

    /// Creates an overlay with geometry only.
    ///
    /// @param primitives the geometry in drawing order
    public Overlay(List<Primitive> primitives) {
      this(primitives, List.of());
    }
  }
}
