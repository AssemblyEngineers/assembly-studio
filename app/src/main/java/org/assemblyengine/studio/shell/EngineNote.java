package org.assemblyengine.studio.shell;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagLayout;
import java.util.function.IntSupplier;
import javax.swing.JButton;
import javax.swing.JLabel;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// A quiet note that no engine is installed, and which tasks need one.
///
/// Opening a site and the sample work without an engine, so the note sits in a quiet card after
/// those routes, and its button is never the main one. It is in the window only while the engine is
/// missing: a hidden component still shows in the accessibility tree, and a screen reader would
/// announce a problem that is not there.
final class EngineNote extends StudioPanel {
  static final String CHOOSE_ENGINE = "language.choose-engine";
  static final String TEXT =
      "Without one, Studio can’t check designs, preview a local site or fetch a world snapshot."
          + " Opening a site and the sample still work.";
  private final Prose text = Prose.small(TEXT, "text-secondary");
  private final JButton choose;
  private final IntSupplier available;
  private final JLabel title = Ui.title("No engine found");

  EngineNote(ActionContext actions, IntSupplier available) {
    super(new BorderLayout(StudioTheme.px("space-12"), 0));
    this.available = available;
    setOpaque(false);
    text.setFocusable(false);
    choose =
        WelcomeCommands.bind(
            actions,
            Buttons.secondary("Choose engine…", Buttons.Height.COMPACT),
            CHOOSE_ENGINE,
            "chooseEngine");
    StudioTheme.fg(title, "text-secondary");
    add(Ui.column(StudioTheme.px("space-2"), title, text), BorderLayout.CENTER);
    var east = new StudioPanel(new GridBagLayout());
    east.setOpaque(false);
    east.add(choose);
    add(east, BorderLayout.EAST);
    // Welcome holds the note in a card of its own, so the inset is the card's padding. The card is
    // a slim strip, quieter than the routes above it.
    int across = StudioTheme.px("space-16");
    int down = StudioTheme.px("space-8");
    setBorder(Ui.pad(down, across, down, across));
  }

  JButton choose() {
    return choose;
  }

  @Override
  public Dimension getPreferredSize() {
    var insets = getInsets();
    text.setWidthHint(
        Math.max(
            0,
            available.getAsInt()
                - insets.left
                - insets.right
                - StudioTheme.px("space-12")
                - choose.getPreferredSize().width));
    var preferred = super.getPreferredSize();
    preferred.height =
        Math.max(
                text.getPreferredSize().height
                    + StudioTheme.px("space-2")
                    + title.getPreferredSize().height,
                choose.getPreferredSize().height)
            + insets.top
            + insets.bottom;
    return preferred;
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }
}
