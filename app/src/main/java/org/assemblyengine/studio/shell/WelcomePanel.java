package org.assemblyengine.studio.shell;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.AbstractBorder;
import javax.swing.border.Border;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.theme.Tokens;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Opens local files, starts a site from a server, or returns to a recent site.
public final class WelcomePanel extends StudioPanel {
  public static final String OPEN_EXAMPLE = "file.open-example";
  private static final String OPEN_SITE = "file.open-site";
  private static final String OPEN_PLAN = "file.open-plan";
  private static final String START_FROM_SERVER = "file.start-from-server";
  private static final String CHOOSE_ENGINE = "language.choose-engine";
  private static final String OPEN_RECENT = "file.open-recent-site";
  private static final String LOCATE_RECENT = "file.locate-recent-site";
  private static final String RETRY_RECENT = "file.retry-recent-site";
  private static final String TOGGLE_MISSING = "file.toggle-missing-sites";
  private static final String REMOVE_RECENT = "file.remove-missing-site";
  private static final String REMOVE_MISSING = "file.remove-missing-sites";
  private static final String NO_OPEN_DATE = "Not recorded";
  private static final int COLLAPSE_MISSING = 2;
  private static final ThreadPoolExecutor RECENT_READERS = recentReaders();
  private static final String SERVER_DESCRIPTION = "Fetch a region into a new site folder.";
  private static final String EXAMPLE_DESCRIPTION =
      "Browse design files, the preview and Inspector offline with recorded data. No engine needed. Saved edits last until you quit.";
  private static final int SPACE_4 = StudioTheme.px("space-4");
  private static final int SPACE_8 = StudioTheme.px("space-8");
  private static final int SPACE_12 = StudioTheme.px("space-12");
  private static final int SPACE_16 = StudioTheme.px("space-16");
  private static final int SPACE_24 = StudioTheme.px("space-24");
  private static final int SPACE_32 = StudioTheme.px("space-32");
  private static final int BRAND_WIDTH = StudioTheme.px("dock-overlay-width");
  private static final int ROW_HEIGHT = 2 * ListRows.height();
  private static final int FILTER_THRESHOLD = 4;
  private static final int FOCUS_STROKE = StudioTheme.px("stroke-focus");
  private static final Path HOME =
      Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();

  private final ActionContext actions;
  private final java.util.function.Function<Path, FolderCheck> checkFolder;
  private boolean returning;
  private boolean reserveRecents;
  private boolean awaitingRecents;
  private int initialRemaining;
  private JLabel headingText;
  private JPanel heading;
  private JLabel recentHelp;
  private Timer recentsIndicator;
  private Timer recentsDeadline;
  private final JPanel content = new StudioPanel(new BorderLayout());
  private final JPanel stack = new StudioPanel();
  private final RecentList recentList = new RecentList();
  private final JScrollPane recentScroll = new JScrollPane(recentList);
  private final JTextField filter = new JTextField();
  private final JPanel routes = new StudioPanel(new BorderLayout());
  private final JPanel routeRows = Ui.column(0);
  private final JLabel feedback = Ui.small("", "text-secondary");
  private final JButton chooseEngine;
  private final RouteLine engineBanner;
  // The banner is in the window only while the engine is missing. A hidden component still shows
  // in the accessibility tree, and a screen reader would announce a problem that is not there.
  private final JPanel engineSlot = new StudioPanel(new BorderLayout());
  private boolean engineMissing;
  private final JPanel serverAlternative = new StudioPanel(new BorderLayout());
  private final JLabel serverReason = Ui.small("", "text-secondary");
  private JPanel recentRoutes;
  private JButton openSite;
  private JPanel firstRecentRow;
  private List<RecentSite> recentSites = List.of();
  private List<RecentChoice> checked = List.of();
  private List<RecentChoice> shownMissing = List.of();
  private boolean missingExpanded;
  private JButton missingToggle;
  private JButton clearFilter;
  private RecentChoice selectedRecent;
  private final Map<RecentChoice, FolderCheck> availability = new HashMap<>();
  private final Map<RecentChoice, Runnable> rowUpdates = new HashMap<>();
  private CompletableFuture<Void> availabilityReady = CompletableFuture.completedFuture(null);

  record FolderCheck(CompletableFuture<Boolean> result, Runnable stop) {}

  public WelcomePanel(List<RecentSite> recents, ActionContext actions) {
    this(
        recents,
        actions,
        path -> {
          var read =
              new BackgroundRead<>(RECENT_READERS, Duration.ofSeconds(10), () -> available(path));
          return new FolderCheck(read.result(), read::cancel);
        });
  }

  WelcomePanel(
      List<RecentSite> recents,
      ActionContext actions,
      java.util.function.Function<Path, FolderCheck> checkFolder) {
    super(new BorderLayout());
    this.actions = actions;
    this.checkFolder = checkFolder;
    awaitingRecents = recents == null;
    reserveRecents = awaitingRecents;
    returning = awaitingRecents || !recents.isEmpty();
    // Drawing's global Enter shortcut must not take Enter away from Welcome controls.
    getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "welcome.activate");
    getActionMap()
        .put(
            "welcome.activate",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
                if (focus instanceof JButton button
                    && SwingUtilities.isDescendingFrom(button, WelcomePanel.this)) button.doClick();
              }
            });
    chooseEngine = command(Buttons.primary("Choose engine…"), CHOOSE_ENGINE, "chooseEngine");
    engineBanner =
        new RouteLine(
            "warning",
            "warning-text",
            "No engine found",
            "Choose an Assembly Engine folder or an ae executable to check designs, preview a local site and fetch a world snapshot.",
            chooseEngine,
            0);
    StudioTheme.bg(engineBanner, "warning-bg");
    engineBanner.setBorder(Ui.pad(SPACE_12, SPACE_12, SPACE_12, SPACE_12));
    engineSlot.setOpaque(false);
    engineSlot.setAlignmentX(LEFT_ALIGNMENT);
    configureStartRoutes();

    add(brandPanel(), BorderLayout.WEST);
    StudioTheme.bg(content, "surface-panel");
    int inset = PaneContent.inset();
    content.setBorder(
        Ui.pad(SPACE_24 - inset, SPACE_32 - inset, SPACE_32 - inset, SPACE_32 - inset));
    stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
    stack.setOpaque(false);
    content.add(PaneContent.top(stack), BorderLayout.CENTER);
    add(content, BorderLayout.CENTER);
    headingText = Ui.heading(returning ? "Recent sites" : "Open or start a site");
    heading = Ui.row(0, headingText, Box.createHorizontalGlue());
    heading.setMinimumSize(new Dimension(0, StudioTheme.px("control-height")));
    heading.setPreferredSize(heading.getMinimumSize());
    heading.setMaximumSize(new Dimension(Integer.MAX_VALUE, heading.getPreferredSize().height));
    configureFilter();
    if (!awaitingRecents && recents.size() >= FILTER_THRESHOLD) addFilter();
    append(heading);
    append(Box.createVerticalStrut(SPACE_16));
    append(engineSlot);
    append(Box.createVerticalStrut(SPACE_8));
    if (returning) {
      addRecents();
      if (awaitingRecents) waitForRecents();
      else checkAvailability(recents);
    } else addStartRoutes();
    feedback.setName("welcomeFeedback");
    feedback.setVisible(false);
    append(feedback);
    refreshActions(false);
  }

  private static ThreadPoolExecutor recentReaders() {
    var readers =
        new ThreadPoolExecutor(
            8,
            8,
            30,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(1000),
            Thread.ofPlatform().daemon().name("studio-recent-site-", 0).factory());
    readers.allowCoreThreadTimeOut(true);
    return readers;
  }

  private void addFilter() {
    var label = Ui.small("Filter", "text-secondary");
    label.setLabelFor(filter);
    heading.add(label);
    heading.add(Box.createHorizontalStrut(SPACE_8));
    heading.add(filter);
  }

  private void configureStartRoutes() {
    StudioTheme.bg(routes, "surface-editor");
    routes.setBorder(Ui.pad(SPACE_24, SPACE_24, SPACE_24, SPACE_24));
    routes.add(routeRows);
    actions.siteActions().actions().stream()
        .filter(action -> action.id().equals(OPEN_EXAMPLE))
        .findFirst()
        .ifPresent(action -> routes.add(exampleRoute(action), BorderLayout.SOUTH));
  }

  private void addStartRoutes() {
    append(routes);
    append(Box.createVerticalStrut(SPACE_16));
    append(
        Ui.row(
            SPACE_8,
            openPlan(true),
            Ui.small("Inspect a saved plan without opening a site.", "text-secondary")));
  }

  private RouteLine exampleRoute(StudioAction action) {
    var button = command(Buttons.secondary(action.name()), OPEN_EXAMPLE, "openExample");
    shortcut(button, action);
    button.getAccessibleContext().setAccessibleDescription(EXAMPLE_DESCRIPTION);
    var route =
        new RouteLine(
            "site",
            "text-primary",
            "Explore a sample site",
            EXAMPLE_DESCRIPTION,
            button,
            2 * SPACE_24);
    route.setBorder(
        BorderFactory.createCompoundBorder(
            Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0), Ui.pad(SPACE_12, 0, 0, 0)));
    return route;
  }

  private void waitForRecents() {
    availabilityReady = new CompletableFuture<>();
    recentHelp.setVisible(false);
    recentsIndicator = new Timer(300, event -> showRecentLoad("Loading recent sites…", false));
    recentsDeadline = new Timer(10_000, event -> recentsTimedOut());
    recentsIndicator.setRepeats(false);
    recentsDeadline.setRepeats(false);
    recentsIndicator.start();
    recentsDeadline.start();
  }

  void recentsTimedOut() {
    if (!awaitingRecents) return;
    recentsIndicator.stop();
    recentsDeadline.stop();
    reserveRecents = false;
    showRecentLoad("Studio couldn't read recent sites.", true);
    availabilityReady.complete(null);
  }

  private void showRecentLoad(String text, boolean failed) {
    recentList.removeAll();
    var message = Ui.small(text, "text-secondary");
    message.setAlignmentX(LEFT_ALIGNMENT);
    if (failed) {
      boolean focused = openSite.isFocusOwner();
      var notice = Ui.row(SPACE_8, message, openSite);
      notice.setAlignmentX(LEFT_ALIGNMENT);
      recentList.add(notice);
      if (focused) openSite.requestFocusInWindow();
    } else {
      recentList.add(message);
    }
    revalidate();
    repaint();
  }

  /// Shows the current history without replacing the Welcome window or rechecking unchanged sites.
  public void updateRecents(List<RecentSite> sites) {
    if (!awaitingRecents && recentSites.equals(sites)) return;
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    boolean inList = focus != null && SwingUtilities.isDescendingFrom(focus, recentList);
    boolean openWasFocused = focus == openSite;
    if (awaitingRecents) {
      awaitingRecents = false;
      reserveRecents = false;
      recentsIndicator.stop();
      recentsDeadline.stop();
    }
    if (sites.isEmpty()) {
      clearRecents();
    } else {
      showRecentRoutes(sites.size());
      checkAvailability(sites);
    }
    if (inList || openWasFocused) {
      var next = inList && missingToggle != null ? missingToggle : clearFilter;
      (next == null ? initialFocus() : next).requestFocusInWindow();
    }
  }

  private void clearRecents() {
    checkAvailability(List.of());
    recentList.removeAll();
    rowUpdates.clear();
    firstRecentRow = null;
    selectedRecent = null;
    shownMissing = List.of();
    missingToggle = null;
    clearFilter = null;
    missingExpanded = false;
    filter.setText("");
    showStartRoutes();
    availabilityReady.complete(null);
  }

  private void showRecentRoutes(int siteCount) {
    if (!returning) {
      returning = true;
      headingText.setText("Recent sites");
      while (stack.getComponentCount() > 4) stack.remove(4);
      addRecents();
      append(feedback);
      refreshActions(engineMissing);
    }
    recentHelp.setVisible(true);
    if (openSite.getParent() != recentRoutes) recentRoutes.add(openSite, 0);
    if (siteCount >= FILTER_THRESHOLD && filter.getParent() == null) addFilter();
  }

  private void showStartRoutes() {
    returning = false;
    headingText.setText("Open or start a site");
    while (heading.getComponentCount() > 2) heading.remove(2);
    while (stack.getComponentCount() > 4) stack.remove(4);
    addStartRoutes();
    append(feedback);
    refreshActions(engineMissing);
  }

  private static JPanel brandPanel() {
    var panel = new StudioPanel();
    panel.setName("welcomeBrand");
    panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
    panel.setBackground(Tokens.get().color("brand-ink", Theme.DARK));
    panel.setOpaque(true);
    panel.setBorder(Ui.pad(SPACE_32, SPACE_32, SPACE_32, SPACE_32));
    panel.setPreferredSize(new Dimension(BRAND_WIDTH, 0));
    var mark = new BrandMark();
    mark.setAlignmentX(LEFT_ALIGNMENT);
    var name = new JLabel("Assembly Studio");
    name.setFont(StudioTheme.font("ui-display"));
    name.setForeground(Tokens.get().color("syn-name", Theme.DARK));
    name.setAlignmentX(LEFT_ALIGNMENT);
    var note =
        new JLabel(
            "<html>Write design files and preview changes<br>to your Minecraft world.</html>");
    note.setFont(StudioTheme.font("ui-body"));
    note.setForeground(Tokens.get().color("text-secondary", Theme.DARK));
    note.setAlignmentX(LEFT_ALIGNMENT);
    panel.add(mark);
    panel.add(Box.createVerticalStrut(SPACE_24));
    panel.add(name);
    panel.add(Box.createVerticalGlue());
    panel.add(note);
    return panel;
  }

  /// Keeps the server button and its explanation in step with the window's action availability.
  public void refreshActions(boolean missingEngine) {
    var previousFocus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    var oldOpen = openSite;
    engineMissing = missingEngine;
    engineSlot.removeAll();
    if (missingEngine) engineSlot.add(engineBanner, BorderLayout.CENTER);
    var reason = actions.unavailableReason(START_FROM_SERVER);
    if (returning) {
      serverAlternative.removeAll();
      var server = serverButton(reason, false);
      serverAlternative.add(server, BorderLayout.WEST);
      serverAlternative.setMaximumSize(server.getMaximumSize());
      serverReason.setText(reason);
      serverReason.setVisible(reason != null);
    } else {
      routeRows.removeAll();
      openSite =
          command(
              missingEngine ? Buttons.secondary("Open site…") : Buttons.primary("Open site…"),
              OPEN_SITE,
              "openSiteFolder");
      shortcut(openSite, OPEN_SITE);
      var local =
          new RouteLine(
              "folder",
              "text-primary",
              "Open an existing site",
              missingEngine
                  ? "Choose a folder containing site.ae. You can edit its files without an engine."
                  : "Choose a folder containing site.ae.",
              openSite,
              2 * SPACE_24);
      var remote =
          new RouteLine(
              "server",
              "text-primary",
              "Start with a server region",
              reason == null ? SERVER_DESCRIPTION : reason,
              serverButton(reason, true),
              2 * SPACE_24);
      remote.setBorder(
          BorderFactory.createCompoundBorder(
              Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0),
              Ui.pad(SPACE_12, 0, actions.siteActions().has(OPEN_EXAMPLE) ? SPACE_12 : 0, 0)));
      local.setBorder(Ui.pad(0, 0, SPACE_12, 0));
      routeRows.add(local);
      routeRows.add(remote);
      if (oldOpen != null && previousFocus == oldOpen) openSite.requestFocusInWindow();
    }
    if (!missingEngine && previousFocus == chooseEngine) initialFocus().requestFocusInWindow();
    revalidate();
    repaint();
  }

  /// The most recently opened site is the default, even when its first action is Locate.
  public JComponent initialFocus() {
    if (firstRecentRow != null) return firstRecentRow;
    if (missingToggle != null) return missingToggle;
    return engineMissing ? chooseEngine : openSite;
  }

  public RecentChoice selectedRecent() {
    return selectedRecent;
  }

  private enum Availability {
    CHECKING,
    AVAILABLE,
    MISSING,
    UNREACHABLE
  }

  public static final class RecentChoice {
    private RecentSite site;
    private Availability state = Availability.CHECKING;
    private boolean previousCheckFailed;
    private boolean firstCheck = true;

    private RecentChoice(RecentSite site) {
      this.site = site;
    }

    public RecentSite site() {
      return site;
    }

    public boolean available() {
      return state == Availability.AVAILABLE;
    }

    public boolean unreachable() {
      return state == Availability.UNREACHABLE;
    }

    public boolean checking() {
      return state == Availability.CHECKING;
    }

    public boolean missing() {
      return state == Availability.MISSING;
    }
  }

  public void showFeedback(String text) {
    feedback.setText(text);
    feedback.setVisible(text != null && !text.isBlank());
  }

  private void addRecents() {
    recentScroll.setName("recentSitesScroll");
    recentScroll.getAccessibleContext().setAccessibleName("Recent sites list");
    recentScroll.setBorder(null);
    recentScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    append(recentScroll);
    append(Box.createVerticalStrut(SPACE_8));
    recentHelp = Ui.small("If a site has moved, open its new folder.", "text-secondary");
    recentHelp.setName("welcomeRecentHelp");
    append(recentHelp);
    append(Box.createVerticalStrut(SPACE_16));
    openSite = command(Buttons.secondary("Open site…"), OPEN_SITE, "openSiteFolder");
    openSite.setIcon(Icons.get("folder", StudioTheme.px("icon-md"), "text-primary"));
    serverAlternative.setOpaque(false);
    recentRoutes = Ui.row(SPACE_8, openSite, serverAlternative, openPlan(false));
    append(recentRoutes);
    append(serverReason);
  }

  private void append(Component component) {
    if (component instanceof JComponent item) item.setAlignmentX(LEFT_ALIGNMENT);
    stack.add(component);
  }

  private JButton openPlan(boolean withIcon) {
    var button =
        command(
            Buttons.quiet("Open plan folder…", Buttons.Height.COMPACT),
            OPEN_PLAN,
            "openPlanDirectory");
    if (withIcon) button.setIcon(Icons.get("plan", StudioTheme.px("icon-md"), "text-primary"));
    return button;
  }

  private JButton serverButton(String reason, boolean withShortcut) {
    var button =
        command(Buttons.secondary("New site from a server…"), START_FROM_SERVER, "startFromServer");
    if (withShortcut && reason == null) shortcut(button, START_FROM_SERVER);
    return button;
  }

  private JButton command(JButton button, String id, String name) {
    button.setName(name);
    button.putClientProperty("studio.actionId", id);
    var label = button.getText();
    button
        .getAccessibleContext()
        .setAccessibleName(label.endsWith("…") ? label.substring(0, label.length() - 1) : label);
    var reason = actions.unavailableReason(id);
    button.setEnabled(reason == null);
    button.setToolTipText(reason);
    button.getAccessibleContext().setAccessibleDescription(reason);
    button.addActionListener(event -> MenuBars.dispatch(actions, id));
    return button;
  }

  private static void shortcut(JButton button, String id) {
    shortcut(button, Actions.get(id));
  }

  private static void shortcut(JButton button, StudioAction action) {
    var key = action.keyText();
    if (key.isEmpty()) return;
    var text = button.getText();
    button.setText(text + "  " + key);
    button.setToolTipText(text + " (" + key + ")");
  }

  private void configureFilter() {
    filter.putClientProperty("JTextField.placeholderText", "Name or path");
    filter.setName("recentSiteFilter");
    filter.getAccessibleContext().setAccessibleName("Filter recent sites by name or path");
    var size =
        new Dimension(
            StudioTheme.px("dock-navigation-min-width"), StudioTheme.px("control-height-compact"));
    filter.setPreferredSize(size);
    filter.setMaximumSize(size);
    filter.addActionListener(event -> {
      if (selectedRecent != null) runRecent(selectedRecent);
    });
    filter
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                showFilteredRecents();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                showFilteredRecents();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                showFilteredRecents();
              }
            });
  }

  private void checkAvailability(List<RecentSite> sites) {
    recentSites = List.copyOf(sites);
    var previous = new HashMap<Path, RecentChoice>();
    for (var choice : checked) previous.put(choice.site().path(), choice);
    var next = new ArrayList<RecentChoice>(sites.size());
    initialRemaining = 0;
    for (var site : sites) {
      var choice = reconcileRecent(previous.remove(site.path()), site);
      if (choice.firstCheck) initialRemaining++;
      next.add(choice);
    }
    for (var removed : previous.values()) {
      var attempt = availability.remove(removed);
      if (attempt != null) attempt.stop().run();
    }
    checked = next;
    if (initialRemaining > 0 && availabilityReady.isDone())
      availabilityReady = new CompletableFuture<>();
    showFilteredRecents();
    if (initialRemaining == 0 && !checked.isEmpty()) availabilityReady.complete(null);
    for (var choice : checked)
      if (choice.firstCheck && !availability.containsKey(choice)) check(choice);
  }

  private RecentChoice reconcileRecent(RecentChoice existing, RecentSite site) {
    if (existing == null) return new RecentChoice(site);
    if (!existing.site().equals(site)) {
      // An in-flight check belongs to the folder, even if its history metadata changes.
      existing.site = site;
      if (!existing.available() && !availability.containsKey(existing)) check(existing, false);
    }
    return existing;
  }

  /// Rechecks just the selected folder, leaving every other row usable.
  public void retrySelectedRecent() {
    if (selectedRecent != null && selectedRecent.unreachable()) check(selectedRecent);
  }

  /// A returning drive can make the saved path usable again without changing it.
  public void recheckUnreachable() {
    checked.stream().filter(RecentChoice::unreachable).forEach(this::check);
  }

  /// The folder may have become unavailable while Studio still had its workspace open.
  public void recheckClosedSite(Path site) {
    for (var choice : checked) {
      if (choice.site().path().equals(site)) {
        if (!availability.containsKey(choice)) check(choice, false);
        return;
      }
    }
  }

  private void check(RecentChoice choice) {
    check(choice, true);
  }

  private void check(RecentChoice choice, boolean showChecking) {
    if (showChecking) {
      choice.state = Availability.CHECKING;
      rowUpdates.getOrDefault(choice, () -> {}).run();
    }
    var attempt = checkFolder.apply(choice.site().path());
    availability.put(choice, attempt);
    attempt
        .result()
        .whenCompleteAsync(
            (found, failure) -> {
              if (availability.get(choice) != attempt) return;
              availability.remove(choice);
              var before = choice.state;
              choice.state =
                  failure != null
                      ? Availability.UNREACHABLE
                      : found ? Availability.AVAILABLE : Availability.MISSING;
              choice.previousCheckFailed = choice.unreachable();
              if (before != choice.state && (choice.missing() || before == Availability.MISSING)) {
                var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
                boolean inList =
                    focus != null && SwingUtilities.isDescendingFrom(focus, recentList);
                showFilteredRecents();
                if (inList) initialFocus().requestFocusInWindow();
              } else if (before != choice.state) {
                rowUpdates.getOrDefault(choice, () -> {}).run();
              }
              if (choice.firstCheck) {
                choice.firstCheck = false;
                if (--initialRemaining == 0) availabilityReady.complete(null);
              }
            },
            SwingUtilities::invokeLater);
  }

  private static boolean available(Path folder) throws IOException {
    var siteFile = folder.resolve("site.ae");
    try {
      return Files.readAttributes(siteFile, BasicFileAttributes.class).isRegularFile()
          && Files.isReadable(siteFile)
          && siteFile.toRealPath().startsWith(folder.toRealPath());
    } catch (NoSuchFileException gone) {
      return false;
    }
  }

  private static String unreachableReason(Path path) {
    return "Can't reach this folder: " + path;
  }

  private void showFilteredRecents() {
    if (checked.isEmpty()) return;
    var query = filter.getText().strip().toLowerCase(Locale.ROOT);
    rowUpdates.clear();
    recentList.removeAll();
    firstRecentRow = null;
    missingToggle = null;
    clearFilter = null;
    selectedRecent = null;
    var header = recentColumns();
    int actionWidth =
        Buttons.link("Locate…", Buttons.Height.COMPACT).getPreferredSize().width
            + Buttons.primary("Retry", Buttons.Height.COMPACT).getPreferredSize().width
            + SPACE_8;
    int statusWidth =
        Math.max(
            new Chip("Can't reach this folder", Chip.Kind.WARN).getPreferredSize().width,
            new Chip("Checking site folder…", Chip.Kind.INFO).getPreferredSize().width);
    var lastOpened = Ui.small("Last opened", "text-secondary");
    int dateWidth =
        Math.max(
            lastOpened.getPreferredSize().width,
            Ui.small(NO_OPEN_DATE, "text-secondary").getPreferredSize().width);
    var widths = new RecentColumnWidths(statusWidth, dateWidth, actionWidth);
    lastOpened.setPreferredSize(new Dimension(dateWidth, lastOpened.getPreferredSize().height));
    layoutColumns(
        header,
        iconSpace(),
        Ui.small("Site", "text-secondary"),
        space(statusWidth),
        lastOpened,
        space(actionWidth));
    recentList.add(header);
    var shown = new ArrayList<RecentChoice>();
    for (var choice : checked) {
      var path = choice.site().path();
      if (!query.isEmpty()
          && !path.toString().toLowerCase(Locale.ROOT).contains(query)
          && !shortPath(path).toLowerCase(Locale.ROOT).contains(query)) continue;
      shown.add(choice);
    }
    shownMissing = shown.stream().filter(RecentChoice::missing).toList();
    boolean group = hasMissingGroup();
    for (var choice : shown) {
      if (group && choice.missing()) continue;
      addRecentRow(choice, widths, false);
    }
    if (group) {
      recentList.add(Box.createVerticalStrut(SPACE_4));
      recentList.add(missingRow(shownMissing.size()));
      if (missingExpanded) {
        var groupedWidths = new RecentColumnWidths(0, 0, actionWidth);
        for (var choice : shownMissing) addRecentRow(choice, groupedWidths, true);
      }
    }
    if (shown.isEmpty()) {
      recentList.removeAll();
      clearFilter = Buttons.secondary("Clear filter", Buttons.Height.COMPACT);
      clearFilter.setName("clearRecentFilter");
      clearFilter.addActionListener(event -> {
        filter.setText("");
        filter.requestFocusInWindow();
      });
      recentList.add(empty("search", "No sites match this filter.", clearFilter));
    }
    recentScroll.getViewport().setViewPosition(new java.awt.Point());
    revalidate();
    repaint();
  }

  private record RecentColumnWidths(int status, int date, int action) {}

  private void addRecentRow(RecentChoice choice, RecentColumnWidths widths, boolean grouped) {
    var recent = new RecentRow(choice, widths, grouped);
    rowUpdates.put(choice, recent::refresh);
    recent.refresh();
    var row = recent.row;
    if (firstRecentRow == null && !grouped) {
      firstRecentRow = row;
      selectedRecent = choice;
    }
    recentList.add(Box.createVerticalStrut(SPACE_4));
    recentList.add(row);
  }

  private JPanel missingRow(int count) {
    var row = recentColumns();
    row.setName("missingSitesRow");
    var icon = new JLabel(Icons.get("warning", StudioTheme.px("icon-md"), "warning-text"));
    var title = Ui.title(count + " sites not found");
    var detail = Ui.small("Studio found no site.ae in their folders.", "text-secondary");
    var names = Ui.column(StudioTheme.px("space-2"), title, detail);
    missingToggle =
        command(
            Buttons.quiet(missingExpanded ? "Hide sites" : "Show sites", Buttons.Height.COMPACT),
            TOGGLE_MISSING,
            "toggleMissingSites");
    missingToggle.setIcon(
        Icons.get(
            missingExpanded ? "chevron-down" : "chevron-right",
            StudioTheme.px("icon-sm"),
            "text-secondary"));
    missingToggle
        .getAccessibleContext()
        .setAccessibleName(missingExpanded ? "Hide missing sites" : "Show missing sites");
    JComponent controls = missingToggle;
    if (missingExpanded) {
      var remove =
          command(
              Buttons.secondary("Remove all", Buttons.Height.COMPACT),
              REMOVE_MISSING,
              "removeMissingSites");
      if (remove.isEnabled()) {
        var hint =
            "Remove all " + count + " sites shown here from recents. Their folders stay unchanged.";
        remove.setToolTipText(hint);
        remove.getAccessibleContext().setAccessibleDescription(hint);
      }
      controls = Ui.row(SPACE_8, missingToggle, remove);
    }
    row.getAccessibleContext().setAccessibleName(title.getText());
    layoutColumns(row, icon, names, space(0), space(0), controls);
    return row;
  }

  public boolean hasMissingGroup() {
    return shownMissing.size() >= COLLAPSE_MISSING;
  }

  public void toggleMissingSites() {
    missingExpanded = !missingExpanded;
    showFilteredRecents();
    if (missingToggle != null) missingToggle.requestFocusInWindow();
  }

  /// The missing sites shown by the current recent-site filter.
  public List<Path> missingSites() {
    return shownMissing.stream().map(choice -> choice.site().path()).toList();
  }

  private static EmptyState empty(String icon, String title, JButton action) {
    var label = Ui.small("", "text-secondary");
    label.setVisible(false);
    return new EmptyState(icon, Ui.heading(title), label, action);
  }

  private static JLabel recentDate(RecentSite site, int dateWidth) {
    var date =
        Ui.small(
            site.lastOpened() == null ? NO_OPEN_DATE : Dates.day(site.lastOpened()),
            "text-secondary");
    var fullDate =
        site.lastOpened() == null
            ? "Last opened time not recorded"
            : Dates.format(site.lastOpened());
    date.setToolTipText(fullDate);
    date.getAccessibleContext().setAccessibleName(fullDate);
    date.setPreferredSize(new Dimension(dateWidth, date.getPreferredSize().height));
    return date;
  }

  private static void fillRecentCell(
      JPanel cell, JComponent content, int anchor, int minimumWidth) {
    int width = minimumWidth;
    if (content != null) {
      var constraints = new GridBagConstraints();
      constraints.anchor = anchor;
      constraints.weightx = 1;
      cell.add(content, constraints);
      width = Math.max(width, content.getPreferredSize().width);
    }
    cell.setPreferredSize(new Dimension(width, cell.getPreferredSize().height));
  }

  private final class RecentRow {
    private final RecentChoice choice;
    private final RecentColumnWidths widths;
    private final boolean grouped;
    private final JPanel row = recentColumns();
    private final JLabel title = Ui.title("");
    private final JPanel status;
    private final JPanel trailing;
    private final JButton open = Buttons.secondary("Open", Buttons.Height.COMPACT);
    private final JButton locate = Buttons.link("Locate…", Buttons.Height.COMPACT);
    private final JButton retry = Buttons.primary("Retry", Buttons.Height.COMPACT);
    private final JButton remove = Buttons.secondary("Remove", Buttons.Height.COMPACT);

    private RecentRow(RecentChoice choice, RecentColumnWidths widths, boolean grouped) {
      this.choice = choice;
      this.widths = widths;
      this.grouped = grouped;
      var site = choice.site();
      var path = site.path();
      var fileName = path.getFileName();
      var name = fileName == null ? path.toString() : fileName.toString();
      row.setName("recentSiteRow");
      row.setFocusable(true);
      row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
      applyRowAppearance();
      var icon = new JLabel(Icons.get("folder", StudioTheme.px("icon-md"), "text-secondary"));
      title.putClientProperty("html.disable", true);
      title.setText(name);
      title.setToolTipText("Site: " + name);
      var location =
          Ui.small(choice.missing() ? path.toString() : shortPath(path), "text-secondary");
      location.setFont(StudioTheme.font("code-small"));
      location.setToolTipText(path.toString());
      location.getAccessibleContext().setAccessibleName(path.toString());
      var names = Ui.column(StudioTheme.px("space-2"), title, location);
      var date = grouped ? space(0) : recentDate(site, widths.date());
      status = recentCell(widths.status());
      trailing = recentCell(widths.action());
      bindActions(name, path);
      layoutColumns(row, icon, names, status, date, trailing);
      installInteraction(icon, location);
    }

    private void bindActions(String name, Path path) {
      bind(remove, REMOVE_RECENT, "removeMissingSite", "Remove missing site " + path);
      remove.setToolTipText("Remove this site from recents. Its folder stays unchanged.");
      bind(open, OPEN_RECENT, "openRecentSite", "Open site " + name);
      bind(locate, LOCATE_RECENT, "locateRecentSite", "Locate " + name);
      locate.setToolTipText("Open the site from its new folder");
      bind(retry, RETRY_RECENT, "retryRecentSite", "Retry checking the folder for " + name);
    }

    private void bind(JButton button, String action, String name, String accessibleName) {
      button.setName(name);
      button.putClientProperty("studio.actionId", action);
      button.getAccessibleContext().setAccessibleName(accessibleName);
      button.addActionListener(event -> runRecent(choice, action));
    }

    private void applyRowAppearance() {
      boolean available = choice.available();
      row.getAccessibleContext()
          .setAccessibleName((available ? "Open " : "Unavailable site ") + choice.site().path());
      StudioTheme.fg(title, available ? "text-primary" : "text-secondary");
    }

    private JComponent badge() {
      return switch (choice.state) {
        case CHECKING -> new Chip("Checking site folder…", Chip.Kind.INFO);
        case AVAILABLE -> choice.site().demo() ? new Chip("Demo", Chip.Kind.INFO) : null;
        case MISSING ->
            grouped
                ? null
                : warningBadge("Site not found", "No readable site.ae was found at this location.");
        case UNREACHABLE ->
            warningBadge("Can't reach this folder", unreachableReason(choice.site().path()));
      };
    }

    private JComponent controls() {
      return switch (choice.state) {
        case AVAILABLE -> open;
        case MISSING -> Ui.row(SPACE_8, locate, remove);
        case UNREACHABLE -> Ui.row(SPACE_8, locate, retry);
        case CHECKING -> choice.previousCheckFailed ? Ui.row(SPACE_8, locate, retry) : null;
      };
    }

    private void refresh() {
      applyRowAppearance();
      status.removeAll();
      fillRecentCell(status, badge(), GridBagConstraints.WEST, widths.status());
      // Keep keyboard focus within this row when a check replaces the focused control.
      boolean shiftFocus =
          open.isFocusOwner()
              || locate.isFocusOwner()
              || retry.isFocusOwner()
              || remove.isFocusOwner();
      retry.setEnabled(choice.unreachable());
      retry.setToolTipText(choice.unreachable() ? null : "Checking this site folder.");
      trailing.removeAll();
      fillRecentCell(trailing, controls(), GridBagConstraints.EAST, widths.action());
      row.getInputMap(JComponent.WHEN_FOCUSED)
          .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), recentAction(choice));
      if (shiftFocus) row.requestFocusInWindow();
      row.revalidate();
      row.repaint();
    }

    private void installInteraction(JLabel icon, JLabel location) {
      var focus =
          new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
              selectedRecent = choice;
              StudioTheme.bg(row, "surface-selected-focus");
              row.setBorder(rowBorder(true));
              row.scrollRectToVisible(new Rectangle(row.getSize()));
            }

            @Override
            public void focusLost(FocusEvent event) {
              row.setOpaque(false);
              row.setBorder(rowBorder(false));
            }
          };
      row.addFocusListener(focus);
      for (var button : List.of(open, locate, retry, remove)) button.addFocusListener(focus);
      var mouse =
          new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
              if (!SwingUtilities.isLeftMouseButton(event)) return;
              row.requestFocusInWindow();
              selectedRecent = choice;
              if (event.getClickCount() == 2) runRecent(choice);
            }
          };
      for (var target : List.of(row, icon, title, location)) target.addMouseListener(mouse);
      var activate =
          new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
              runRecent(choice);
            }
          };
      row.getActionMap().put(OPEN_RECENT, activate);
      row.getActionMap().put(LOCATE_RECENT, activate);
      row.getActionMap().put(RETRY_RECENT, activate);
    }
  }

  private static Chip warningBadge(String text, String hint) {
    var badge = new Chip(text, Chip.Kind.WARN);
    badge.setToolTipText(hint);
    return badge;
  }

  private static String recentAction(RecentChoice choice) {
    return switch (choice.state) {
      case AVAILABLE -> OPEN_RECENT;
      case MISSING -> LOCATE_RECENT;
      case UNREACHABLE -> RETRY_RECENT;
      case CHECKING -> null;
    };
  }

  private void runRecent(RecentChoice choice) {
    var id = recentAction(choice);
    if (id != null) runRecent(choice, id);
  }

  private void runRecent(RecentChoice choice, String id) {
    selectedRecent = choice;
    MenuBars.dispatch(actions, id);
  }

  private static String shortPath(Path path) {
    if (path.equals(HOME)) return "~";
    return path.startsWith(HOME)
        ? "~" + java.io.File.separator + HOME.relativize(path)
        : path.toString();
  }

  private static JPanel recentColumns() {
    var row = new StudioPanel(new GridBagLayout());
    row.setOpaque(false);
    row.setBorder(rowBorder(false));
    return row;
  }

  private static Border rowBorder(boolean focused) {
    return BorderFactory.createCompoundBorder(
        new FocusRingBorder(focused), Ui.pad(0, SPACE_12, 0, SPACE_12));
  }

  private static void layoutColumns(
      JPanel row,
      JComponent icon,
      JComponent names,
      JComponent status,
      JComponent date,
      JComponent action) {
    var constraints = new GridBagConstraints();
    constraints.gridy = 0;
    constraints.anchor = GridBagConstraints.WEST;
    constraints.insets = new Insets(0, 0, 0, SPACE_12);
    row.add(icon, constraints);

    constraints.fill = GridBagConstraints.HORIZONTAL;
    constraints.weightx = 1;
    names.setPreferredSize(new Dimension(1, names.getPreferredSize().height));
    names.setMinimumSize(names.getPreferredSize());
    row.add(names, constraints);

    constraints.weightx = 0;
    constraints.fill = GridBagConstraints.NONE;
    constraints.insets = new Insets(0, 0, 0, SPACE_8);
    row.add(status, constraints);
    row.add(date, constraints);
    constraints.insets = new Insets(0, 0, 0, 0);
    constraints.anchor = GridBagConstraints.EAST;
    row.add(action, constraints);

    int height =
        "recentSiteRow".equals(row.getName()) || "missingSitesRow".equals(row.getName())
            ? ROW_HEIGHT
            : ListRows.height();
    row.setMinimumSize(new Dimension(0, height));
    row.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
    row.setPreferredSize(new Dimension(row.getPreferredSize().width, height));
    row.setAlignmentX(LEFT_ALIGNMENT);
  }

  private static JComponent iconSpace() {
    return space(StudioTheme.px("icon-md"));
  }

  private static JComponent space(int width) {
    return (JComponent) Box.createHorizontalStrut(width);
  }

  private static JPanel recentCell(int width) {
    var cell = new StudioPanel(new GridBagLayout());
    cell.setOpaque(false);
    int height = Buttons.Height.COMPACT.pixels();
    cell.setPreferredSize(new Dimension(width, height));
    cell.setMinimumSize(cell.getPreferredSize());
    return cell;
  }

  @Override
  public void doLayout() {
    routeRows.invalidate();
    stack.invalidate();
    if (returning) {
      int remainder = getHeight() - SPACE_24 - SPACE_32;
      for (var child : stack.getComponents()) {
        if (child != recentScroll && child.isVisible())
          remainder -= child.getPreferredSize().height;
      }
      int height =
          reserveRecents
              ? Math.max(ROW_HEIGHT, remainder)
              : Math.min(recentList.getPreferredSize().height, Math.max(ROW_HEIGHT, remainder));
      recentScroll.setPreferredSize(new Dimension(1, height));
    }
    super.doLayout();
  }

  @Override
  public void removeNotify() {
    var current = List.copyOf(availability.values());
    availability.clear();
    current.forEach(check -> check.stop().run());
    if (recentsIndicator != null) recentsIndicator.stop();
    if (recentsDeadline != null) recentsDeadline.stop();
    availabilityReady.complete(null);
    super.removeNotify();
  }

  /// Signals that the initial recent-site lookup completed and its rows are ready to paint.
  public CompletionStage<Void> recentsReady() {
    return availabilityReady.minimalCompletionStage();
  }

  private final class RouteLine extends StudioPanel {
    private final JLabel icon;
    private final JLabel name;
    private final Prose description;
    private final JButton button;
    private final int outerInset;

    RouteLine(
        String glyph, String tone, String title, String text, JButton button, int outerInset) {
      super(new BorderLayout(SPACE_12, 0));
      this.button = button;
      this.outerInset = outerInset;
      setOpaque(false);
      icon = new JLabel(Icons.get(glyph, StudioTheme.px("icon-md"), tone));
      name = Ui.title(title);
      StudioTheme.fg(name, tone);
      description = Prose.small(text, "text-secondary");
      description.setFocusable(false);
      add(icon, BorderLayout.WEST);
      add(Ui.column(StudioTheme.px("space-2"), name, description), BorderLayout.CENTER);
      var trailing = new StudioPanel(new GridBagLayout());
      trailing.setOpaque(false);
      trailing.add(button);
      add(trailing, BorderLayout.EAST);
    }

    @Override
    public Dimension getPreferredSize() {
      var insets = getInsets();
      int width =
          WelcomePanel.this.getWidth()
              - BRAND_WIDTH
              - 2 * SPACE_32
              - outerInset
              - insets.left
              - insets.right
              - 2 * SPACE_12
              - icon.getPreferredSize().width
              - button.getPreferredSize().width;
      description.setWidthHint(Math.max(0, width));
      var preferred = super.getPreferredSize();
      int textHeight =
          name.getPreferredSize().height
              + StudioTheme.px("space-2")
              + description.getPreferredSize().height;
      preferred.height =
          Math.max(textHeight, button.getPreferredSize().height) + insets.top + insets.bottom;
      return preferred;
    }

    @Override
    public Dimension getMaximumSize() {
      return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }
  }

  private static final class RecentList extends StudioPanel implements Scrollable {
    RecentList() {
      setName("recentSites");
      setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
      StudioTheme.bg(this, "surface-editor");
      setBorder(Ui.pad(SPACE_8, SPACE_8, SPACE_8, SPACE_8));
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
      return ROW_HEIGHT + SPACE_4;
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
      return Math.max(ROW_HEIGHT, visible.height - ROW_HEIGHT);
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
      return false;
    }
  }

  private static final class FocusRingBorder extends AbstractBorder {
    private final boolean visible;

    FocusRingBorder(boolean visible) {
      this.visible = visible;
    }

    @Override
    public void paintBorder(
        Component component, Graphics graphics, int x, int y, int width, int height) {
      if (!visible) return;
      graphics.setColor(StudioTheme.color("focus-ring"));
      for (int inset = 0; inset < FOCUS_STROKE; inset++) {
        graphics.drawRect(x + inset, y + inset, width - 1 - inset * 2, height - 1 - inset * 2);
      }
    }

    @Override
    public Insets getBorderInsets(Component component) {
      return new Insets(FOCUS_STROKE, FOCUS_STROKE, FOCUS_STROKE, FOCUS_STROKE);
    }
  }
}
