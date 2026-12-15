package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.Point;
import java.beans.PropertyChangeEvent;
import java.util.ArrayList;
import java.util.List;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleComponent;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleState;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import org.junit.jupiter.api.Test;

class AccessibleRowTreeTest {
  @Test
  void cachedNodesFollowCardVisibilityAndModelBinding() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var leaf = new DefaultMutableTreeNode("Footing");
      var branch = node("Pier", leaf);
      var root = node("Site", branch);
      var tree = new AccessibleRowTree(new DefaultTreeModel(root));
      tree.setRootVisible(false);
      var layout = new CardLayout();
      var cards = new JPanel(layout);
      cards.add(new JScrollPane(tree), "site");
      cards.add(new JPanel(), "message");
      var path = new TreePath(leaf.getPath());
      tree.expandPath(path.getParentPath());
      var context = tree.getAccessibleContext();
      var element = context.getAccessibleChild(0).getAccessibleContext();
      var row = component(element.getAccessibleChild(0));
      var size = tree.getPathBounds(path).getSize();
      assertEquals(size, row.getSize());

      layout.show(cards, "message");
      assertEquals(size, tree.getPathBounds(path).getSize(), "the tree still has its layout");
      assertNull(row.getBounds());
      assertNull(row.getSize());
      assertNull(row.getLocation());
      assertNull(row.getLocationOnScreen());
      assertFalse(row.contains(new Point()));
      layout.show(cards, "site");
      assertEquals(size, row.getSize());

      tree.setModel(new DefaultTreeModel(root));
      tree.expandPath(path.getParentPath());
      var rebound = context.getAccessibleChild(0).getAccessibleContext();
      assertEquals(size, component(rebound.getAccessibleChild(0)).getSize());
      assertNull(row.getSize());
      assertNull(component(element.getAccessibleChild(0)).getSize());
    });
  }

  @Test
  void hitTestingSelectionAndNotificationsExposeRowsWithTheSameGeometryRules() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var leaf = new DefaultMutableTreeNode("Footing");
      var branch = node("Pier", leaf);
      var model = new DefaultTreeModel(node("Site", branch));
      var tree = new AccessibleRowTree(model);
      tree.setRootVisible(false);
      var context = tree.getAccessibleContext();
      var events = new ArrayList<PropertyChangeEvent>();
      context.addPropertyChangeListener(events::add);
      var path = new TreePath(leaf.getPath());
      var bounds = tree.getPathBounds(path.getParentPath());
      var element = context.getAccessibleComponent().getAccessibleAt(bounds.getLocation());
      assertSame(tree, element.getAccessibleContext().getAccessibleParent());
      assertEquals(bounds, component(element).getBounds());

      var actions = element.getAccessibleContext().getAccessibleAction();
      assertTrue(actions.doAccessibleAction(0));
      assertTrue(tree.isExpanded(path.getParentPath()));
      var expanded = lastEvent(events, AccessibleContext.ACCESSIBLE_STATE_PROPERTY);
      var expandedRow = component((Accessible) expanded.getSource());
      assertEquals(AccessibleState.EXPANDED, expanded.getNewValue());
      assertEquals(bounds, expandedRow.getBounds());

      events.clear();
      tree.setSelectionPath(path);
      var selected =
          element.getAccessibleContext().getAccessibleSelection().getAccessibleSelection(0);
      var leadChanges =
          events.stream()
              .filter(event ->
                  AccessibleContext.ACCESSIBLE_ACTIVE_DESCENDANT_PROPERTY.equals(
                      event.getPropertyName()))
              .toList();
      assertEquals(1, leadChanges.size());
      var active = (Accessible) leadChanges.getFirst().getNewValue();
      assertEquals("Footing", active.getAccessibleContext().getAccessibleName());
      assertEquals(tree.getPathBounds(path).getSize(), component(selected).getSize());
      assertEquals(tree.getPathBounds(path).getSize(), component(active).getSize());
      assertEquals(
          bounds, component(active.getAccessibleContext().getAccessibleParent()).getBounds());

      assertTrue(actions.doAccessibleAction(0));
      assertNull(component(active).getSize());
      assertNull(component(selected).getSize());

      var reportedOnRemoval = new ArrayList<Dimension>();
      context.addPropertyChangeListener(event -> {
        if (AccessibleContext.ACCESSIBLE_VISIBLE_DATA_PROPERTY.equals(event.getPropertyName())) {
          reportedOnRemoval.add(expandedRow.getSize());
        }
      });
      model.removeNodeFromParent(branch);
      assertEquals(1, reportedOnRemoval.size());
      assertNull(reportedOnRemoval.getFirst());
      assertNull(expandedRow.getSize());
      assertNull(component(element).getSize());
    });
  }

  private static DefaultMutableTreeNode node(String label, DefaultMutableTreeNode child) {
    var node = new DefaultMutableTreeNode(label);
    node.add(child);
    return node;
  }

  private static AccessibleComponent component(Accessible row) {
    return row.getAccessibleContext().getAccessibleComponent();
  }

  private static PropertyChangeEvent lastEvent(List<PropertyChangeEvent> events, String property) {
    return events.reversed().stream()
        .filter(event -> event.getPropertyName().equals(property))
        .findFirst()
        .orElseThrow();
  }
}
