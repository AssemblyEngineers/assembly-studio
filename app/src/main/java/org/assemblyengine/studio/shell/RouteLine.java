package org.assemblyengine.studio.shell;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagLayout;
import java.util.function.IntSupplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// A route on Welcome: a lead (icon or preview), a title, a sentence that wraps, and one button.
///
/// The sentence wraps to the width the window offers, which only the window knows, so the line asks
/// for it when it is measured. The height it reports is the height its wrapped text needs, so a
/// line below it never overlaps.
final class RouteLine extends StudioPanel {
  private static final int SPACE_12 = StudioTheme.px("space-12");
  private final JComponent lead;
  private final JLabel name;
  private final Prose description;
  private final Prose note = Prose.small("", "text-secondary");
  private final JButton button;
  private final IntSupplier available;

  /// @param available the width the window gives this line before its own insets and the gaps
  RouteLine(
      JComponent lead,
      String tone,
      String title,
      String text,
      JButton button,
      IntSupplier available) {
    super(new BorderLayout(SPACE_12, 0));
    this.lead = lead;
    this.button = button;
    this.available = available;
    setOpaque(false);
    name = Ui.title(title);
    StudioTheme.fg(name, tone);
    description = Prose.small(text, "text-secondary");
    description.setFocusable(false);
    note.setFocusable(false);
    note.setVisible(false);
    var leading = new StudioPanel(new GridBagLayout());
    leading.setOpaque(false);
    leading.add(lead);
    add(leading, BorderLayout.WEST);
    add(Ui.stack(StudioTheme.px("space-2"), name, description, note), BorderLayout.CENTER);
    var trailing = new StudioPanel(new GridBagLayout());
    trailing.setOpaque(false);
    trailing.add(button);
    add(trailing, BorderLayout.EAST);
  }

  static JLabel icon(String glyph, String tone) {
    return new JLabel(Icons.get(glyph, StudioTheme.px("icon-md"), tone));
  }

  /// A second line under the description, such as why the route is blocked. Null or empty hides it.
  void note(@Nullable String text) {
    boolean shown = text != null && !text.isEmpty();
    note.setText(shown ? text : "");
    note.setVisible(shown);
    revalidate();
  }

  /// The height the note adds under the description, with the gap above it, or 0 while it is
  /// hidden.
  int noteHeight() {
    return note.isVisible() ? note.getPreferredSize().height + StudioTheme.px("space-2") : 0;
  }

  @Override
  public Dimension getPreferredSize() {
    var insets = getInsets();
    int width =
        available.getAsInt()
            - insets.left
            - insets.right
            - 2 * SPACE_12
            - lead.getPreferredSize().width
            - button.getPreferredSize().width;
    description.setWidthHint(Math.max(0, width));
    note.setWidthHint(Math.max(0, width));
    var preferred = super.getPreferredSize();
    int textHeight =
        name.getPreferredSize().height
            + StudioTheme.px("space-2")
            + description.getPreferredSize().height
            + (note.isVisible() ? StudioTheme.px("space-2") + note.getPreferredSize().height : 0);
    int leadHeight = Math.max(lead.getPreferredSize().height, button.getPreferredSize().height);
    preferred.height = Math.max(textHeight, leadHeight) + insets.top + insets.bottom;
    return preferred;
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }
}
