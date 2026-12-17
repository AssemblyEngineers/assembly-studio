package org.assemblyengine.studio.shell;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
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
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.theme.Tokens;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Opens a site or the sample, starts a site from a server, or returns to a recent site.
///
/// A first visit leads with the routes that work without anything installed. A returning builder
/// leads with recent sites, and the same routes stay below them. The engine note comes last and
/// never takes focus: only the server route needs an engine.
public final class WelcomePanel extends StudioPanel {
  public static final String OPEN_EXAMPLE = StartRoutes.OPEN_SAMPLE;
  private static final Duration SAMPLE_READ_LIMIT = Duration.ofSeconds(5);
  private static final int SPACE_8 = StudioTheme.px("space-8");
  private static final int SPACE_16 = StudioTheme.px("space-16");
  private static final int SPACE_24 = StudioTheme.px("space-24");
  private static final int SPACE_32 = StudioTheme.px("space-32");
  private static final int BRAND_WIDTH = StudioTheme.px("dock-overlay-width");
  private static final int FILTER_THRESHOLD = 4;
  private static final String HISTORY_UNREADABLE =
      "Studio couldn't read recent sites. Open a site below to continue.";

  private final Consumer<JComponent> focuser;
  private final RecentSiteList recents;
  private final StartRoutes routes;
  private final EngineNote engineNote;
  private final JPanel engineSlot = new StudioPanel(new BorderLayout());
  private final JPanel stack = new StudioPanel();
  private final JPanel heading;
  private final JLabel headingText;
  private final JLabel recentHelp =
      Ui.small("If a site has moved, open its new folder.", "text-secondary");
  private final JLabel feedback = Ui.small("", "text-secondary");
  private final SamplePreview preview;
  private final Runnable stopSampleRead;
  private boolean returning;
  private boolean awaitingRecents;
  private boolean reserveRecents;
  private boolean engineMissing;
  private Timer recentsIndicator;
  private Timer recentsDeadline;

  /// @param recents the history, or null while it is still being read
  public WelcomePanel(List<RecentSite> recents, ActionContext actions) {
    this(recents, actions, FolderChecks.onDisk(), null, WelcomePanel::focus);
  }

  /// @param recents the history, or null while it is still being read
  /// @param sampleSite the folder of the sample, whose design is sketched beside its action
  public WelcomePanel(List<RecentSite> recents, ActionContext actions, Path sampleSite) {
    this(recents, actions, FolderChecks.onDisk(), sampleSite, WelcomePanel::focus);
  }

  WelcomePanel(
      List<RecentSite> recents, ActionContext actions, Function<Path, FolderCheck> checkFolder) {
    this(recents, actions, new FolderChecks(checkFolder), null, WelcomePanel::focus);
  }

  WelcomePanel(
      List<RecentSite> recents,
      ActionContext actions,
      Function<Path, FolderCheck> checkFolder,
      Consumer<JComponent> focuser) {
    this(recents, actions, new FolderChecks(checkFolder), null, focuser);
  }

  private static void focus(JComponent target) {
    target.requestFocusInWindow();
  }

  private WelcomePanel(
      List<RecentSite> history,
      ActionContext actions,
      FolderChecks checks,
      Path sampleSite,
      Consumer<JComponent> focuser) {
    super(new BorderLayout());
    this.focuser = focuser;
    this.recents = new RecentSiteList(actions, checks, focuser);
    awaitingRecents = history == null;
    reserveRecents = awaitingRecents;
    returning = awaitingRecents || !history.isEmpty();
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
    preview = new SamplePreview("A top-down sketch of the recorded sample site.");
    stopSampleRead = sampleSite == null ? () -> {} : readSample(sampleSite);
    routes = new StartRoutes(actions, this::lineWidth, preview);
    engineNote = new EngineNote(actions, this::lineWidth);
    engineSlot.setOpaque(false);

    add(brandPanel(), BorderLayout.WEST);
    var content = new StudioPanel(new BorderLayout());
    StudioTheme.bg(content, "surface-panel");
    int inset = PaneContent.inset();
    content.setBorder(
        Ui.pad(SPACE_24 - inset, SPACE_32 - inset, SPACE_32 - inset, SPACE_32 - inset));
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
    feedback.setVisible(false);
    if (!awaitingRecents && history.size() >= FILTER_THRESHOLD) addFilter();

    compose();
    if (awaitingRecents) waitForRecents();
    else if (returning) recents.show(history);
  }

  /// The width a route has for its line, which is the window less the brand column and margins.
  private int lineWidth() {
    return getWidth() - BRAND_WIDTH - 2 * SPACE_32;
  }

  /// Reads the sample's design on a worker so a slow disk never holds up the window. The sketch is
  /// a hint, so a failed read leaves the plain box.
  private Runnable readSample(Path site) {
    var read =
        new BackgroundRead<>(
            BackgroundRead.readers(), SAMPLE_READ_LIMIT, () -> SamplePlan.read(site));
    read.result().thenAcceptAsync(preview::show, SwingUtilities::invokeLater);
    return read::cancel;
  }

  /// Lays the stack out for what the window shows now. Recent sites lead when there are any, and
  /// the routes and the engine note follow in a fixed order so a change above never moves them
  /// beyond the height of what changed.
  private void compose() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    stack.removeAll();
    headingText.setText(returning ? "Recent sites" : "Open or start a site");
    append(heading);
    append(Box.createVerticalStrut(SPACE_16));
    if (returning) {
      append(recents.view());
      append(Box.createVerticalStrut(SPACE_8));
      append(recentHelp);
      append(Box.createVerticalStrut(SPACE_16));
    }
    routes.arrange(returning);
    append(routes);
    append(Box.createVerticalStrut(SPACE_16));
    append(engineSlot);
    append(feedback);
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
    recentsIndicator = new Timer(300, event -> recents.notice("Loading recent sites…"));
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
    recents.notice(HISTORY_UNREADABLE);
    recents.releaseReady();
    revalidate();
  }

  /// Shows the current history without replacing the Welcome window or rechecking unchanged sites.
  public void updateRecents(List<RecentSite> sites) {
    if (!awaitingRecents && recents.shows(sites)) return;
    if (awaitingRecents) {
      awaitingRecents = false;
      reserveRecents = false;
      recentsIndicator.stop();
      recentsDeadline.stop();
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

  /// Keeps the routes and the engine note in step with the window's action availability.
  public void refreshActions(boolean missingEngine) {
    var previousFocus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    engineMissing = missingEngine;
    engineSlot.removeAll();
    if (missingEngine) engineSlot.add(engineNote, BorderLayout.CENTER);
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

  public RecentChoice selectedRecent() {
    return recents.selected();
  }

  public void showFeedback(String text) {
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

  @Override
  public void doLayout() {
    stack.invalidate();
    if (returning) sizeRecents();
    super.doLayout();
  }

  /// The list takes the height the rest of the stack leaves, and no more than its rows need. The
  /// engine note's height is held back even while it is hidden, so the routes do not move when an
  /// engine is found or lost.
  private void sizeRecents() {
    int remainder = getHeight() - SPACE_24 - SPACE_32;
    for (var child : stack.getComponents()) {
      if (child != recents.view() && child.isVisible())
        remainder -= child.getPreferredSize().height;
    }
    if (!engineMissing) remainder -= engineNote.getPreferredSize().height;
    int row = RecentColumns.ROW_HEIGHT;
    int height =
        reserveRecents
            ? Math.max(row, remainder)
            : Math.min(recents.contentHeight(), Math.max(row, remainder));
    recents.view().setPreferredSize(new Dimension(1, height));
  }

  @Override
  public void removeNotify() {
    recents.stop();
    stopSampleRead.run();
    if (recentsIndicator != null) recentsIndicator.stop();
    if (recentsDeadline != null) recentsDeadline.stop();
    super.removeNotify();
  }
}
