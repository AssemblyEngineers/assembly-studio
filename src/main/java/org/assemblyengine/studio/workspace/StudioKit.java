package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.LayoutManager;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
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
import org.jspecify.annotations.Nullable;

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
            if (!content.isVisible()) return new Dimension();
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

  static JPanel surface(@Nullable LayoutManager layout, String tone) {
    return StudioTheme.bg(new StudioPanel(layout), tone);
  }

  static JPanel bar(Component... items) {
    var bar = surface(new BorderLayout(), "surface-panel");
    bar.setBorder(Ui.pad(px("space-4"), px("space-8"), px("space-4"), px("space-8")));
    bar.add(Ui.row(px("space-4"), items));
    return bar;
  }

  /// A pane's one header row: as tall as the editor's tabs and the viewport's modes beside it.
  static JPanel head(Component... items) {
    var head = surface(new BorderLayout(), "surface-header");
    head.setBorder(Ui.pad(0, px("space-12"), 0, px("space-4")));
    head.setPreferredSize(new Dimension(0, px("header-height")));
    head.add(Ui.row(px("space-2"), items));
    return head;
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

  /// An icon alone, for a header where the viewport or list needs the room. Its name is the tooltip
  /// and the accessible name.
  static Command compact(ActionContext owner, String id, String name, String icon) {
    var button = command(owner, id, name, icon);
    button.setText("");
    button.setBorder(Ui.pad(px("space-6"), px("space-6"), px("space-6"), px("space-6")));
    return button;
  }

  /// Brings every command button under `root` up to date, shown or not. A button hidden for this
  /// kind of site is asked again as well, because the question has two parts.
  static void refreshCommands(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof Command command) command.refresh();
      else if (child instanceof Container nested) refreshCommands(nested);
    }
  }

  /// What a button says when its next press depends on a choice.
  record Words(String label, String help) {}

  /// A button for one action, kept current by the desk that holds it.
  ///
  /// The desk asks every button under it again whenever the site reports a change and whenever its
  /// own arrangement changes, so a surface cannot add a button that is never asked. A press goes
  /// through dispatch, which asks once more.
  ///
  /// Two parties decide whether it shows. The surface offers it, through [#setVisible(boolean)],
  /// when it suits the moment, such as a step that comes next. The site leaves it out when the
  /// action is [Availability.Hidden] here. The button shows only when both agree, so a surface
  /// cannot show an action that has no use in this site.
  static final class Command extends Buttons.WorkspaceButton {
    private @Nullable Supplier<Words> words;

    private final String id;
    private final ActionContext owner;
    private String hint;
    private BooleanSupplier handled = () -> false;
    private boolean ownAction;
    private boolean offered = true;
    private Availability availability = Availability.READY;
    private @Nullable Prose explanation;
    private boolean toggle;
    private BooleanSupplier relevant = () -> true;

    /// Shows this button only while `relevant` holds, asked each time the commands refresh. The
    /// action itself stays in the menu and palette, which say why it cannot run.
    void shownWhen(BooleanSupplier relevant) {
      this.relevant = relevant;
      refresh();
    }

    /// Names this button for what its next press does, asked each time the commands refresh.
    void words(Supplier<Words> words) {
      this.words = words;
      refresh();
    }

    /// Makes this a toggle that shows whether its action is selected, as the menu's check mark
    /// does, and reports it to assistive technology as a checked toggle button.
    void showsSelection() {
      toggle = true;
      setSelected(owner.isActionSelected(id));
    }

    @Override
    public AccessibleContext getAccessibleContext() {
      if (accessibleContext == null)
        accessibleContext =
            new AccessibleJButton() {
              @Override
              public AccessibleRole getAccessibleRole() {
                return toggle ? AccessibleRole.TOGGLE_BUTTON : super.getAccessibleRole();
              }
            };
      return accessibleContext;
    }

    void beforeDispatch(BooleanSupplier intercept) {
      handled = intercept;
    }

    /// Makes this button run `own` instead of its command, so it stays ready wherever the focus is.
    /// Use it when the button names its target itself and the command acts on the focused one.
    void runs(Runnable own) {
      ownAction = true;
      handled =
          () -> {
            own.run();
            return true;
          };
      refresh();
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
      addActionListener(event -> {
        if (!handled.getAsBoolean()) MenuBars.dispatch(owner, id);
      });
      setToolTipText(hint);
    }

    /// Asks again now. A surface that lays out around this button's answer calls this first.
    ///
    /// @return why the action cannot run, or empty when it can
    String refresh() {
      availability = ownAction ? Availability.READY : Availability.of(owner, id);
      if (toggle) setSelected(owner.isActionSelected(id));
      if (words != null) {
        var now = words.get();
        setText(now.label());
        getAccessibleContext().setAccessibleName(now.label().isEmpty() ? now.help() : now.label());
        hint = now.help();
      }
      super.setVisible(
          offered && relevant.getAsBoolean() && !(availability instanceof Availability.Hidden));
      var reason = availability.reason();
      // Blocked, not disabled: a command can be refused for a moment while its own change is
      // written, and a disabled button would hand the keyboard focus to something else.
      Buttons.block(this, reason);
      showHelp(reason == null ? hint : Html.literal(reason), reason == null ? hint : reason);
      if (explanation != null) explain(explanation);
      return reason == null ? "" : reason;
    }

    /// Text that keeps the reason in view while the action is blocked, for a surface where the
    /// reason is the next thing the person needs to read. It is empty and hidden otherwise.
    Prose explanation() {
      if (explanation == null) {
        explanation = copy("");
        explanation.setName(id + ".reason");
        explain(explanation);
      }
      return explanation;
    }

    private void explain(Prose explanation) {
      var text = availability instanceof Availability.Blocked(var reason) ? reason : "";
      if (!text.equals(explanation.getText())) explanation.setText(text);
      explanation.setVisible(availability instanceof Availability.Blocked && isVisible());
    }

    /// The surface's offer. The button still stays out while the action is hidden in this site.
    @Override
    public void setVisible(boolean offered) {
      this.offered = offered;
      super.setVisible(
          offered && relevant.getAsBoolean() && !(availability instanceof Availability.Hidden));
      if (explanation != null) explain(explanation);
    }

    void describe(String description) {
      hint = description;
      if (availability.reason() == null) showHelp(description, description);
    }

    private void showHelp(String tooltip, String description) {
      setToolTipText(tooltip);
      getAccessibleContext().setAccessibleDescription(description);
    }
  }
}
