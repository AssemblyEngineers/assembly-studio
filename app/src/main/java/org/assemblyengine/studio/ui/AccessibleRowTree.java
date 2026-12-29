package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.beans.PropertyChangeEvent;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleState;
import javax.swing.JTree;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.tree.TreeModel;
import javax.swing.tree.TreePath;
import org.jspecify.annotations.Nullable;

/// Keeps Swing's virtual tree nodes available to assistive technology when they have no row. In JDK
/// 25 the inherited node size query dereferences nullable bounds.
public class AccessibleRowTree extends JTree {
  public AccessibleRowTree(TreeModel model) {
    super(model);
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) accessibleContext = new TreeAccessibility();
    return accessibleContext;
  }

  @Override
  public void setLeadSelectionPath(TreePath path) {
    var previous = getLeadSelectionPath();
    super.setLeadSelectionPath(path);
    if (previous != path && accessibleContext instanceof TreeAccessibility context) {
      context.firePropertyChange(
          AccessibleContext.ACCESSIBLE_ACTIVE_DESCENDANT_PROPERTY,
          context.row(previous, null),
          context.row(path, null));
    }
  }

  /// Swing constructs its nodes directly. Every route out of the tree context must use our node,
  /// including notifications whose recipients can hold onto a row after it disappears.
  private final class TreeAccessibility extends AccessibleJTree {
    @Override
    public @Nullable Accessible getAccessibleChild(int index) {
      var root = rootPath();
      if (root == null || index < 0 || index >= getAccessibleChildrenCount()) return null;
      var path =
          isRootVisible()
              ? root
              : root.pathByAddingChild(getModel().getChild(root.getLastPathComponent(), index));
      return row(path, AccessibleRowTree.this);
    }

    @Override
    public @Nullable Accessible getAccessibleAt(Point point) {
      return row(getClosestPathForLocation(point.x, point.y), null);
    }

    @Override
    public @Nullable Accessible getAccessibleSelection(int index) {
      var root = rootPath();
      return index == 0 && root != null && isPathSelected(root)
          ? row(root, AccessibleRowTree.this)
          : null;
    }

    @Override
    public void treeExpanded(TreeExpansionEvent event) {
      expansionChanged(event, AccessibleState.COLLAPSED, AccessibleState.EXPANDED);
    }

    @Override
    public void treeCollapsed(TreeExpansionEvent event) {
      expansionChanged(event, AccessibleState.EXPANDED, AccessibleState.COLLAPSED);
    }

    private void expansionChanged(
        TreeExpansionEvent event, AccessibleState previous, AccessibleState next) {
      fireVisibleDataPropertyChange();
      var source = row(event.getPath(), null);
      if (source != null) {
        firePropertyChange(
            ACCESSIBLE_STATE_PROPERTY,
            null,
            new PropertyChangeEvent(source, ACCESSIBLE_STATE_PROPERTY, previous, next));
      }
    }

    @Override
    public void firePropertyChange(
        String property, @Nullable Object previous, @Nullable Object next) {
      // JTree's package-private lead notification has no node factory. The public setter
      // republishes this event with the same paths and geometry-safe nodes.
      if (ACCESSIBLE_ACTIVE_DESCENDANT_PROPERTY.equals(property)
          && (isDefaultNode(previous) || isDefaultNode(next))) return;
      super.firePropertyChange(property, previous, next);
    }

    private static boolean isDefaultNode(@Nullable Object value) {
      return value != null && value.getClass() == AccessibleJTreeNode.class;
    }

    private @Nullable TreePath rootPath() {
      var model = getModel();
      var root = model == null ? null : model.getRoot();
      return root == null ? null : new TreePath(root);
    }

    private @Nullable Row row(TreePath path, @Nullable Accessible parent) {
      return path == null ? null : new Row(getModel(), path, parent);
    }

    /// A retained row belongs to the model that supplied its path. Geometry is always live.
    private final class Row extends AccessibleJTreeNode {
      private final TreeModel model;
      private final TreePath path;
      private @Nullable Accessible parent;

      Row(TreeModel model, TreePath path, @Nullable Accessible parent) {
        super(AccessibleRowTree.this, path, parent);
        this.model = model;
        this.path = path;
        this.parent = parent;
      }

      @Override
      public int getAccessibleChildrenCount() {
        return model == null ? 0 : model.getChildCount(path.getLastPathComponent());
      }

      @Override
      public @Nullable Accessible getAccessibleChild(int index) {
        if (index < 0 || index >= getAccessibleChildrenCount()) return null;
        var child = model.getChild(path.getLastPathComponent(), index);
        return new Row(model, path.pathByAddingChild(child), this);
      }

      @Override
      public Accessible getAccessibleParent() {
        if (parent == null) {
          var parentPath = path.getParentPath();
          parent =
              parentPath == null || (!isRootVisible() && parentPath.getParentPath() == null)
                  ? AccessibleRowTree.this
                  : new Row(model, parentPath, null);
        }
        return parent;
      }

      @Override
      public @Nullable Accessible getAccessibleSelection(int index) {
        if (index < 0) return null;
        int count = getAccessibleChildrenCount();
        for (int child = 0, selected = 0; child < count; child++) {
          if (!isAccessibleChildSelected(child)) continue;
          if (selected == index) return getAccessibleChild(child);
          selected++;
        }
        return null;
      }

      @Override
      public @Nullable Rectangle getBounds() {
        if (!hasCurrentRow()) return null;
        for (Component component = AccessibleRowTree.this;
            component != null;
            component = component.getParent()) {
          if (!component.isVisible()) return null;
        }
        return super.getBounds();
      }

      private boolean hasCurrentRow() {
        if (model == null || model != getModel() || getRowForPath(path) < 0) return false;
        // A model listener can query a retained node before the UI's layout cache is updated.
        var current = path;
        for (var ancestor = current.getParentPath();
            ancestor != null;
            ancestor = ancestor.getParentPath()) {
          if (model.getIndexOfChild(ancestor.getLastPathComponent(), current.getLastPathComponent())
              < 0) return false;
          current = ancestor;
        }
        return current.getLastPathComponent() == model.getRoot();
      }

      @Override
      public @Nullable Dimension getSize() {
        var bounds = getBounds();
        return bounds == null ? null : bounds.getSize();
      }

      @Override
      public boolean contains(Point point) {
        return getBounds() != null && super.contains(point);
      }

      @Override
      public @Nullable Point getLocationOnScreen() {
        return AccessibleRowTree.this.isShowing() && getBounds() != null
            ? super.getLocationOnScreen()
            : null;
      }
    }
  }
}
