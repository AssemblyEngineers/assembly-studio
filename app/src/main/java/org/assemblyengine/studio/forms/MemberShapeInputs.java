package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JTextField;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.kit.BoxField;
import org.assemblyengine.studio.ui.kit.CoordinateField;
import org.assemblyengine.studio.ui.kit.FormRow;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.jspecify.annotations.Nullable;

/// Exact coordinate editors for boxes and point lists.
///
/// A coordinate commit submits the whole shape with one axis changed, and names that axis's input
/// as the edit's text field, so a refusal and the save feedback stay on the input that changed.
/// Each coordinate's range follows the site's bounds whenever the form refreshes them.
final class MemberShapeInputs {
  /// One shape to edit.
  ///
  /// @param footprint whether the shape lies on the ground, so its Y is not edited
  /// @param disabled why the shape cannot be edited, or null
  record Shape(
      ShapeId id,
      String name,
      MemberValue geometry,
      boolean footprint,
      @Nullable String disabled) {}

  /// The form's part in a point list's rows.
  interface Rows {
    /// The button that removes one point, or null when the list cannot lose points here.
    @Nullable JComponent removePoint(ShapeId path, int index, @Nullable ShapeId pointAddress);

    /// Registers the input that a horizontal point's address reveals.
    void address(@Nullable ShapeId address, JComponent target);
  }

  private final Supplier<@Nullable Span> bounds;
  private final Consumer<String> actions;
  private final Consumer<Runnable> refreshOnAvailability;

  /// @param bounds the site's bounds, or null while they are unknown
  /// @param refreshOnAvailability keeps a refresh until the form's next render
  MemberShapeInputs(
      Supplier<@Nullable Span> bounds,
      Consumer<String> actions,
      Consumer<Runnable> refreshOnAvailability) {
    this.bounds = bounds;
    this.actions = actions;
    this.refreshOnAvailability = refreshOnAvailability;
  }

  /// @param open whether the editor's inputs are still current; a commit after that is dropped
  JComponent create(
      Shape shape, Rows rows, BooleanSupplier open, Consumer<MemberInputs.Edit> save) {
    Consumer<MemberInputs.Edit> current =
        edit -> {
          if (open.getAsBoolean()) save.accept(edit);
        };
    return switch (shape.geometry()) {
      case MemberValue.BoxValue box -> box(shape, box, current);
      case MemberValue.PositionsValue positions ->
          positions(shape, positions.points(), rows, current);
      default -> throw new IllegalArgumentException("Not a shape");
    };
  }

  private BoxField box(Shape shape, MemberValue.BoxValue box, Consumer<MemberInputs.Edit> save) {
    var lo = box.span().min();
    var hi = box.span().max();
    var name = shape.name();
    var editor =
        new BoxField(
            name,
            new BoxField.Point(lo.x(), lo.y(), lo.z()),
            new BoxField.Point(hi.x(), hi.y(), hi.z()));
    configure(editor.minimum(), name + " Min", shape.footprint(), shape.disabled());
    configure(editor.maximum(), name + " Max", shape.footprint(), shape.disabled());
    editor.onCommit((min, max) -> {
      var low = new Point(min.x(), min.y(), min.z());
      var high = new Point(max.x(), max.y(), max.z());
      var changed = !low.equals(lo) ? editor.minimum() : editor.maximum();
      var old = !low.equals(lo) ? lo : hi;
      var next = !low.equals(lo) ? low : high;
      int axis = old.x() != next.x() ? 0 : old.y() != next.y() ? 1 : 2;
      save.accept(
          edit(shape, changed.axis(axis).input(), new MemberValue.BoxValue(new Span(low, high))));
    });
    return editor;
  }

  private JComponent positions(
      Shape shape, List<Point> points, Rows rows, Consumer<MemberInputs.Edit> save) {
    var id = shape.id();
    boolean horizontal = shape.footprint();
    var lines = new ArrayList<Component>();
    for (int i = 0; i < points.size(); i++) {
      int index = i;
      var point = points.get(i);
      String label = "Point " + (i + 1);
      String title = shape.name() + " " + label;
      var editor = new CoordinateField(title, point.x(), point.y(), point.z());
      var pointAddress = horizontal ? new ShapeId(id.member(), index, null) : null;
      configure(editor, title, horizontal, shape.disabled());
      editor.onCommit((axis, value) -> {
        // A horizontal edit replaces one coordinate in the full authored point.
        if (horizontal && axis == 1) return;
        save.accept(
            edit(
                shape,
                editor.axis(axis).input(),
                MemberCollections.setCoordinate(points, index, axis, value)));
      });
      // A horizontal point has an address.
      var field =
          horizontal
              ? horizontalPoint(
                  editor, Objects.requireNonNull(pointAddress), title, point.y(), rows)
              : editor;
      var line = new FormRow(label, field);
      var remove = rows.removePoint(id, index, pointAddress);
      if (remove != null) line.setMeta(remove);
      lines.add(line);
    }
    return Ui.column(StudioTheme.px("space-4"), lines.toArray(Component[]::new));
  }

  private static MemberInputs.Edit edit(Shape shape, JTextField input, MemberValue next) {
    return new MemberInputs.Edit(shape.id(), input, null, next, false);
  }

  private static JComponent horizontalPoint(
      CoordinateField editor, ShapeId address, String title, long y, Rows rows) {
    var x = editor.axis(0).input();
    x.putClientProperty("address", address);
    editor.axis(2).input().putClientProperty("address", address);
    rows.address(address, x);
    var sourceY = Prose.small("Y " + y + " in file", "text-secondary");
    sourceY.setName("source-y-" + address.member() + "-" + address.row());
    sourceY.setFocusable(false);
    sourceY.getAccessibleContext().setAccessibleName(title + " Y in file, " + y);
    String reason = "Only X and Z shape the path. Y stays as written.";
    sourceY.getAccessibleContext().setAccessibleDescription(reason);
    sourceY.setToolTipText(reason);
    return Ui.column(StudioTheme.px("space-2"), editor, sourceY);
  }

  private void configure(
      CoordinateField coordinates, String title, boolean hideY, @Nullable String disabled) {
    for (int axis = 0; axis < 3; axis++) {
      int index = axis;
      NumberField number = coordinates.axis(axis);
      var input = number.input();
      input.putClientProperty("studio.numberField", number);
      input.setName(title + " " + "XYZ".charAt(axis));
      String written = input.getText();
      ValueControl.designUndo(input, () -> written, actions);
      if (hideY && axis == 1) coordinates.setAxisVisible(axis, false);
      if (disabled != null) number.setDisabledReason(disabled);
      refreshOnAvailability.accept(() -> {
        var site = bounds.get();
        if (site == null) {
          number.clearRange();
          return;
        }
        var lo = site.min();
        var hi = site.max();
        number.setRange(
            index == 0 ? lo.x() : index == 1 ? lo.y() : lo.z(),
            index == 0 ? hi.x() : index == 1 ? hi.y() : hi.z());
      });
    }
  }
}
