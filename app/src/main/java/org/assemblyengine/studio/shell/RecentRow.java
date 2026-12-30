package org.assemblyengine.studio.shell;

import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// One recent site: its name, where it is, what Studio knows about its folder, and the actions that
/// fit that.
///
/// The row owns its buttons for its whole life. A change of state moves them in or out of the row,
/// and keyboard focus follows the control the person was on, or falls back to the row itself.
final class RecentRow {
  static final String OPEN_RECENT = "file.open-recent-site";
  static final String LOCATE_RECENT = "file.locate-recent-site";
  static final String RETRY_RECENT = "file.retry-recent-site";
  static final String REMOVE_RECENT = "file.remove-missing-site";
  private static final String NO_OPEN_DATE = "Not recorded";
  static final String NEWER_BADGE = "Needs a newer Studio";
  private static final int SPACE_8 = StudioTheme.px("space-8");

  /// What the list does for a row.
  interface Owner {
    void select(RecentChoice choice);

    void run(RecentChoice choice, String actionId);
  }

  /// The action a row runs for Enter or a double click in its state, or null while it checks.
  static @Nullable String actionFor(RecentChoice choice) {
    return switch (choice.state()) {
      case AVAILABLE -> OPEN_RECENT;
      case MISSING -> LOCATE_RECENT;
      case UNREACHABLE -> RETRY_RECENT;
      case CHECKING, NEWER -> null;
    };
  }

  private final RecentChoice choice;
  private final RecentColumns.Widths widths;
  private final boolean grouped;
  private final Owner owner;
  private final Consumer<JComponent> focuser;
  // Tracked from focus events, not asked of the focus manager, because a rebuild reads it while the
  // old components are still in the window.
  private @Nullable String focused;
  private final JPanel row = RecentColumns.columns();
  private final JLabel title = Ui.title("");
  private final JPanel status;
  private final JPanel trailing;
  private final JButton open = Buttons.secondary("Open", Buttons.Height.COMPACT);
  private final JButton locate = Buttons.link("Locate…", Buttons.Height.COMPACT);
  private final JButton retry = Buttons.primary("Retry", Buttons.Height.COMPACT);
  private final JButton remove = Buttons.secondary("Remove", Buttons.Height.COMPACT);

  private final boolean worlds;

  RecentRow(
      RecentChoice choice,
      String shownName,
      RecentColumns.Widths widths,
      boolean grouped,
      Owner owner,
      Consumer<JComponent> focuser,
      boolean worlds) {
    this.worlds = worlds;
    this.focuser = focuser;
    this.choice = choice;
    this.widths = widths;
    this.grouped = grouped;
    this.owner = owner;
    var site = choice.site();
    var path = site.path();
    row.setName(RecentColumns.ROW);
    row.setFocusable(true);
    row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    applyAppearance();
    var icon = new JLabel(Icons.get("folder", StudioTheme.px("icon-md"), "text-secondary"));
    title.putClientProperty("html.disable", true);
    title.setText(shownName);
    title.setToolTipText((worlds ? "Folder: " : "Site: ") + shownName);
    var location =
        new TailLabel(choice.missing() ? path.toString() : RecentColumns.shortPath(path));
    StudioTheme.fg(location, "text-secondary");
    location.setFont(StudioTheme.font("code-small"));
    location.setToolTipText(path.toString());
    location.getAccessibleContext().setAccessibleName(path.toString());
    var names = Ui.column(StudioTheme.px("space-2"), title, location);
    var date = grouped ? RecentColumns.space(0) : dateLabel(choice, widths.date());
    status = RecentColumns.cell(widths.status());
    trailing = RecentColumns.cell(widths.action());
    bindActions(shownName, path);
    RecentColumns.layout(row, icon, names, status, date, trailing);
    installInteraction(icon, location);
    refresh();
  }

  JPanel component() {
    return row;
  }

  RecentChoice choice() {
    return choice;
  }

  boolean grouped() {
    return grouped;
  }

  /// The name of the button that holds keyboard focus in this row, "row" for the row itself, or
  /// null when focus is elsewhere.
  @Nullable String focusedControl() {
    return focused;
  }

  /// Gives focus back to the control named by [#focusedControl], or to the row if that control is
  /// not on offer in the row's present state.
  void restoreFocus(String control) {
    for (var button : buttons()) {
      if (button.getName().equals(control) && SwingUtilities.isDescendingFrom(button, row)) {
        focuser.accept(button);
        return;
      }
    }
    focuser.accept(row);
  }

  /// Redraws the status and actions for the choice's current state without moving focus away from
  /// the control the person is on.
  void refresh() {
    var focused = focusedControl();
    applyAppearance();
    if (choice.needsNewerStudio())
      remove
          .getAccessibleContext()
          .setAccessibleName((worlds ? "Remove folder " : "Remove site ") + choice.site().path());
    status.removeAll();
    RecentColumns.fill(status, badge(), GridBagConstraints.WEST, widths.status());
    retry.setEnabled(choice.unreachable());
    retry.setToolTipText(
        choice.unreachable()
            ? null
            : worlds ? "Checking this folder." : "Checking this site folder.");
    trailing.removeAll();
    RecentColumns.fill(trailing, controls(), GridBagConstraints.EAST, widths.action());
    var id = actionFor(choice);
    row.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), id);
    if (focused != null) restoreFocus(focused);
    row.revalidate();
    row.repaint();
  }

  private List<JButton> buttons() {
    return List.of(open, locate, retry, remove);
  }

  private void bindActions(String name, Path path) {
    bind(
        remove,
        REMOVE_RECENT,
        "removeMissingSite",
        (worlds ? "Remove missing folder " : "Remove missing site ") + path);
    remove.setToolTipText(
        worlds
            ? "Remove this folder from recents."
            : "Remove this site from recents. Its folder stays unchanged.");
    bind(open, OPEN_RECENT, "openRecentSite", (worlds ? "Open folder " : "Open site ") + name);
    bind(locate, LOCATE_RECENT, "locateRecentSite", "Locate " + name);
    locate.setToolTipText(worlds ? "Open the new folder" : "Open the site from its new folder");
    bind(retry, RETRY_RECENT, "retryRecentSite", "Retry checking the folder for " + name);
  }

  private void bind(JButton button, String action, String name, String accessibleName) {
    button.setName(name);
    button.putClientProperty("studio.actionId", action);
    button.getAccessibleContext().setAccessibleName(accessibleName);
    button.addActionListener(event -> owner.run(choice, action));
  }

  private void applyAppearance() {
    boolean available = choice.available();
    row.getAccessibleContext()
        .setAccessibleName(
            (available ? "Open " : worlds ? "Unavailable folder " : "Unavailable site ")
                + choice.site().path());
    StudioTheme.fg(title, available ? "text-primary" : "text-secondary");
  }

  private @Nullable JComponent badge() {
    return switch (choice.state()) {
      case CHECKING ->
          new Chip(worlds ? "Checking folder…" : "Checking site folder…", Chip.Kind.INFO);
      case AVAILABLE -> choice.site().demo() ? new Chip("Demo", Chip.Kind.INFO) : null;
      case MISSING ->
          grouped
              ? null
              : worlds
                  ? warning("Folder not found", "Choose a world, assembly or site folder.")
                  : warning("Site not found", "No readable site.ae was found at this location.");
      case UNREACHABLE ->
          warning("Can’t reach this folder", "Can’t reach this folder: " + choice.site().path());
      case NEWER -> warning(NEWER_BADGE, NewerWorld.SENTENCE);
    };
  }

  private @Nullable JComponent controls() {
    return switch (choice.state()) {
      case AVAILABLE -> open;
      case MISSING -> Ui.row(SPACE_8, locate, remove);
      case UNREACHABLE -> Ui.row(SPACE_8, locate, retry);
      case CHECKING -> choice.lastCheckFailed() ? Ui.row(SPACE_8, locate, retry) : null;
      // No Locate: the folder is where it was, and another one would not open this world.
      case NEWER -> Ui.row(SPACE_8, remove);
    };
  }

  private static Chip warning(String text, String hint) {
    var badge = new Chip(text, Chip.Kind.WARN);
    badge.setToolTipText(hint);
    return badge;
  }

  private static JLabel dateLabel(RecentChoice choice, int dateWidth) {
    var site = choice.site();
    var date =
        Ui.small(
            site.lastOpened() == null ? NO_OPEN_DATE : Dates.day(site.lastOpened()),
            "text-secondary");
    var full =
        site.lastOpened() == null
            ? "Last opened time not recorded"
            : Dates.format(site.lastOpened());
    date.setToolTipText(full);
    date.getAccessibleContext().setAccessibleName(full);
    date.setPreferredSize(new Dimension(dateWidth, date.getPreferredSize().height));
    return date;
  }

  private void installInteraction(JLabel icon, JLabel location) {
    var focus =
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            focused = event.getComponent().getName();
            owner.select(choice);
            StudioTheme.bg(row, "surface-selected-focus");
            row.setBorder(RecentColumns.border(true));
            row.scrollRectToVisible(new Rectangle(row.getSize()));
          }

          @Override
          public void focusLost(FocusEvent event) {
            if (event.getComponent().getName().equals(focused)) focused = null;
            row.setOpaque(false);
            row.setBorder(RecentColumns.border(false));
          }
        };
    row.addFocusListener(focus);
    for (var button : buttons()) button.addFocusListener(focus);
    var mouse =
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            if (!SwingUtilities.isLeftMouseButton(event)) return;
            row.requestFocusInWindow();
            owner.select(choice);
            if (event.getClickCount() == 2) runDefault();
          }
        };
    for (var target : List.of(row, icon, title, location)) target.addMouseListener(mouse);
    var activate =
        new AbstractAction() {
          @Override
          public void actionPerformed(ActionEvent event) {
            runDefault();
          }
        };
    row.getActionMap().put(OPEN_RECENT, activate);
    row.getActionMap().put(LOCATE_RECENT, activate);
    row.getActionMap().put(RETRY_RECENT, activate);
  }

  private void runDefault() {
    var id = actionFor(choice);
    if (id != null) owner.run(choice, id);
  }
}
