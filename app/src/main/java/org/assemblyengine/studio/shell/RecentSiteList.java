package org.assemblyengine.studio.shell;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.Scrollable;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The returning builder's list: recent sites with the state of their folders.
///
/// The list owns what it shows (the choices, the filter, the missing group), the folder checks that
/// keep it current, and the keyboard focus inside it. A check that finishes rebuilds only what
/// changed, and focus goes back to the control it was on. A site is the same site while its folder
/// is the same, so a new history that still lists it keeps its row and its answer.
final class RecentSiteList implements RecentRow.Owner {
  private static final String TOGGLE_MISSING = "file.toggle-missing-sites";
  private static final String REMOVE_MISSING = "file.remove-missing-sites";
  private static final String NO_OPEN_DATE = "Not recorded";
  private static final String TOGGLE = "toggleMissingSites";
  private static final String CLEAR_FILTER = "clearRecentFilter";
  private static final int COLLAPSE_MISSING = 2;
  private static final int SPACE_4 = StudioTheme.px("space-4");
  private static final int SPACE_8 = StudioTheme.px("space-8");

  private final ActionContext actions;
  private final FolderChecks checks;
  private final Consumer<JComponent> focuser;
  private final Content content = new Content();
  private final JScrollPane scroll = new JScrollPane(content);
  private final JTextField filter = new JTextField();
  private final Map<RecentChoice, RecentRow> rows = new LinkedHashMap<>();
  private List<RecentSite> sites = List.of();
  private List<RecentChoice> choices = List.of();
  private List<RecentChoice> shownMissing = List.of();
  private boolean missingExpanded;
  private @Nullable JButton missingToggle;
  private @Nullable JButton clearFilter;
  private @Nullable RecentChoice selected;
  private int initialRemaining;
  private CompletableFuture<Void> ready = CompletableFuture.completedFuture(null);

  boolean worlds() {
    return checks.worlds;
  }

  /// @param focuser moves keyboard focus to a component, which the window does for real and a test
  ///   records
  RecentSiteList(ActionContext actions, FolderChecks checks, Consumer<JComponent> focuser) {
    this.actions = actions;
    this.checks = checks;
    this.focuser = focuser;
    scroll.setName("recentSitesScroll");
    scroll
        .getAccessibleContext()
        .setAccessibleName(worlds() ? "Recent folders list" : "Recent sites list");
    scroll.setBorder(null);
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    filter.putClientProperty("JTextField.placeholderText", "Name or path");
    filter.setName("recentSiteFilter");
    filter
        .getAccessibleContext()
        .setAccessibleName(
            worlds()
                ? "Filter recent folders by name or path"
                : "Filter recent sites by name or path");
    var size =
        new Dimension(
            StudioTheme.px("dock-navigation-min-width"), StudioTheme.px("control-height-compact"));
    filter.setPreferredSize(size);
    filter.setMaximumSize(size);
    filter.addActionListener(event -> {
      if (selected != null) runDefault(selected);
    });
    filter
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                rebuild(true);
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                rebuild(true);
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                rebuild(true);
              }
            });
  }

  JScrollPane view() {
    return scroll;
  }

  JTextField filter() {
    return filter;
  }

  /// The height the rows need, which the window caps by the room it has.
  int contentHeight() {
    return content.getPreferredSize().height;
  }

  @Nullable RecentChoice selected() {
    return selected;
  }

  boolean shows(List<RecentSite> history) {
    return sites.equals(history);
  }

  /// The row or group control that should hold focus when the window opens, or null with no rows.
  @Nullable JComponent initialFocus() {
    var first = firstRow();
    if (first != null) return first.component();
    return missingToggle;
  }

  /// Replaces the history. Folders that stay listed keep their rows and answers; new ones are
  /// checked; removed ones stop being checked.
  void show(List<RecentSite> history) {
    sites = List.copyOf(history);
    var previous = new HashMap<Path, RecentChoice>();
    for (var choice : choices) previous.put(choice.site().path(), choice);
    var next = new ArrayList<RecentChoice>(history.size());
    initialRemaining = 0;
    for (var site : history) {
      var choice = reconcile(previous.remove(site.path()), site);
      if (choice.awaitingFirstCheck()) initialRemaining++;
      next.add(choice);
    }
    for (var removed : previous.values()) checks.stop(removed);
    choices = next;
    if (initialRemaining > 0 && ready.isDone()) ready = new CompletableFuture<>();
    rebuild(false);
    if (initialRemaining == 0 && !choices.isEmpty()) ready.complete(null);
    for (var choice : choices)
      if (choice.awaitingFirstCheck() && !checks.running(choice)) begin(choice);
  }

  /// Forgets every site, as when the history is empty.
  void clear() {
    show(List.of());
    content.removeAll();
    rows.clear();
    selected = null;
    shownMissing = List.of();
    missingToggle = null;
    clearFilter = null;
    missingExpanded = false;
    filter.setText("");
    ready.complete(null);
  }

  /// Replaces the list with one line, while the history loads or when it could not be read.
  void notice(String text) {
    content.removeAll();
    var message = Ui.small(text, "text-secondary");
    message.setAlignmentX(Component.LEFT_ALIGNMENT);
    content.add(message);
    content.revalidate();
    content.repaint();
  }

  /// A signal that every site named at the start has been checked once.
  CompletionStage<Void> ready() {
    return ready.minimalCompletionStage();
  }

  /// Holds [#ready] open until the history arrives.
  void awaitHistory() {
    ready = new CompletableFuture<>();
  }

  void releaseReady() {
    ready.complete(null);
  }

  void stop() {
    checks.stopAll();
    ready.complete(null);
  }

  /// Rechecks just the selected folder, leaving every other row usable.
  void retrySelected() {
    if (selected != null && selected.unreachable()) recheck(selected);
  }

  /// A returning drive can make the saved path usable again without changing it.
  void recheckUnreachable() {
    choices.stream().filter(RecentChoice::unreachable).forEach(this::recheck);
  }

  /// The folder may have become unavailable while Studio still had its workspace open.
  void recheckClosed(Path site) {
    for (var choice : choices) {
      if (choice.site().path().equals(site)) {
        if (!checks.running(choice)) begin(choice);
        return;
      }
    }
  }

  boolean hasMissingGroup() {
    return shownMissing.size() >= COLLAPSE_MISSING;
  }

  void toggleMissing() {
    missingExpanded = !missingExpanded;
    rebuild(false);
    if (missingToggle != null) focuser.accept(missingToggle);
  }

  /// The missing sites shown by the current filter.
  List<Path> missingSites() {
    return shownMissing.stream().map(choice -> choice.site().path()).toList();
  }

  @Override
  public void select(RecentChoice choice) {
    selected = choice;
  }

  @Override
  public void run(RecentChoice choice, String actionId) {
    selected = choice;
    MenuBars.dispatch(actions, actionId);
  }

  private void runDefault(RecentChoice choice) {
    var id = RecentRow.actionFor(choice);
    if (id != null) run(choice, id);
  }

  private RecentChoice reconcile(@Nullable RecentChoice existing, RecentSite site) {
    if (existing == null) return new RecentChoice(site);
    if (!existing.site().equals(site)) {
      // An in-flight check belongs to the folder, even if its history metadata changes.
      existing.replaceSite(site);
      if (!existing.available() && !checks.running(existing)) begin(existing);
    }
    return existing;
  }

  /// Checks again and shows it, so the person sees that the earlier answer is being replaced.
  private void recheck(RecentChoice choice) {
    choice.startChecking();
    var row = rows.get(choice);
    if (row != null) row.refresh();
    begin(choice);
  }

  private void begin(RecentChoice choice) {
    checks.begin(choice, this::answered);
  }

  private void answered(RecentChoice choice, RecentChoice.State found) {
    boolean first = choice.awaitingFirstCheck();
    var before = choice.finishCheck(found);
    if (before != found) {
      boolean regroup = found == RecentChoice.State.MISSING || before == RecentChoice.State.MISSING;
      var row = rows.get(choice);
      if (regroup || row == null) rebuild(false);
      else row.refresh();
    }
    if (first && --initialRemaining == 0) ready.complete(null);
  }

  private @Nullable RecentRow firstRow() {
    return rows.values().stream().filter(row -> !row.grouped()).findFirst().orElse(null);
  }

  private record FocusMemory(@Nullable RecentChoice choice, String control) {}

  private @Nullable FocusMemory rememberFocus() {
    for (var row : rows.values()) {
      var control = row.focusedControl();
      if (control != null) return new FocusMemory(row.choice(), control);
    }
    var holder = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (holder != null && holder == missingToggle) return new FocusMemory(null, TOGGLE);
    if (holder != null && holder == clearFilter) return new FocusMemory(null, CLEAR_FILTER);
    return null;
  }

  private void restoreFocus(@Nullable FocusMemory memory) {
    if (memory == null) return;
    var row = memory.choice() == null ? null : rows.get(memory.choice());
    if (row != null) {
      row.restoreFocus(memory.control());
      return;
    }
    if (CLEAR_FILTER.equals(memory.control()) && clearFilter != null) {
      focuser.accept(clearFilter);
      return;
    }
    if (TOGGLE.equals(memory.control()) && missingToggle != null) {
      focuser.accept(missingToggle);
      return;
    }
    // The row left the list (it joined the missing group or was removed), so focus stays in the
    // list.
    var fallback = initialFocus();
    if (fallback != null) focuser.accept(fallback);
  }

  /// Draws the rows for the current choices and filter. Keyboard focus returns to the control it
  /// was on, and scroll position stays unless the filter changed what is listed.
  private void rebuild(boolean toTop) {
    if (choices.isEmpty()) return;
    var memory = rememberFocus();
    var viewPosition = scroll.getViewport().getViewPosition();
    var query = filter.getText().strip().toLowerCase(Locale.ROOT);
    rows.clear();
    content.removeAll();
    selected = null;
    missingToggle = null;
    clearFilter = null;
    var shown = new ArrayList<RecentChoice>();
    for (var choice : choices) if (matches(choice, query)) shown.add(choice);
    shownMissing = shown.stream().filter(RecentChoice::missing).toList();
    if (shown.isEmpty()) {
      addNoMatch();
    } else {
      addRows(shown);
    }
    content.revalidate();
    content.repaint();
    scroll.getViewport().setViewPosition(toTop ? new Point() : viewPosition);
    restoreFocus(memory);
  }

  private static boolean matches(RecentChoice choice, String query) {
    if (query.isEmpty()) return true;
    var path = choice.site().path();
    return path.toString().toLowerCase(Locale.ROOT).contains(query)
        || RecentColumns.shortPath(path).toLowerCase(Locale.ROOT).contains(query);
  }

  private void addNoMatch() {
    clearFilter = Buttons.secondary("Clear filter", Buttons.Height.COMPACT);
    clearFilter.setName(CLEAR_FILTER);
    clearFilter.addActionListener(event -> {
      filter.setText("");
      focuser.accept(filter);
    });
    var label = Ui.small("", "text-secondary");
    label.setVisible(false);
    content.add(
        new EmptyState(
            "search",
            Ui.heading(worlds() ? "No folders match this filter." : "No sites match this filter."),
            label,
            clearFilter));
  }

  private void addRows(List<RecentChoice> shown) {
    var widths = widths();
    var header = RecentColumns.columns();
    var lastOpened = Ui.small("Last opened", "text-secondary");
    lastOpened.setPreferredSize(new Dimension(widths.date(), lastOpened.getPreferredSize().height));
    RecentColumns.layout(
        header,
        RecentColumns.iconSpace(),
        Ui.small(worlds() ? "Folder" : "Site", "text-secondary"),
        RecentColumns.space(widths.status()),
        lastOpened,
        RecentColumns.space(widths.action()));
    content.add(header);
    var names = RecentNames.of(shown.stream().map(choice -> choice.site().path()).toList());
    boolean group = hasMissingGroup();
    for (var choice : shown) {
      if (group && choice.missing()) continue;
      addRow(choice, Objects.requireNonNull(names.get(choice.site().path())), widths, false);
    }
    if (!group) return;
    content.add(Box.createVerticalStrut(SPACE_4));
    content.add(missingRow(shownMissing.size()));
    if (!missingExpanded) return;
    var grouped = new RecentColumns.Widths(0, 0, widths.action());
    for (var choice : shownMissing)
      addRow(choice, Objects.requireNonNull(names.get(choice.site().path())), grouped, true);
  }

  private void addRow(
      RecentChoice choice, String name, RecentColumns.Widths widths, boolean grouped) {
    var row = new RecentRow(choice, name, widths, grouped, this, focuser, worlds());
    rows.put(choice, row);
    if (selected == null && !grouped) selected = choice;
    content.add(Box.createVerticalStrut(SPACE_4));
    content.add(row.component());
  }

  /// Cells wide enough for any state a row may show, so a row never changes width when its check
  /// finishes.
  private static RecentColumns.Widths widths() {
    int action =
        Buttons.link("Locate…", Buttons.Height.COMPACT).getPreferredSize().width
            + Buttons.primary("Retry", Buttons.Height.COMPACT).getPreferredSize().width
            + SPACE_8;
    int status =
        Stream.of(
                new Chip("Can’t reach this folder", Chip.Kind.WARN),
                new Chip("Checking site folder…", Chip.Kind.INFO),
                new Chip(RecentRow.NEWER_BADGE, Chip.Kind.WARN))
            .mapToInt(chip -> chip.getPreferredSize().width)
            .max()
            .orElse(0);
    int date =
        Math.max(
            Ui.small("Last opened", "text-secondary").getPreferredSize().width,
            Ui.small(NO_OPEN_DATE, "text-secondary").getPreferredSize().width);
    return new RecentColumns.Widths(status, date, action);
  }

  private JPanel missingRow(int count) {
    var row = RecentColumns.columns();
    row.setName(RecentColumns.GROUP);
    var icon = new JLabel(Icons.get("warning", StudioTheme.px("icon-md"), "warning-text"));
    var title = Ui.title(count + (worlds() ? " folders not found" : " sites not found"));
    var detail =
        Ui.small(
            worlds()
                ? "Studio found no world, assembly or site there."
                : "Studio found no site.ae in their folders.",
            "text-secondary");
    var names = Ui.column(StudioTheme.px("space-2"), title, detail);
    missingToggle =
        WelcomeCommands.bind(
            actions,
            Buttons.quiet(
                missingExpanded
                    ? (worlds() ? "Hide folders" : "Hide sites")
                    : (worlds() ? "Show folders" : "Show sites"),
                Buttons.Height.COMPACT),
            TOGGLE_MISSING,
            TOGGLE);
    missingToggle.setIcon(
        Icons.get(
            missingExpanded ? "chevron-down" : "chevron-right",
            StudioTheme.px("icon-sm"),
            "text-secondary"));
    missingToggle
        .getAccessibleContext()
        .setAccessibleName(
            missingExpanded
                ? (worlds() ? "Hide missing folders" : "Hide missing sites")
                : (worlds() ? "Show missing folders" : "Show missing sites"));
    JComponent controls = missingToggle;
    if (missingExpanded) {
      var remove =
          WelcomeCommands.bind(
              actions,
              Buttons.secondary("Remove all", Buttons.Height.COMPACT),
              REMOVE_MISSING,
              "removeMissingSites");
      if (remove.isEnabled()) {
        var hint =
            "Remove all "
                + count
                + (worlds() ? " folders" : " sites")
                + " shown here from recents. Their folders stay unchanged.";
        remove.setToolTipText(hint);
        remove.getAccessibleContext().setAccessibleDescription(hint);
      }
      controls = Ui.row(SPACE_8, missingToggle, remove);
    }
    row.getAccessibleContext().setAccessibleName(title.getText());
    RecentColumns.layout(
        row, icon, names, RecentColumns.space(0), RecentColumns.space(0), controls);
    return row;
  }

  private static final class Content extends StudioPanel implements Scrollable {
    Content() {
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
      return RecentColumns.ROW_HEIGHT + SPACE_4;
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
      return Math.max(RecentColumns.ROW_HEIGHT, visible.height - RecentColumns.ROW_HEIGHT);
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
}
