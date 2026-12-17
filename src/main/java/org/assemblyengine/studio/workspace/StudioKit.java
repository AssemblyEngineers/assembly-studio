package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.LayoutManager;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

final class StudioKit {
  private StudioKit() {}

  static JScrollPane sidebar(JPanel content) {
    var pane =
        new JScrollPane(
            content,
            JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
            JScrollPane.HORIZONTAL_SCROLLBAR_NEVER) {
          @Override
          public Dimension getPreferredSize() {
            var size = content.getPreferredSize();
            if (getHeight() > 0 && size.height > getHeight())
              size.width += getVerticalScrollBar().getPreferredSize().width;
            return size;
          }
        };
    pane.getVerticalScrollBar().setUnitIncrement(px("toolbar-button"));
    pane.setBorder(null);
    return pane;
  }

  static JPanel surface(LayoutManager layout, String tone) {
    return StudioTheme.bg(new StudioPanel(layout), tone);
  }

  static JPanel bar(Component... items) {
    var bar = surface(new BorderLayout(), "surface-panel");
    bar.setBorder(Ui.pad(px("space-4"), px("space-8"), px("space-4"), px("space-8")));
    bar.add(Ui.row(px("space-4"), items));
    return bar;
  }

  static Prose copy(String text) {
    var label = Prose.small(text, "text-secondary");
    label.setFocusable(false);
    label.setWidthHint(px("dock-properties-min-width") - 2 * px("space-32"));
    return label;
  }

  static Command command(ActionContext owner, String id, String name, String icon) {
    return new Command(owner, id, name, icon, false);
  }

  static final class Command extends Buttons.WorkspaceButton {
    private final String id;
    private final ActionContext owner;
    private String hint;
    private java.util.function.BooleanSupplier handled = () -> false;

    void beforeDispatch(java.util.function.BooleanSupplier intercept) {
      handled = intercept;
    }

    Command(ActionContext owner, String id, String name, String icon, boolean vertical) {
      super(vertical);
      this.owner = owner;
      this.id = id;
      presentation(name, icon);
      setName(id);
      putClientProperty("studio.actionId", id);
      var action = Actions.has(id) ? Actions.get(id) : null;
      hint =
          action == null
              ? name
              : action.name() + (action.keyText().isEmpty() ? "" : " (" + action.keyText() + ")");
      setToolTipText(hint);
      addActionListener(event -> {
        if (!handled.getAsBoolean()) MenuBars.dispatch(owner, id);
      });
    }

    String refresh() {
      var reason = Availability.of(owner, id).reason();
      setEnabled(reason == null);
      showHelp(reason == null ? hint : Html.literal(reason));
      return reason == null ? "" : reason;
    }

    void describe(String description) {
      hint = description;
      showHelp(description);
    }

    private void showHelp(String description) {
      setToolTipText(description);
      getAccessibleContext().setAccessibleDescription(description);
    }
  }
}
