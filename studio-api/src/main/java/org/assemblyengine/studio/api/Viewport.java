package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// Drawing tools run by Studio and vector overlays drawn in world coordinates.
///
/// Studio draws an overlay over the 3D view, with no depth test, and in the Top and Side slices. A
/// slice covers one block on its axis (Y in Top, Z in Side), from the lower bound up to but not
/// including the upper one. A [Line], a [Shape] and an [Outline] show the part inside that range,
/// seen along the axis. What has some thickness along the axis includes its lower bound and not its
/// upper one, so an outline from Y 5 to 6 shows on layer 5 only. A flat box, shape or line, and a
/// [Label]'s point, at exactly 6 belong to layer 6. A [ShadedColumn] shows when it crosses the
/// middle of the block. What a slice shows can also be picked there.
///
/// A layer is one overlay a module registers. The builder can switch a layer off in the key over
/// the view. A switched-off layer is neither drawn nor picked, and a module has no way to read or
/// change the switch.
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
      @Nullable String resultLabel) {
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

    /// Requests a fresh drawing with initial element picks. Even for the active tool, this requests
    /// a switch, discarding the open draft when the switch goes ahead. An empty map starts a fresh
    /// drawing without initial picks. The toolbar action still toggles the tool.
    ///
    /// Studio checks availability for starting the tool, including whether another operation owns
    /// the site. A refusal leaves the current drawing alone. Studio checks again after ending the
    /// previous drawing. If the tool has become unavailable, the new drawing does not start. The
    /// request can wait for the usual choice of a design file or element name.
    ///
    /// Studio takes an immutable snapshot before returning. Once the drawing opens, Studio submits
    /// the picks as if made by hand, in map iteration order and then in list order. If a pick is
    /// refused, Studio shows the usual message and stops submitting picks. The drawing stays open
    /// with the accepted picks, which the builder can edit. Canceling, switching tools or closing
    /// the registration abandons any remaining picks.
    ///
    /// A module that calls this declares Studio API 2.3.0 or later.
    ///
    /// @param picks element IDs by the worker's pick field names
    /// @throws NullPointerException if the map, a key, a list or an element ID is null
    /// @throws IllegalStateException if the registration is closed or the caller is off the EDT
    /// @throws UnsupportedOperationException if the host lacks initial picks
    default void requestActivation(Map<String, List<String>> picks) {
      throw new UnsupportedOperationException("This host can’t start a drawing with picks.");
    }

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
  sealed interface Primitive permits Line, Shape, ShadedColumn, Outline, Label, Pickable {}

  /// How a stroke is drawn.
  enum LineStyle {
    /// One unbroken stroke.
    SOLID,
    /// Dashes of one length on screen, at any zoom or distance.
    DASHED
  }

  /// A straight line with a screen-space stroke.
  ///
  /// @param from the finite world position where the line starts
  /// @param to the finite world position where the line ends
  /// @param colorToken the token for the stroke color
  /// @param sizeToken a size token that resolves to a positive stroke width in pixels
  /// @param style whether the stroke is solid or dashed
  record Line(
      Workspace.Point from,
      Workspace.Point to,
      String colorToken,
      String sizeToken,
      LineStyle style)
      implements Primitive {
    /// Requires a line style.
    ///
    /// @param from where the line starts
    /// @param to where the line ends
    /// @param colorToken the token for the stroke color
    /// @param sizeToken the token for the stroke width
    /// @param style whether the stroke is solid or dashed
    /// @throws NullPointerException if the style is null
    public Line {
      Objects.requireNonNull(style, "style");
    }

    /// Declares a solid line.
    ///
    /// @param from the finite world position where the line starts
    /// @param to the finite world position where the line ends
    /// @param colorToken the token for the stroke color
    /// @param sizeToken a size token that resolves to a positive stroke width in pixels
    public Line(Workspace.Point from, Workspace.Point to, String colorToken, String sizeToken) {
      this(from, to, colorToken, sizeToken, LineStyle.SOLID);
    }
  }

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

  /// The twelve edges of an axis-aligned box, such as an opening or a protected volume. A slice
  /// that crosses the box shows it as a rectangle.
  ///
  /// @param minimum the finite corner with the lowest coordinate on each axis
  /// @param maximum the finite corner at or above the minimum on every axis
  /// @param colorToken the token for the stroke color
  /// @param sizeToken a size token that resolves to a positive stroke width in pixels
  /// @param style whether the edges are solid or dashed
  record Outline(
      Workspace.Point minimum,
      Workspace.Point maximum,
      String colorToken,
      String sizeToken,
      LineStyle style)
      implements Primitive {
    /// Requires a line style. Studio checks the corners when it draws the box.
    ///
    /// @param minimum the lowest corner
    /// @param maximum the highest corner
    /// @param colorToken the token for the stroke color
    /// @param sizeToken the token for the stroke width
    /// @param style whether the edges are solid or dashed
    /// @throws NullPointerException if the style is null
    public Outline {
      Objects.requireNonNull(style, "style");
    }
  }

  /// One line of text centered on a point, such as a clearance or a station number. It faces the
  /// reader at one size on screen, on the raised backing that Studio's size labels use, with a dot
  /// of its color before the text. Studio draws labels over the rest of every overlay.
  ///
  /// @param at the finite world position the text is centered on
  /// @param text the text, on one line
  /// @param colorToken the token for the dot that ties the label to its geometry
  /// @param sizeToken a type token, such as `ui-caption`
  record Label(Workspace.Point at, String text, String colorToken, String sizeToken)
      implements Primitive {
    private static final Pattern BREAK = Pattern.compile("\\R");

    /// Requires one line of text.
    ///
    /// @param at the position the text is centered on
    /// @param text the text, on one line
    /// @param colorToken the token for the label's dot
    /// @param sizeToken the type token for the text
    /// @throws NullPointerException if the text is null
    /// @throws IllegalArgumentException if the text is blank or has a line break
    public Label {
      Objects.requireNonNull(text, "text");
      if (text.isBlank() || BREAK.matcher(text).find()) {
        throw new IllegalArgumentException("A label is one line of text.");
      }
    }
  }

  /// Primitives that answer a click together, in the 3D view and in the slices. Studio shows the
  /// pointer as a hand over any part that is visibly drawn there and gives the description as its
  /// tooltip. The description is also the item's accessible name, and the text the builder chooses
  /// it by from the keyboard. A click runs the callback and does not also select the cell behind.
  ///
  /// @param parts the primitives to draw, in drawing order, copied on construction
  /// @param description what a click does or what the item is, such as `Show support 12`
  /// @param picked run on the EDT when the builder picks the item, inside the same guard as other
  ///   calls into a module. Return quickly.
  record Pickable(List<Primitive> parts, String description, Runnable picked) implements Primitive {
    /// Copies the parts, none of which may be another pickable.
    ///
    /// @param parts the primitives to draw
    /// @param description the tooltip and accessible name
    /// @param picked the callback
    /// @throws NullPointerException if an argument or a part is null
    /// @throws IllegalArgumentException if there are no parts, a part is a pickable, or the
    ///   description is blank
    public Pickable {
      parts = List.copyOf(parts);
      Objects.requireNonNull(description, "description");
      Objects.requireNonNull(picked, "picked");
      if (parts.isEmpty()) throw new IllegalArgumentException("A pickable needs a part.");
      if (parts.stream().anyMatch(Pickable.class::isInstance)) {
        throw new IllegalArgumentException("A pickable cannot hold another pickable.");
      }
      if (description.isBlank()) {
        throw new IllegalArgumentException("A pickable needs a description.");
      }
    }
  }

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

  /// An immutable snapshot drawn over the design, in the 3D view and in the slices. Studio shows
  /// the key where space permits. It holds a switch for each registered layer, with swatches for
  /// the geometry drawn in the current view.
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
