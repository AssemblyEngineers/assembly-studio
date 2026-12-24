package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import javax.swing.JPanel;
import org.assemblyengine.studio.kits.KitUses;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// What renaming or removing a section warns of: the elements of the design files that name it, and
/// what Studio can't see. It says that it is looking until [#show] tells it what was found.
final class KitUsesPanel extends StudioPanel {
  static final String NAME = "kitUses";

  private static final String LIMITS =
      "Studio reads this from the text of the site’s design files. It doesn’t look in locked"
          + " libraries, and it can’t see a section or a kit that a component picks by itself, such"
          + " as a deck section chosen by width.";

  private final String section;
  private final String after;
  private final JPanel rows = Ui.stack(StudioTheme.px("space-4"));
  private Runnable shown = () -> {};

  /// @param after what the change does to the design files that name the section
  KitUsesPanel(String section, String after) {
    super(new BorderLayout());
    this.section = section;
    this.after = after;
    setName(NAME);
    setOpaque(false);
    add(rows);
    line("Looking for design files that name " + section + "…", "text-secondary");
  }

  /// Runs `then` once what was found is shown.
  void onShown(Runnable then) {
    shown = then;
  }

  private void line(String text, String token) {
    rows.add(Prose.small(text, token));
  }

  void show(KitUses.Found found) {
    rows.removeAll();
    if (found.uses().isEmpty())
      line("No element in a design file names " + section + ".", "text-primary");
    else {
      line(count(found.uses().size()) + " " + section + ":", "warning-text");
      found.uses().forEach(use -> line(describe(use), "text-primary"));
    }
    if (!found.unread().isEmpty())
      line(
          "Studio couldn’t read "
              + found.unread().stream().map(KitUsesPanel::shown).collect(Collectors.joining(", "))
              + ".",
          "warning-text");
    line(after, "text-secondary");
    line(LIMITS, "text-muted");
    shown.run();
    revalidate();
    repaint();
  }

  private static String count(int uses) {
    return uses == 1 ? "1 element names" : uses + " elements name";
  }

  static String describe(KitUses.Use use) {
    var said = use.type() + " " + use.name() + " in " + shown(use.file());
    if (!use.usedBy().isEmpty()) said += ", used by " + joined(use.usedBy());
    return use.kitUnknown() ? said + " (names no kit)" : said;
  }

  private static String joined(List<String> names) {
    return String.join(", ", names);
  }

  private static String shown(Path file) {
    return file.toString().replace('\\', '/');
  }
}
