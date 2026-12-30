package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.JDialog;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.QuickPicker;
import org.jspecify.annotations.Nullable;

/// Searches the elements the engine lists for the site, in the popup the command palette and Go to
/// file share: elements opened lately first, then the best match for the name.
final class ElementNavigator {
  /// How many elements the picker lists at most; a larger site is searched, not scrolled.
  private static final int LIMIT = 1000;

  /// How many recently opened elements are ranked first.
  private static final int RECENT_ELEMENTS = 5;

  private static final QuickPicker.Recents RECENTS = new QuickPicker.Recents(RECENT_ELEMENTS);

  private ElementNavigator() {}

  /// A window's one element picker. Asking again while it is open brings it forward with the
  /// elements it already lists; it closes with the window, after which a pick does nothing.
  static final class Window {
    private final Component parent;
    private final ActionContext actions;
    private @Nullable JDialog dialog;
    private boolean closed;

    /// @param parent the component whose window the picker sits over
    Window(Component parent, ActionContext actions) {
      this.parent = parent;
      this.actions = actions;
    }

    /// Brings the open picker forward, or opens one over `elements` that goes to the pick.
    void show(List<Element> elements, Consumer<Element> open) {
      if (closed) return;
      if (dialog != null && dialog.isDisplayable()) {
        dialog.toFront();
        return;
      }
      dialog =
          ElementNavigator.open(
              parent,
              elements,
              element -> {
                if (!closed) open.accept(element);
              },
              actions);
    }

    void close() {
      closed = true;
      if (dialog != null) dialog.dispose();
    }
  }

  /// Opens the popup over the window that holds `parent` and returns it.
  static JDialog open(Component parent, List<Element> elements, Consumer<Element> open) {
    return open(parent, elements, open, null);
  }

  static JDialog open(
      Component parent,
      List<Element> elements,
      Consumer<Element> open,
      @Nullable ActionContext actions) {
    return createPicker(elements, open, actions).show(parent);
  }

  /// The picker over the engine's elements, not yet in a window.
  static QuickPicker<Element> createPicker(
      List<Element> elements, Consumer<Element> open, @Nullable ActionContext actions) {
    return createPicker(elements, open, actions, RECENTS);
  }

  /// The same picker ranking against a given set of recently opened elements.
  static QuickPicker<Element> createPicker(
      List<Element> elements,
      Consumer<Element> open,
      @Nullable ActionContext actions,
      QuickPicker.Recents recents) {
    var snapshot = List.copyOf(elements);
    var picker =
        new QuickPicker<Element>(
            "elementNavigator",
            "Search elements",
            () -> snapshot,
            Element::name,
            element -> element.kind() + " " + element.path(),
            element -> element.name() + "|" + element.kind() + "|" + element.path(),
            ElementNavigator::cell,
            recents,
            blank ->
                snapshot.isEmpty()
                    ? "No elements are available to go to."
                    : "No elements match your search.",
            element -> {
              open.accept(element);
              return true;
            });
    picker.displayLimit(LIMIT);
    if (actions != null) {
      var engine = Buttons.secondary(Actions.get("engine.settings").name());
      engine.putClientProperty("studio.actionId", "engine.settings");
      engine.setName("elementNavigatorEngine");
      picker.emptyAction(
          engine, snapshot::isEmpty, () -> MenuBars.dispatch(actions, "engine.settings"));
    }
    return picker;
  }

  private static ListRows.Cell cell(Element element) {
    var location = element.path() + ":" + (element.first() + 1);
    return new ListRows.Cell(
        element.name(),
        element.kind() + " · " + location,
        org.assemblyengine.studio.ui.Icons.get("element"),
        false,
        element.name() + " · " + element.kind() + " · " + location);
  }
}
