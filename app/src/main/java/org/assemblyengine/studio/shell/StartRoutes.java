package org.assemblyengine.studio.shell;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.util.Objects;
import java.util.function.IntSupplier;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.border.Border;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.PaneCard;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The ways to begin: open a site, open the sample, start from a server, open a plan folder.
///
/// The buttons exist once, for the life of the panel. Whether the builder has recent sites changes
/// only how they are arranged, so a button that holds keyboard focus keeps it. Only the server
/// route needs an engine, and it says why it is blocked in text beside the route.
final class StartRoutes extends StudioPanel {
  static final String OPEN_SAMPLE = "file.open-example";
  static final String OPEN_SITE = "file.open-site";
  static final String OPEN_PLAN = "file.open-plan";
  static final String START_FROM_SERVER = "file.start-from-server";
  static final String SERVER_ROUTE =
      "Saves in a new folder you choose. You see the ae fetch snapshot command before it runs.";
  static final String SAMPLE_ROUTE =
      "Works offline with recorded data. Edits are temporary until you quit.";
  static final String OPEN_ROUTE = "Choose a folder that contains site.ae.";
  private static final String SERVER_LABEL = "New world from a server…";
  private static final int SPACE_8 = StudioTheme.px("space-8");
  private static final int SPACE_12 = StudioTheme.px("space-12");
  private static final int SPACE_16 = StudioTheme.px("space-16");

  private final ActionContext actions;
  private final IntSupplier available;
  private final JButton openSite;
  private final @Nullable JButton openSample;
  private final JButton server;
  private final JButton plan;
  private final SamplePreview preview;
  private final Prose reasonBesideButtons = Prose.small("", "text-secondary");
  private RouteLine serverLine;

  private final boolean worlds;

  /// @param available the width the window gives a line, before the line's own insets
  StartRoutes(ActionContext actions, IntSupplier available, SamplePreview preview, boolean worlds) {
    this.worlds = worlds;
    var openLabel = worlds ? "Open world or site…" : "Open site…";
    this.actions = actions;
    this.available = available;
    this.preview = preview;
    setOpaque(false);
    setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
    openSite =
        WelcomeCommands.bind(actions, Buttons.secondary(openLabel), OPEN_SITE, "openSiteFolder");
    openSite.setIcon(Icons.get("folder", StudioTheme.px("icon-md"), "text-primary"));
    server =
        WelcomeCommands.bind(
            actions, Buttons.secondary(SERVER_LABEL), START_FROM_SERVER, "startFromServer");
    plan =
        WelcomeCommands.bind(
            actions,
            Buttons.quiet("Open plan folder…", Buttons.Height.COMPACT),
            OPEN_PLAN,
            "openPlanDirectory");
    plan.setIcon(Icons.get("plan", StudioTheme.px("icon-md"), "text-primary"));
    var sample = actions.siteActions().find(OPEN_SAMPLE);
    openSample =
        sample
            .map(action ->
                WelcomeCommands.bind(
                    actions, Buttons.secondary(action.name()), OPEN_SAMPLE, "openExample"))
            .orElse(null);
    reasonBesideButtons.setFocusable(false);
    sample.ifPresent(
        action -> labelWithKey(Objects.requireNonNull(openSample), action.name(), action));
    labelWithKey(openSite, openLabel, Actions.get(OPEN_SITE));
    arrange(false);
    refresh();
  }

  JButton openSite() {
    return openSite;
  }

  @Override
  public Dimension getPreferredSize() {
    reasonBesideButtons.setWidthHint(Math.max(0, available.getAsInt()));
    return super.getPreferredSize();
  }

  /// Gives the routes the room of a first visit, or the room left beside a list of recent sites.
  void arrange(boolean forRecents) {
    removeAll();
    Buttons.main(openSite, !forRecents);
    preview.small(forRecents);
    // The card around the lines takes its padding out of the width the window gives them.
    int inside = forRecents ? 2 * SPACE_12 : 2 * SPACE_16;
    IntSupplier width = () -> available.getAsInt() - inside;
    var sampleLine =
        openSample == null
            ? null
            : new RouteLine(
                preview, "text-primary", "Try the sample", SAMPLE_ROUTE, openSample, width);
    serverLine =
        new RouteLine(
            RouteLine.icon("server", "text-primary"),
            "text-primary",
            "New world from a server",
            SERVER_ROUTE,
            server,
            width);
    if (forRecents) arrangeBesideRecents(sampleLine);
    else arrangeFirstVisit(sampleLine, width);
    refresh();
    revalidate();
    repaint();
  }

  private void arrangeFirstVisit(@Nullable RouteLine sampleLine, IntSupplier width) {
    var card = card(SPACE_16);
    var openLine =
        new RouteLine(
            RouteLine.icon("folder", "text-primary"),
            "text-primary",
            worlds ? "Open a world or site" : "Open a site",
            worlds ? "Choose a site, world or assembly folder." : OPEN_ROUTE,
            openSite,
            width);
    openLine.setBorder(Ui.pad(0, 0, SPACE_12, 0));
    card.add(openLine);
    if (sampleLine != null) {
      sampleLine.setBorder(divided(SPACE_12, SPACE_12));
      card.add(sampleLine);
    }
    serverLine.setBorder(divided(SPACE_12, SPACE_12));
    card.add(serverLine);
    // The plan folder is the one route that does not start a site, so it closes the card as a
    // quiet line rather than a fourth route with its own button column.
    var hint =
        Ui.small(
            worlds
                ? "Inspect a saved plan without opening a world or site."
                : "Inspect a saved plan without opening a site.",
            "text-secondary");
    plan.setAlignmentY(Component.CENTER_ALIGNMENT);
    hint.setAlignmentY(Component.CENTER_ALIGNMENT);
    // The row sits west in a full-width line, so the divider above it spans the card.
    var planLine = new StudioPanel(new BorderLayout());
    planLine.setOpaque(false);
    planLine.add(Ui.row(SPACE_8, plan, hint), BorderLayout.WEST);
    planLine.setBorder(divided(SPACE_8, 0));
    card.add(planLine);
    for (var line : card.getComponents()) ((JComponent) line).setAlignmentX(LEFT_ALIGNMENT);
    append(card);
  }

  private void arrangeBesideRecents(@Nullable RouteLine sampleLine) {
    server.setIcon(null);
    append(Ui.row(SPACE_8, openSite, server, plan));
    // The reason goes last: text that comes and goes above the sample card would move it.
    if (sampleLine == null) {
      append(reasonBesideButtons);
      return;
    }
    var card = card(SPACE_12);
    card.add(sampleLine);
    append(Box.createVerticalStrut(SPACE_12));
    append(card);
    append(reasonBesideButtons);
  }

  /// A rounded card on the Welcome base, the same surface as the workspace's regions.
  private static JPanel card(int padding) {
    var card = new PaneCard(null);
    card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
    StudioTheme.bg(card, "surface-panel");
    card.setBorder(Ui.pad(padding, padding, padding, padding));
    return card;
  }

  private static Border divided(int above, int below) {
    return BorderFactory.createCompoundBorder(
        Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0), Ui.pad(above, 0, below, 0));
  }

  private void append(Component component) {
    if (component instanceof JComponent item) item.setAlignmentX(LEFT_ALIGNMENT);
    add(component);
  }

  /// The height that the reason the server route is blocked adds, which comes and goes with the
  /// engine. Welcome leaves it out when it places the routes, so they keep their place.
  int reasonHeight() {
    if (reasonBesideButtons.getParent() != this) return serverLine.noteHeight();
    return reasonBesideButtons.isVisible() ? reasonBesideButtons.getPreferredSize().height : 0;
  }

  /// Follows the actions' availability. The server route says why it is blocked, in text.
  void refresh() {
    WelcomeCommands.sync(actions, openSite, OPEN_SITE);
    WelcomeCommands.sync(actions, plan, OPEN_PLAN);
    if (openSample != null) WelcomeCommands.sync(actions, openSample, OPEN_SAMPLE);
    WelcomeCommands.sync(actions, server, START_FROM_SERVER);
    var reason = WelcomeCommands.reason(actions, START_FROM_SERVER);
    reasonBesideButtons.setText(reason == null ? "" : reason);
    reasonBesideButtons.setVisible(reason != null);
    serverLine.note(reason);
    var key = Actions.get(START_FROM_SERVER).keyText();
    boolean keyed = reason == null && !key.isEmpty();
    server.setText(keyed ? SERVER_LABEL + "  " + key : SERVER_LABEL);
    if (keyed) server.setToolTipText(SERVER_LABEL + " (" + key + ")");
    revalidate();
  }

  private static void labelWithKey(JButton button, String name, StudioAction action) {
    var key = action.keyText();
    if (key.isEmpty()) return;
    button.setText(name + "  " + key);
    button.setToolTipText(name + " (" + key + ")");
  }
}
