package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Container;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.jspecify.annotations.Nullable;

/// The controls of one rendered tree of a form, by setting, by exact address and by shape row.
///
/// A form builds a new index for each render, so a lookup answers only for the tree being built. A
/// control kept from an earlier tree is never found here, and the form's focus and save handling
/// rely on that to tell a current control from a detached one.
final class RenderedControls {
  /// A name locates the control within its row. The address prevents a matching name elsewhere from
  /// inheriting either an edit or a queued save.
  record FocusTarget(String name, @Nullable ShapeId row, @Nullable ShapeId address) {
    boolean pointInPath() {
      return address != null
          && row != null
          && row.row() < 0
          && address.row() >= 0
          && address.field() == null;
    }
  }

  private final Container form;
  private final Map<String, JComponent> focusTargets = new HashMap<>();
  private final Map<ShapeId, JComponent> addressTargets = new HashMap<>();
  private final Map<ShapeId, JPanel> shapeRows = new HashMap<>();
  private final Map<ShapeId, JButton> shapeRemoves = new HashMap<>();
  private @Nullable JButton addSetting;
  private @Nullable JButton adoptSetting;

  RenderedControls(Container form) {
    this.form = form;
  }

  /// The control that takes focus for a setting, or null.
  @Nullable JComponent focus(@Nullable String member) {
    return focusTargets.get(member);
  }

  @Nullable JComponent focusOrDefault(String member, @Nullable JComponent fallback) {
    return focusTargets.getOrDefault(member, fallback);
  }

  void putFocus(String member, @Nullable JComponent target) {
    focusTargets.put(member, target);
  }

  void putFocusIfAbsent(String member, JComponent target) {
    focusTargets.putIfAbsent(member, target);
  }

  /// The control at an exact address, or null.
  @Nullable JComponent address(@Nullable ShapeId address) {
    return addressTargets.get(address);
  }

  void putAddress(@Nullable ShapeId address, @Nullable JComponent target) {
    addressTargets.put(address, target);
  }

  @Nullable JPanel shapeRow(ShapeId id) {
    return shapeRows.get(id);
  }

  boolean hasShapeRow(ShapeId id) {
    return shapeRows.containsKey(id);
  }

  void putShapeRow(ShapeId id, JPanel row) {
    shapeRows.put(id, row);
  }

  void forEachShapeRow(BiConsumer<ShapeId, JPanel> action) {
    shapeRows.forEach(action);
  }

  @Nullable JButton shapeRemove(ShapeId id) {
    return shapeRemoves.get(id);
  }

  void putShapeRemove(ShapeId id, JButton remove) {
    shapeRemoves.put(id, remove);
  }

  /// Add setting or Add site setting, when this tree shows it.
  @Nullable JButton addSetting() {
    return addSetting;
  }

  void addSetting(JButton button) {
    addSetting = button;
  }

  /// The one-step Adopt matching blocks control of a cells element, when it is unset.
  @Nullable JButton adoptSetting() {
    return adoptSetting;
  }

  void adoptSetting(JButton button) {
    adoptSetting = button;
  }

  /// Whether a control belongs to the form's current tree. Add setting can sit in the host's header
  /// instead of the form.
  boolean owns(Component c) {
    return c == addSetting && c.getParent() != null || SwingUtilities.isDescendingFrom(c, form);
  }

  @Nullable FocusTarget focusTarget(@Nullable Component component) {
    if (component == null || component.getName() == null || !owns(component)) return null;
    var row =
        shapeRows.entrySet().stream()
            .filter(entry -> SwingUtilities.isDescendingFrom(component, entry.getValue()))
            .map(Map.Entry::getKey)
            .findFirst()
            .orElse(null);
    var address =
        addressTargets.entrySet().stream()
            .filter(entry -> component == entry.getValue())
            .map(Map.Entry::getKey)
            .findFirst()
            .orElse(row);
    if (component instanceof JComponent c && c.getClientProperty("address") instanceof ShapeId id)
      address = id;
    return new FocusTarget(component.getName(), row, address);
  }

  /// The control in this tree that stands where `target` stood in an earlier one, or null.
  @Nullable JComponent focusDestination(@Nullable FocusTarget target) {
    if (target == null) return null;
    if (target.equals(focusTarget(addSetting))) return addSetting;
    if (target.equals(focusTarget(adoptSetting))) return adoptSetting;
    var exact = addressTargets.get(target.address());
    if (target.equals(focusTarget(exact))) return exact;
    Container scope = target.row() == null ? form : shapeRows.get(target.row());
    if (scope == null) return null;
    var found =
        target.name().equals(scope.getName()) && scope instanceof JComponent self
            ? self
            : named(scope, target.name());
    if (!target.equals(focusTarget(found))) return null;
    // Only a picker with nothing picked owns focus by its own name. Its successor may be a list.
    return found instanceof PicturePicker || found instanceof ReferenceList
        ? MemberInputs.landing(found)
        : found;
  }

  private static @Nullable JComponent named(Container parent, String name) {
    for (var c : parent.getComponents()) {
      if (c instanceof JComponent found && name.equals(c.getName())) return found;
      if (c instanceof Container child) {
        var found = named(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
