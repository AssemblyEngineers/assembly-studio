package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleAction;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.accessibility.AccessibleState;
import javax.accessibility.AccessibleStateSet;
import org.jspecify.annotations.Nullable;

/// The grips the 3D pane reports to assistive technology as children after its components: the
/// selected shape's visible handles first, then an active tool's, under one ordinal.
///
/// The node made for an ordinal stays that ordinal's node and reads its grip each time it is asked,
/// so a reader that holds a node follows whichever grip is now in that place. A node past the end
/// reads as an unavailable "Handle". Either layer may be missing, as it is while the pane opens.
/// Only the event thread asks.
final class AccessibleGrips {
  private final Accessible parent;
  private final Supplier<HandleLayer> shapes;
  private final Supplier<ToolLayer> tools;
  private final List<Grip> nodes = new ArrayList<>();
  private int reportedCount;

  AccessibleGrips(Accessible parent, Supplier<HandleLayer> shapes, Supplier<ToolLayer> tools) {
    this.parent = parent;
    this.shapes = shapes;
    this.tools = tools;
    reportedCount = count();
  }

  int count() {
    var tool = tools.get();
    return shapeCount() + (tool == null ? 0 : tool.accessibleHandleCount());
  }

  /// The node for `ordinal`, or null past the last grip.
  @Nullable Accessible node(int ordinal) {
    if (ordinal < 0 || ordinal >= count()) return null;
    while (nodes.size() <= ordinal) nodes.add(new Grip(nodes.size()));
    return nodes.get(ordinal);
  }

  /// Tells `context`, the parent's, when the number of grips changed, and every node made so far
  /// that its grip may have.
  void changed(AccessibleContext context) {
    int next = count();
    if (next != reportedCount) {
      context.firePropertyChange(AccessibleContext.ACCESSIBLE_CHILD_PROPERTY, reportedCount, next);
      reportedCount = next;
    }
    for (int ordinal = 0; ordinal < Math.min(next, nodes.size()); ordinal++)
      nodes.get(ordinal).context.changed();
  }

  private int shapeCount() {
    var shape = shapes.get();
    return shape == null ? 0 : shape.accessibleHandleCount();
  }

  private boolean isTool(int ordinal) {
    return ordinal >= shapeCount();
  }

  /// The grip's index within its own layer, or -1 when no grip is at `ordinal`.
  private int indexOf(int ordinal) {
    if (ordinal < 0) return -1;
    int shapeGrips = shapeCount();
    if (ordinal < shapeGrips) return shapes.get().accessibleHandleIndex(ordinal);
    var tool = tools.get();
    return tool == null ? -1 : tool.accessibleHandleIndex(ordinal - shapeGrips);
  }

  private final class Grip implements Accessible {
    private final GripContext context;

    Grip(int ordinal) {
      context = new GripContext(ordinal);
      context.setAccessibleParent(parent);
    }

    @Override
    public AccessibleContext getAccessibleContext() {
      return context;
    }
  }

  private final class GripContext extends AccessibleContext {
    private final int ordinal;

    GripContext(int ordinal) {
      this.ordinal = ordinal;
    }

    @Override
    public String getAccessibleName() {
      int index = indexOf(ordinal);
      if (index < 0) return "Handle";
      return isTool(ordinal)
          ? tools.get().accessibleHandleName(index)
              + ": "
              + tools.get().accessibleHandleValue(index)
          : shapes.get().accessibleHandleName(index)
              + ": "
              + shapes.get().accessibleHandleValue(index);
    }

    @Override
    public String getAccessibleDescription() {
      int index = indexOf(ordinal);
      if (index < 0) return "";
      return isTool(ordinal)
          ? tools.get().accessibleHandleDescription(index)
          : shapes.get().accessibleHandleDescription(index);
    }

    @Override
    public AccessibleRole getAccessibleRole() {
      return AccessibleRole.PUSH_BUTTON;
    }

    @Override
    public AccessibleStateSet getAccessibleStateSet() {
      var states = new AccessibleStateSet();
      states.add(AccessibleState.FOCUSABLE);
      int index = indexOf(ordinal);
      if (index < 0) return states;
      states.add(AccessibleState.VISIBLE);
      boolean tool = isTool(ordinal);
      var unavailable =
          tool
              ? tools.get().accessibleHandleUnavailableReason(index)
              : shapes.get().accessibleHandleUnavailableReason(index);
      if (unavailable == null) states.add(AccessibleState.ENABLED);
      boolean focused =
          tool
              ? tools.get().accessibleHandleFocused(index)
              : shapes.get().accessibleHandleFocused(index);
      if (focused) states.add(AccessibleState.FOCUSED);
      return states;
    }

    @Override
    public int getAccessibleIndexInParent() {
      return parent.getAccessibleContext().getAccessibleChildrenCount() - count() + ordinal;
    }

    @Override
    public int getAccessibleChildrenCount() {
      return 0;
    }

    @Override
    public @Nullable Accessible getAccessibleChild(int index) {
      return null;
    }

    @Override
    public Locale getLocale() {
      return parent.getAccessibleContext().getLocale();
    }

    @Override
    public AccessibleAction getAccessibleAction() {
      return new AccessibleAction() {
        @Override
        public int getAccessibleActionCount() {
          return indexOf(ordinal) < 0 ? 0 : 1;
        }

        @Override
        public @Nullable String getAccessibleActionDescription(int index) {
          return index == 0 && indexOf(ordinal) >= 0 ? "Focus handle" : null;
        }

        @Override
        public boolean doAccessibleAction(int index) {
          int grip = indexOf(ordinal);
          if (index != 0 || grip < 0) return false;
          if (isTool(ordinal)) tools.get().focusAccessibleHandle(grip);
          else shapes.get().focusAccessibleHandle(grip);
          return true;
        }
      };
    }

    void changed() {
      firePropertyChange(AccessibleContext.ACCESSIBLE_NAME_PROPERTY, null, getAccessibleName());
      firePropertyChange(
          AccessibleContext.ACCESSIBLE_DESCRIPTION_PROPERTY, null, getAccessibleDescription());
      firePropertyChange(
          AccessibleContext.ACCESSIBLE_STATE_PROPERTY, null, getAccessibleStateSet());
    }
  }
}
