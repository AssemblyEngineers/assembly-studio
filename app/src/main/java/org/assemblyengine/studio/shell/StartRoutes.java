package org.assemblyengine.studio.shell;

import java.awt.Component;
import java.util.function.IntSupplier;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JPanel;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The ways to begin: open a site, open the sample, start from a server, open a plan folder.
///
/// The four buttons exist once, for the life of the panel. Whether the builder has recent sites
/// changes only how they are arranged, so a button that holds keyboard focus keeps it and nothing
/// the builder is about to press changes its meaning. The routes never depend on the engine except
/// the server one, and that one says why it is blocked.
final class StartRoutes extends StudioPanel {
  static final String OPEN_SAMPLE = "file.open-example";
  static final String OPEN_SITE = "file.open-site";
  static final String OPEN_PLAN = "file.open-plan";
  static final String START_FROM_SERVER = "file.start-from-server";
  static final String SERVER_ROUTE =
      "Saves a new site in a folder you choose. Studio shows the ae fetch snapshot command that"
          + " fetches the region before it runs. One chunk is enough to start.";
  static final String SAMPLE_ROUTE =
      "Offline, with recorded data: no server or engine is used. The preview and Inspector replay"
          + " what was recorded, and your edits are temporary. They last only until you quit.";
  static final String OPEN_ROUTE = "Choose a folder that contains site.ae.";
  private static final int SPACE_8 = StudioTheme.px("space-8");
  private static final int SPACE_12 = StudioTheme.px("space-12");
  private static final int SPACE_16 = StudioTheme.px("space-16");
  private static final int SPACE_24 = StudioTheme.px("space-24");

  private final ActionContext actions;
  private final IntSupplier available;
  private final JButton openSite;
  private final JButton openSample;
  private final JButton server;
  private final JButton plan;
  private final SamplePreview preview;
  private final Prose serverReason = Prose.small("", "text-secondary");
  private final Prose planHint =
      Prose.small("Inspect a saved plan without opening a site.", "text-secondary");
  private RouteLine openLine;
  private RouteLine sampleLine;
  private RouteLine serverLine;
  private int reasonInset;

  /// @param available the width the window gives a line, before the line's own insets
  StartRoutes(ActionContext actions, IntSupplier available, SamplePreview preview) {
    super();
    this.actions = actions;
    this.available = available;
    this.preview = preview;
    setOpaque(false);
    setLayout(new javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS));
    openSite =
        WelcomeCommands.bind(actions, Buttons.secondary("Open site…"), OPEN_SITE, "openSiteFolder");
    openSite.setIcon(Icons.get("folder", StudioTheme.px("icon-md"), "text-primary"));
    server =
        WelcomeCommands.bind(
            actions,
            Buttons.secondary("New site from a server…"),
            START_FROM_SERVER,
            "startFromServer");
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
    serverReason.setFocusable(false);
    planHint.setFocusable(false);
    sample.ifPresent(action -> labelWithKey(openSample, action.name(), action));
    labelWithKey(openSite, "Open site…", Actions.get(OPEN_SITE));
    arrange(false);
    refresh();
  }

  @Override
  public java.awt.Dimension getPreferredSize() {
    serverReason.setWidthHint(Math.max(0, available.getAsInt() - reasonInset));
    return super.getPreferredSize();
  }

  JButton openSite() {
    return openSite;
  }

  boolean hasSample() {
    return openSample != null;
  }

  /// Gives the routes the room of a first visit, or the room left beside a list of recent sites.
  void arrange(boolean forRecents) {
    removeAll();
    Buttons.main(openSite, !forRecents);
    preview.small(forRecents);
    // The card around the lines takes its padding out of the width the window gives them.
    int inside = forRecents ? 2 * SPACE_12 + 2 * StudioTheme.px("stroke-hairline") : 2 * SPACE_24;
    IntSupplier width = () -> available.getAsInt() - inside;
    reasonInset = forRecents ? 0 : inside + 2 * SPACE_24;
    openLine =
        new RouteLine(
            RouteLine.icon("folder", "text-primary"),
            "text-primary",
            "Open a site",
            OPEN_ROUTE,
            openSite,
            width);
    serverLine =
        new RouteLine(
            RouteLine.icon("server", "text-primary"),
            "text-primary",
            "New site from a server",
            SERVER_ROUTE,
            server,
            width);
    sampleLine =
        openSample == null
            ? null
            : new RouteLine(
                preview, "text-primary", "Try the sample", SAMPLE_ROUTE, openSample, width);
    if (forRecents) arrangeBesideRecents();
    else arrangeFirstVisit();
    revalidate();
    repaint();
  }

  private void arrangeFirstVisit() {
    var card = card();
    openLine.setBorder(Ui.pad(0, 0, SPACE_12, 0));
    card.add(openLine);
    if (sampleLine != null) {
      sampleLine.setBorder(divided(SPACE_12, SPACE_12));
      card.add(sampleLine);
    }
    serverLine.setBorder(divided(SPACE_12, 0));
    card.add(serverLine);
    serverReason.setBorder(Ui.pad(SPACE_8, 2 * SPACE_24, 0, 0));
    card.add(serverReason);
    append(card);
    append(javax.swing.Box.createVerticalStrut(SPACE_16));
    append(Ui.row(SPACE_8, plan, planHint));
  }

  private void arrangeBesideRecents() {
    server.setIcon(null);
    append(Ui.row(SPACE_8, openSite, server, plan));
    append(serverReason);
    if (sampleLine == null) return;
    var card = card();
    card.setBorder(
        BorderFactory.createCompoundBorder(
            Ui.outline("border-subtle", StudioTheme.px("stroke-hairline"), true),
            Ui.pad(SPACE_12, SPACE_12, SPACE_12, SPACE_12)));
    card.add(sampleLine);
    append(javax.swing.Box.createVerticalStrut(SPACE_12));
    append(card);
  }

  private JPanel card() {
    var card = new StudioPanel();
    card.setLayout(new javax.swing.BoxLayout(card, javax.swing.BoxLayout.Y_AXIS));
    StudioTheme.bg(card, "surface-editor");
    card.setBorder(Ui.pad(SPACE_24, SPACE_24, SPACE_24, SPACE_24));
    return card;
  }

  private static javax.swing.border.Border divided(int above, int below) {
    return BorderFactory.createCompoundBorder(
        Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0), Ui.pad(above, 0, below, 0));
  }

  private void append(Component component) {
    if (component instanceof javax.swing.JComponent item) item.setAlignmentX(LEFT_ALIGNMENT);
    add(component);
  }

  /// Follows the actions' availability. The server route says why it is blocked, in text.
  void refresh() {
    WelcomeCommands.sync(actions, openSite, OPEN_SITE);
    WelcomeCommands.sync(actions, plan, OPEN_PLAN);
    if (openSample != null) WelcomeCommands.sync(actions, openSample, OPEN_SAMPLE);
    WelcomeCommands.sync(actions, server, START_FROM_SERVER);
    var reason = actions.unavailableReason(START_FROM_SERVER);
    serverReason.setText(reason == null ? "" : reason);
    serverReason.setVisible(reason != null);
    var key = Actions.get(START_FROM_SERVER).keyText();
    server.setText(
        reason == null && !key.isEmpty()
            ? "New site from a server…  " + key
            : "New site from a server…");
    if (reason == null && !key.isEmpty())
      server.setToolTipText("New site from a server… (" + key + ")");
    revalidate();
  }

  private static void labelWithKey(JButton button, String name, StudioAction action) {
    var key = action.keyText();
    if (key.isEmpty()) return;
    button.setText(name + "  " + key);
    button.setToolTipText(name + " (" + key + ")");
  }
}
