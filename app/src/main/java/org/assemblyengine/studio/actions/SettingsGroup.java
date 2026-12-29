package org.assemblyengine.studio.actions;

import java.awt.BorderLayout;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.InspectorGroup;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// One group of settings on a Settings page, drawn the way the Inspector draws an element's
/// settings: a quiet card with the group's name, its controls, then a line of help in secondary
/// text. The help is also the first control's accessible description, so a screen reader that lands
/// on the control hears it.
final class SettingsGroup {
  private SettingsGroup() {}

  /// A group named `title` holding `controls`, with `help` under them when it is not null.
  ///
  /// @param width the width of the page column the group fills, for help text that wraps
  static InspectorGroup of(String title, @Nullable String help, int width, JComponent... controls) {
    var name = Ui.title(title);
    var rows = new ArrayList<Component>(List.of(controls));
    if (controls.length > 0) name.setLabelFor(controls[0]);
    if (help != null) {
      var text = Prose.small(help, "text-secondary");
      text.setWidthHint(contentWidth(width));
      rows.add(text);
      if (controls.length > 0) controls[0].getAccessibleContext().setAccessibleDescription(help);
    }
    var group =
        new InspectorGroup(
            name, Ui.stack(StudioTheme.px("space-6"), rows.toArray(Component[]::new)));
    group.setName("settingsGroup" + title.replace(" ", ""));
    group.getAccessibleContext().setAccessibleName(title);
    return group;
  }

  /// A group with no name, for a page whose title already names its one group.
  ///
  /// The body goes in a holder because a form lays out its rows from its own bounds and ignores a
  /// border, so the group's text inset has to sit on the holder for the rows to reach the text
  /// edge.
  static InspectorGroup untitled(JComponent body) {
    var holder = new StudioPanel(new BorderLayout());
    holder.setOpaque(false);
    holder.add(body);
    return new InspectorGroup(null, holder);
  }

  /// The width of a row inside a group that fills a column `width` wide.
  static int contentWidth(int width) {
    return InspectorGroup.contentWidth(width);
  }

  /// The groups of one page, top to bottom, `space-8` apart as the Inspector's groups are.
  static JComponent page(Component... groups) {
    return Ui.stack(StudioTheme.px("space-8"), groups);
  }
}
