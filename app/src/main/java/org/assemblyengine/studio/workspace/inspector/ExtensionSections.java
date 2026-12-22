package org.assemblyengine.studio.workspace.inspector;

import java.awt.BorderLayout;
import java.awt.Container;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Contributions.InspectorSection;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The sections extensions contribute to the Inspector, each under one id.
///
/// A titled section goes in the list below the element's facts, or below the empty state when no
/// element is shown. A state section shares the state line, and a message section the repair slot.
/// Each returned [Registration] removes exactly the section it added, and a slot left with no
/// section hides. Sections stand in the order of their modules, whenever each was added.
final class ExtensionSections {
  // The client property that keeps a section's module order.
  private static final String ORDER = "studio.moduleOrder";
  private final MessageSlots slots;
  private final JPanel list = new StudioPanel();
  private final Map<String, JComponent> sections = new LinkedHashMap<>();
  private boolean selectionShown = true;

  ExtensionSections(MessageSlots slots) {
    this.slots = slots;
    list.setOpaque(false);
    list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
    list.setVisible(false);
  }

  /// Adds `section` under `id`, which no other section may have.
  ///
  /// @param order the module's place among the loaded modules
  /// @param state whether the section belongs on the state line
  /// @param message whether the section is a repair message
  Registration add(
      String id,
      String componentId,
      int order,
      String title,
      JComponent section,
      boolean state,
      boolean message) {
    if (sections.containsKey(id))
      throw new IllegalArgumentException("Duplicate inspector section " + id);
    var target = state ? slots.stateLine() : message ? slots.repairMessage() : list;
    var wrapper = wrap(id, componentId, title, section, state || message);
    sections.put(id, wrapper);
    // A section loses this ancestor on removal, while moving the host between cards keeps it.
    target.putClientProperty(InspectorSection.class, Boolean.TRUE);
    wrapper.putClientProperty(ORDER, order);
    target.add(wrapper, placeFor(target, order));
    target.setVisible(target != slots.repairMessage() || !slots.showsFinding());
    target.revalidate();
    return () -> {
      if (!sections.remove(id, wrapper)) return;
      target.remove(wrapper);
      target.setVisible(target.getComponentCount() != 0);
      target.revalidate();
      target.repaint();
    };
  }

  // After the sections of this module and of every module before it.
  private static int placeFor(Container target, int order) {
    int at = target.getComponentCount();
    while (at > 0
        && target.getComponent(at - 1) instanceof JComponent section
        && section.getClientProperty(ORDER) instanceof Integer other
        && other > order) at--;
    return at;
  }

  /// Says whether the Inspector shows the selected element. A module's section can only read the
  /// window's selection, so it describes the selected element: a held Inspector showing another
  /// element, or nothing selected, hides every section rather than show another element's state
  /// beside the one held.
  void selectionShown(boolean shown) {
    if (selectionShown == shown) return;
    selectionShown = shown;
    for (var target : List.of(slots.stateLine(), slots.repairMessage(), list)) {
      target.revalidate();
      target.repaint();
    }
  }

  private JComponent wrap(
      String id, String componentId, String title, JComponent section, boolean bare) {
    String extensionName =
        MemberNames.label(componentId.substring(componentId.lastIndexOf('.') + 1));
    String attribution = "From the " + extensionName + " extension";
    var wrapper =
        new StudioPanel(new BorderLayout()) {
          @Override
          public boolean isVisible() {
            return super.isVisible() && section.isVisible() && selectionShown;
          }
        };
    wrapper.setOpaque(false);
    if (bare) {
      wrapper.add(section);
    } else {
      var header = Ui.title(Html.literal(title));
      header.setName("extension-inspector-heading-" + id);
      header.setToolTipText(Html.literal(attribution));
      header.getAccessibleContext().setAccessibleDescription(attribution);
      wrapper.add(Ui.column(StudioTheme.px("space-4"), header, section));
    }
    wrapper.setName("extension-inspector-" + id);
    if (!bare)
      wrapper.setBorder(
          BorderFactory.createCompoundBorder(
              Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0),
              Ui.pad(StudioTheme.px("space-6"), 0, StudioTheme.px("space-4"), 0)));
    wrapper.getAccessibleContext().setAccessibleName(title);
    wrapper.getAccessibleContext().setAccessibleDescription(attribution);
    return wrapper;
  }

  /// Moves the titled sections under the element's facts, or below the empty state.
  void place(boolean hasElement, Container details, Container empty) {
    var parent = hasElement ? details : empty;
    if (list.getParent() == parent) return;
    int inset = hasElement ? 0 : PaneContent.inset();
    list.setBorder(Ui.pad(0, inset, 0, inset));
    parent.add(list, hasElement ? BorderLayout.NORTH : BorderLayout.SOUTH);
  }
}
