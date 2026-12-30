package org.assemblyengine.studio.shell;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.AbstractAction;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.PaneCard;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Opens a site or the sample, starts a site from a server, or returns to a recent site.
///
/// A first visit leads with the routes that work without anything installed. A returning builder
/// leads with recent sites, and the same routes stay below them. The engine note comes last and
/// never takes focus: only the server route needs an engine.
///
/// Everything sits in one column on the window's base surface: the brand, then the choices and the
/// engine note as rounded cards, like the regions of the workspace. The column is centered and no
/// wider than `layout-welcome-width`, so a wide window adds margin rather than empty card.
public final class WelcomePanel extends StudioPanel {
  public static final String OPEN_EXAMPLE = StartRoutes.OPEN_SAMPLE;
  private static final int SPACE_4 = StudioTheme.px("space-4");
  private static final int SPACE_8 = StudioTheme.px("space-8");
  private static final int SPACE_12 = StudioTheme.px("space-12");
  private static final int SPACE_16 = StudioTheme.px("space-16");
  private static final int SPACE_24 = StudioTheme.px("space-24");
  private static final int SPACE_32 = StudioTheme.px("space-32");
  private static final int COLUMN_WIDTH = StudioTheme.px("layout-welcome-width");
  private static final int FILTER_THRESHOLD = 4;
  private static final String HISTORY_UNREADABLE =
      "Studio couldn’t read recent sites. Open a site below to continue.";

  private final Consumer<JComponent> focuser;
  private final RecentSiteList recents;
  private final StartRoutes routes;
  private final EngineNote engineNote;
  private final JPanel engineCard = new PaneCard(new BorderLayout());
  private final JPanel engineSlot = new EngineSlot();
  private final JPanel recentsCard = new PaneCard(new BorderLayout());
  private final JPanel stack = new StudioPanel();
  private final JPanel heading;
  private final JLabel headingText;
  private final JLabel recentHelp =
      Ui.small("If a site has moved, open its new folder.", "text-secondary");
  private final JLabel feedback = Ui.small("", "text-secondary");
  private final JPanel content = new StudioPanel(new BorderLayout());
  private JPanel brand;
  private boolean returning;
  private boolean awaitingRecents;
  private boolean reserveRecents;
  private boolean engineMissing;
  private @Nullable Timer recentsIndicator;
  private @Nullable Timer recentsDeadline;

  /// @param recents the history, or null while it is still being read
  public WelcomePanel(@Nullable List<RecentSite> recents, ActionContext actions) {
    this(recents, actions, WorldOpening.LEGACY);
  }

  public WelcomePanel(
      @Nullable List<RecentSite> recents, ActionContext actions, WorldOpening opening) {
    this(recents, actions, FolderChecks.onDisk(opening), WelcomePanel::focus);
  }

  /// @param recents the history, or null while it is still being read
  WelcomePanel(
      @Nullable List<RecentSite> recents,
      ActionContext actions,
      Function<Path, FolderCheck> checkFolder) {
    this(recents, actions, new FolderChecks(checkFolder), WelcomePanel::focus);
  }

  WelcomePanel(
      @Nullable List<RecentSite> recents,
      ActionContext actions,
      Function<Path, FolderCheck> checkFolder,
      Consumer<JComponent> focuser) {
    this(recents, actions, new FolderChecks(checkFolder), focuser);
  }

  private static void focus(JComponent target) {
    target.requestFocusInWindow();
  }

  private WelcomePanel(
      @Nullable List<RecentSite> history,
      ActionContext actions,
      FolderChecks checks,
      Consumer<JComponent> focuser) {
    super(new BorderLayout());
    this.focuser = focuser;
    this.recents = new RecentSiteList(actions, checks, focuser);
    if (checks.worlds) recentHelp.setText("If a folder has moved, open its new location.");
    awaitingRecents = history == null;
    reserveRecents = awaitingRecents;
    returning = history == null || !history.isEmpty();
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
    routes = new StartRoutes(actions, this::lineWidth, new SamplePreview(), checks.worlds);
    engineNote = new EngineNote(actions, this::lineWidth);
    engineSlot.setOpaque(false);
    StudioTheme.bg(engineCard, "surface-panel");
    engineCard.add(engineNote, BorderLayout.CENTER);
    recentsCard.add(recents.view(), BorderLayout.CENTER);

    StudioTheme.bg(this, "surface-base");
    content.setOpaque(false);
    stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
    stack.setOpaque(false);
    content.add(PaneContent.top(stack), BorderLayout.CENTER);
    add(content, BorderLayout.CENTER);

    headingText = Ui.heading("");
    heading = Ui.row(0, headingText, Box.createHorizontalGlue());
    heading.setMinimumSize(new Dimension(0, StudioTheme.px("control-height")));
    heading.setPreferredSize(heading.getMinimumSize());
    heading.setMaximumSize(new Dimension(Integer.MAX_VALUE, heading.getPreferredSize().height));
    recentHelp.setName("welcomeRecentHelp");
    feedback.setName("welcomeFeedback");
    feedback.setBorder(Ui.pad(SPACE_8, 0, 0, 0));
    feedback.setVisible(false);
    if (history != null && history.size() >= FILTER_THRESHOLD) addFilter();

    compose();
    if (history == null) waitForRecents();
    else if (returning) recents.show(history);
  }

  /// The width of the Welcome column, which is also the width a route has for its card.
  private int lineWidth() {
    return Math.max(0, Math.min(getWidth() - 2 * SPACE_32, COLUMN_WIDTH));
  }

  /// Lays the stack out for what the window shows now. Recent sites lead when there are any, and
  /// the routes and the engine note follow in a fixed order so a change above never moves them
  /// beyond the height of what changed.
  private void compose() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    stack.removeAll();
    headingText.setText(
        recents.worlds()
            ? (returning ? "Recent folders" : "Open a world or site")
            : (returning ? "Recent sites" : "Open or start a site"));
    // Beside recent sites the brand takes one line, so the list keeps its rows in a short window.
    brand = brandPanel(returning);
    append(brand);
    append(Box.createVerticalStrut(SPACE_24));
    append(heading);
    append(Box.createVerticalStrut(SPACE_8));
    if (returning) {
      append(recentsCard);
      append(Box.createVerticalStrut(SPACE_8));
      append(recentHelp);
      append(Box.createVerticalStrut(SPACE_12));
    }
    routes.arrange(returning);
    append(routes);
    append(feedback);
    append(Box.createVerticalStrut(SPACE_12));
    append(engineSlot);
    refreshActions(engineMissing);
    if (focus instanceof JButton button && SwingUtilities.isDescendingFrom(button, routes))
      focuser.accept(button);
    revalidate();
    repaint();
  }

  private void append(Component component) {
    if (component instanceof JComponent item) item.setAlignmentX(LEFT_ALIGNMENT);
    stack.add(component);
  }

  private void addFilter() {
    var label = Ui.small("Filter", "text-secondary");
    label.setLabelFor(recents.filter());
    heading.add(label);
    heading.add(Box.createHorizontalStrut(SPACE_8));
    heading.add(recents.filter());
  }

  private void removeFilter() {
    while (heading.getComponentCount() > 2) heading.remove(2);
  }

  private void waitForRecents() {
    recents.awaitHistory();
    recentHelp.setVisible(false);
    recentsIndicator =
        new Timer(
            300,
            event ->
                recents.notice(
                    recents.worlds() ? "Loading recent folders…" : "Loading recent sites…"));
    recentsDeadline = new Timer(10_000, event -> recentsTimedOut());
    recentsIndicator.setRepeats(false);
    recentsDeadline.setRepeats(false);
    recentsIndicator.start();
    recentsDeadline.start();
  }

  /// The timers exist whenever the history is awaited: the constructor starts them then.
  private void stopWaiting() {
    Objects.requireNonNull(recentsIndicator).stop();
    Objects.requireNonNull(recentsDeadline).stop();
  }

  void recentsTimedOut() {
    if (!awaitingRecents) return;
    stopWaiting();
    reserveRecents = false;
    recents.notice(
        recents.worlds()
            ? "Studio couldn’t read recent folders. Open a folder below to continue."
            : HISTORY_UNREADABLE);
    recents.releaseReady();
    revalidate();
  }

  /// Shows the current history without replacing the Welcome window or rechecking unchanged sites.
  public void updateRecents(List<RecentSite> sites) {
    if (!awaitingRecents && recents.shows(sites)) return;
    if (awaitingRecents) {
      awaitingRecents = false;
      reserveRecents = false;
      stopWaiting();
    }
    boolean wasReturning = returning;
    returning = !sites.isEmpty();
    if (sites.isEmpty()) recents.clear();
    // Moving a component that has focus drops it, so the stack is rebuilt only when the list
    // appears or leaves, and the filter only when the history crosses its threshold.
    boolean filtered = heading.getComponentCount() > 2;
    if (filtered && sites.size() < FILTER_THRESHOLD) removeFilter();
    if (!filtered && sites.size() >= FILTER_THRESHOLD) addFilter();
    recentHelp.setVisible(true);
    if (wasReturning != returning) compose();
    if (!sites.isEmpty()) recents.show(sites);
  }

  /// The mark beside the name and one line about Studio, on the base in the current theme's colors.
  /// A compact brand puts the line after the name rather than under it.
  private static JPanel brandPanel(boolean compact) {
    var mark = new BrandMark();
    mark.setAlignmentY(compact ? CENTER_ALIGNMENT : TOP_ALIGNMENT);
    var name = new JLabel("Assembly Studio");
    name.setFont(StudioTheme.font("ui-display"));
    StudioTheme.fg(name, "text-primary");
    var note =
        Ui.label(
            "Write design files and preview changes to your Minecraft world.", "text-secondary");
    note.setFont(StudioTheme.font("ui-body"));
    JPanel words;
    if (compact) {
      // Bottom alignment puts the two lines of different sizes on nearly one baseline.
      name.setAlignmentY(BOTTOM_ALIGNMENT);
      note.setAlignmentY(BOTTOM_ALIGNMENT);
      words = Ui.row(SPACE_12, name, note);
      words.setAlignmentY(CENTER_ALIGNMENT);
    } else {
      words = Ui.column(SPACE_4, name, note);
      words.setAlignmentY(TOP_ALIGNMENT);
    }
    var panel = Ui.row(SPACE_16, mark, words);
    panel.setName("welcomeBrand");
    return panel;
  }

  /// Keeps the routes and the engine note in step with the window's action availability.
  public void refreshActions(boolean missingEngine) {
    var previousFocus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    engineMissing = missingEngine;
    engineSlot.removeAll();
    if (missingEngine) engineSlot.add(engineCard, BorderLayout.CENTER);
    routes.refresh();
    // The note's button leaves the window with the note, and focus must not leave with it.
    if (!missingEngine && previousFocus == engineNote.choose()) focuser.accept(initialFocus());
    revalidate();
    repaint();
  }

  /// The most recently opened site is the default, even when its first action is Locate. Without
  /// recent sites it is Open site. The engine note is never the default.
  public JComponent initialFocus() {
    if (returning) {
      var recent = recents.initialFocus();
      if (recent != null) return recent;
    }
    return routes.openSite();
  }

  public @Nullable RecentChoice selectedRecent() {
    return recents.selected();
  }

  public void showFeedback(@Nullable String text) {
    feedback.setText(text);
    feedback.setVisible(text != null && !text.isBlank());
  }

  public void retrySelectedRecent() {
    recents.retrySelected();
  }

  /// A returning drive can make the saved path usable again without changing it.
  public void recheckUnreachable() {
    recents.recheckUnreachable();
  }

  /// The folder may have become unavailable while Studio still had its workspace open.
  public void recheckClosedSite(Path site) {
    recents.recheckClosed(site);
  }

  public boolean hasMissingGroup() {
    return recents.hasMissingGroup();
  }

  public void toggleMissingSites() {
    recents.toggleMissing();
  }

  /// The missing sites shown by the current recent-site filter.
  public List<Path> missingSites() {
    return recents.missingSites();
  }

  /// Signals that the initial recent-site lookup completed and its rows are ready to paint.
  public CompletionStage<Void> recentsReady() {
    return recents.ready();
  }

  /// Centers the column across the window, and places it a little above the middle while the column
  /// is shorter than the window. Feedback and the server route's reason are left out of that
  /// height, so text that comes and goes with them does not move the routes.
  @Override
  public void doLayout() {
    int spare = getWidth() - lineWidth();
    stack.invalidate();
    if (returning) sizeRecents();
    int steady = stack.getPreferredSize().height - routes.reasonHeight();
    if (feedback.isVisible()) steady -= feedback.getPreferredSize().height;
    // Slightly above the middle, where a centered block reads as centered.
    int top = Math.max(SPACE_24, (getHeight() - steady) * 2 / 5);
    // PaneContent adds its own inset on every side, which the margins already count.
    int inset = PaneContent.inset();
    content.setBorder(
        Ui.pad(top - inset, spare / 2 - inset, SPACE_24 - inset, spare - spare / 2 - inset));
    super.doLayout();
  }

  /// The list takes the height the rest of the column leaves, and no more than its rows need. The
  /// engine slot holds the note's height even while it is empty, so the routes do not move when an
  /// engine is found or lost.
  private void sizeRecents() {
    int remainder = getHeight() - 2 * SPACE_24;
    for (var child : stack.getComponents()) {
      if (child != recentsCard && child.isVisible()) remainder -= child.getPreferredSize().height;
    }
    int row = RecentColumns.ROW_HEIGHT;
    int height =
        reserveRecents
            ? Math.max(row, remainder)
            : Math.min(recents.contentHeight(), Math.max(row, remainder));
    recents.view().setPreferredSize(new Dimension(1, height));
  }

  /// Holds the engine card, and the card's height while it is absent.
  private final class EngineSlot extends StudioPanel {
    EngineSlot() {
      super(new BorderLayout());
    }

    @Override
    public Dimension getPreferredSize() {
      return new Dimension(super.getPreferredSize().width, engineCard.getPreferredSize().height);
    }

    @Override
    public Dimension getMaximumSize() {
      return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }
  }

  @Override
  public void removeNotify() {
    recents.stop();
    if (recentsIndicator != null) recentsIndicator.stop();
    if (recentsDeadline != null) recentsDeadline.stop();
    super.removeNotify();
  }
}
