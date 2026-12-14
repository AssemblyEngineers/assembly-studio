package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/// Declarative tools and overlays. No cells, meshes, renderer handles or Engine clients are
/// exposed.
public interface Viewport {
  /// A drawing command. Studio edits a selected element of a declared kind, or starts a new element
  /// of the tool’s single kind in the open design file. New elements take the first unused kind_N
  /// name (water_N for water_body). The icon names a Studio icon. The action ID is also the toolbar
  /// and palette command; do not register a second action for it. Set editsDesign false for a
  /// points-only tool such as a section line. Studio then discards the worker replacement, leaves
  /// the selection unchanged, and delivers Finished with empty design. An optional resultLabel
  /// names the finish button's outcome in sentence case, such as Add area or Show section. If null
  /// or blank, Studio uses Finish followed by the tool title in lower case.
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

  /// The site-relative file and its buffer text after the drawing was applied.
  record DesignText(String file, String text) {}

  /// The selection at activation and after application. A tool that changes no text has no design.
  record Finished(
      List<Workspace.Point> points,
      Workspace.Selected before,
      Workspace.Selected after,
      Optional<DesignText> design) {
    public Finished {
      points = List.copyOf(points);
    }
  }

  /// A host-owned tool registration. Activating an available tool discards another tool's open
  /// draft. Activation is refused while a job owns the site or a tool operation is in progress.
  interface ToolRegistration extends Registration {
    Optional<String> unavailableReason();

    void requestActivation();

    /// Runs synchronously on the EDT after the edit is in the buffer and its element is selected.
    /// Box points are minimum and maximum corners. A oneUndoStep request in this callback joins the
    /// drawing's undo step; use design's text for Replace.expectedText.
    Registration listenFinished(Consumer<Finished> listener);
  }

  /// A drawing primitive uses a color token name, never a literal color or a cell representation.
  sealed interface Primitive permits Line, Shape, ShadedColumn {}

  /// A line in world coordinates, with a design-token stroke size.
  record Line(Workspace.Point from, Workspace.Point to, String colorToken, String sizeToken)
      implements Primitive {}

  /// A closed planar polygon in world coordinates; it is not voxelized by the extension.
  record Shape(List<Workspace.Point> vertices, String colorToken) implements Primitive {
    public Shape {
      vertices = List.copyOf(vertices);
    }
  }

  /// A translucent vertical column bounded by two opposite corners, never per-cell geometry.
  record ShadedColumn(Workspace.Point minimum, Workspace.Point maximum, String colorToken)
      implements Primitive {}

  /// Built-in design cell roles. Names can change for the extension's elements, not their meaning.
  enum CellRole {
    WRITES,
    CLEARS,
    ADOPTED,
    HELD,
    CONFLICTS
  }

  /// A swatch in the viewport key, using a design-system color token name.
  record LegendEntry(String label, String colorToken) {}

  /// An immutable overlay snapshot, drawn above the design with its optional key.
  record Overlay(List<Primitive> primitives, List<LegendEntry> legend, String caption) {
    public Overlay {
      primitives = List.copyOf(primitives);
      legend = List.copyOf(legend);
      Objects.requireNonNull(caption);
    }

    public Overlay(List<Primitive> primitives, List<LegendEntry> legend) {
      this(primitives, legend, "");
    }

    public Overlay(List<Primitive> primitives) {
      this(primitives, List.of());
    }
  }
}
