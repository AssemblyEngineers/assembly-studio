package org.assemblyengine.studio;

import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleExtendedText;
import javax.accessibility.AccessibleRole;
import javax.accessibility.AccessibleText;
import javax.swing.JComboBox;
import javax.swing.plaf.basic.ComboPopup;
import javax.swing.text.JTextComponent;

/// Walks the accessibility tree the way a screen reader does, through each node's accessible
/// children, and reports every accessible text that belongs to a component that is not showing.
///
/// A window in a test has no screen, so "showing" is the chain of `isVisible` from the walked root
/// down to the component, which is what a window being shown would make of it.
public final class AccessibleTreeProbe {
  private static final Set<AccessibleRole> NAMED_CONTROL_ROLES =
      Set.of(
          AccessibleRole.PUSH_BUTTON,
          AccessibleRole.TOGGLE_BUTTON,
          AccessibleRole.CHECK_BOX,
          AccessibleRole.RADIO_BUTTON,
          AccessibleRole.COMBO_BOX,
          AccessibleRole.SPIN_BOX);

  private AccessibleTreeProbe() {}

  /// What a screen reader would hear from a component that is not showing, one line per text.
  public static List<String> leaks(Component root) {
    var found = new ArrayList<String>();
    visit(root, root.isVisible(), root.getClass().getSimpleName(), found, 0);
    return found;
  }

  /// Every name, description and text a screen reader would reach below `root` through accessible
  /// children, showing or not, in tree order.
  public static List<String> heard(Component root) {
    var heard = new ArrayList<String>();
    gather(root, heard, 0);
    return heard;
  }

  private static void gather(Object node, List<String> heard, int depth) {
    if (!(node instanceof Accessible accessible) || node instanceof ComboPopup || depth > 200) {
      return;
    }
    var context = accessible.getAccessibleContext();
    if (context == null) return;
    for (var text : spoken(context)) heard.add(text);
    int count = context.getAccessibleChildrenCount();
    for (int i = 0; i < count; i++) gather(context.getAccessibleChild(i), heard, depth + 1);
  }

  /// The showing controls a screen reader cannot name: buttons, toggles, boxes and editable text
  /// with no accessible name.
  public static List<String> unnamed(Component root) {
    var found = new ArrayList<String>();
    controls(root, root.getClass().getSimpleName(), found, 0, AccessibleTreeProbe::missingName);
    return found;
  }

  /// The showing Inspector-style controls that show a value a screen reader would not read: an
  /// empty text field with a placeholder, and a combo box whose selected row has no name.
  public static List<String> unvalued(Component root) {
    var found = new ArrayList<String>();
    controls(root, root.getClass().getSimpleName(), found, 0, AccessibleTreeProbe::missingValue);
    return found;
  }

  private static void controls(
      Object node,
      String path,
      List<String> found,
      int depth,
      BiFunction<Object, AccessibleContext, String> issue) {
    if (!(node instanceof Accessible accessible) || node instanceof ComboPopup || depth > 200) {
      return;
    }
    var context = accessible.getAccessibleContext();
    // This audit prunes hidden branches. The leak audit still walks them.
    if (context == null || (node instanceof Component component && !component.isVisible())) return;
    var where = path + " > " + describe(node);
    var problem = issue.apply(node, context);
    if (problem != null) found.add(problem + "  [" + where + "]");
    int count = context.getAccessibleChildrenCount();
    for (int i = 0; i < count; i++)
      controls(context.getAccessibleChild(i), where, found, depth + 1, issue);
  }

  private static String missingName(Object node, AccessibleContext context) {
    var role = context.getAccessibleRole();
    boolean control =
        (role != null && NAMED_CONTROL_ROLES.contains(role))
            || (node instanceof JTextComponent text && text.isEditable());
    return control && blank(context.getAccessibleName()) ? "no name" : null;
  }

  private static String missingValue(Object node, AccessibleContext context) {
    if (node instanceof JComboBox<?>) {
      var selection = context.getAccessibleSelection();
      Accessible row = selection == null ? null : selection.getAccessibleSelection(0);
      var chosen = row == null ? null : row.getAccessibleContext();
      return chosen == null || blank(chosen.getAccessibleName())
          ? "selected row has no name"
          : null;
    }
    if (node instanceof JTextComponent text
        && text.isEditable()
        && text.getText().isEmpty()
        && text.getClientProperty("JTextField.placeholderText") instanceof String placeholder
        && !placeholder.isBlank()) {
      var spoken = context.getAccessibleText();
      var heard =
          spoken == null || spoken.getCharCount() == 0
              ? ""
              : ((AccessibleExtendedText) spoken).getTextRange(0, spoken.getCharCount());
      if (!heard.equals(placeholder))
        return "shows \"" + placeholder + "\" but says \"" + heard + "\"";
    }
    return null;
  }

  private static boolean blank(String text) {
    return text == null || text.isBlank();
  }

  private static void visit(
      Object node, boolean showing, String path, List<String> found, int depth) {
    // A combo box's choices are its value, which a screen reader reads from the closed box.
    if (!(node instanceof Accessible accessible) || node instanceof ComboPopup || depth > 200) {
      return;
    }
    var context = accessible.getAccessibleContext();
    if (context == null) return;
    boolean here = showing && (!(node instanceof Component component) || component.isVisible());
    var where = path + " > " + describe(node) + (showing && !here ? " <<HIDDEN>>" : "");
    if (!here) {
      for (var text : spoken(context)) found.add(text + "  [" + where + "]");
    }
    int count = context.getAccessibleChildrenCount();
    for (int i = 0; i < count; i++)
      visit(context.getAccessibleChild(i), here, where, found, depth + 1);
  }

  private static String describe(Object node) {
    var name = node instanceof Component component ? component.getName() : null;
    return node.getClass().getSimpleName() + (name == null ? "" : "#" + name);
  }

  private static List<String> spoken(AccessibleContext context) {
    var heard = new ArrayList<String>();
    add(heard, "name", context.getAccessibleName());
    add(heard, "description", context.getAccessibleDescription());
    var text = context.getAccessibleText();
    if (text != null && text.getCharCount() > 0) {
      var all =
          text instanceof AccessibleExtendedText extended
              ? extended.getTextRange(0, text.getCharCount())
              : text.getAtIndex(AccessibleText.SENTENCE, 0);
      add(heard, "text", all);
    }
    return heard;
  }

  private static void add(List<String> heard, String kind, String value) {
    if (value != null && !value.isBlank()) heard.add(kind + " \"" + value + "\"");
  }
}
