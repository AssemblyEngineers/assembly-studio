package org.assemblyengine.studio.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// The popup for finding one thing by typing: the command palette and Go to file are both this.
///
/// It has no title bar. A search field sits over a list of ranked matches, at most [#MAX_ROWS] rows
/// tall, in the [ListRows] look, with secondary text on the right. Up and Down move the selection
/// while focus stays in the field, Enter chooses, a click chooses, and Escape or a click elsewhere
/// closes it.
///
/// Matches are ranked with [#rank]: what the builder chose recently first, then by how well the
/// text matches, then in the order the source lists them.
///
/// @param <T> what the rows stand for
public final class QuickPicker<T> extends StudioPanel {
  /// The most rows the list shows before it scrolls.
  public static final int MAX_ROWS = 10;

  /// Whether a choice dismisses the picker and where focus should return.
  public enum Choice {
    /// Leaves the picker open.
    KEEP_OPEN,
    /// Closes the picker with the same focus restoration as Escape.
    CLOSE,
    /// Closes the picker and gives the anchor priority when returning focus.
    CLOSE_TO_ANCHOR
  }

  /// The keys of what was chosen lately, newest first.
  public static final class Recents {
    private final int limit;
    private final LinkedList<String> keys = new LinkedList<>();

    public Recents(int limit) {
      this.limit = limit;
    }

    /// Records a choice as the newest.
    public synchronized void touch(String key) {
      keys.remove(key);
      keys.addFirst(key);
      while (keys.size() > limit) {
        keys.removeLast();
      }
    }

    /// The keys, newest first.
    public synchronized List<String> keys() {
      return List.copyOf(keys);
    }
  }

  private final Supplier<List<T>> candidates;
  private final Function<T, String> text;
  private final Function<T, String> alias;
  private final Function<T, String> key;
  private final Recents recents;
  private final Function<T, Choice> choose;
  private final Function<T, ListRows.Cell> cells;
  private int displayLimit = Integer.MAX_VALUE;
  private boolean matchesCapped;
  private boolean recentGroups;
  private Predicate<T> unavailable = item -> false;
  private int recentCount;
  private int unavailableStart;
  private String lastQuery;
  private final JPanel footer = new StudioPanel(new BorderLayout());
  private final JLabel selectionNote = Ui.small(" ", "text-secondary");
  private final JLabel moveHint = Ui.small("↑ ↓  Move", "text-secondary");
  private final JLabel chooseHint = Ui.small("↵  Choose", "text-secondary");
  private final JTextField search = new JTextField();
  private final DefaultListModel<T> model = new DefaultListModel<>();
  private final JList<T> list =
      new JList<>(model) {
        @Override
        public boolean getScrollableTracksViewportWidth() {
          return true;
        }
      };
  private final JScrollPane scroll = new JScrollPane(list);
  private final javax.swing.JLabel message = Ui.small("", "text-muted");
  private final JButton clear = Buttons.secondary("Clear search", Buttons.Height.COMPACT);
  private final JPanel emptyActions =
      new StudioPanel(
          new java.awt.FlowLayout(java.awt.FlowLayout.LEADING, StudioTheme.px("space-8"), 0));
  private final JPanel emptyArea = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-8")));
  private final List<EmptyAction> emptyActionRows = new ArrayList<>();
  private final java.util.function.Function<Boolean, String> emptyMessage;
  private Supplier<Runnable> start = () -> () -> {};
  private Runnable stop = () -> {};
  private @Nullable Popup popup;
  private @Nullable JDialog returnToAnchorFrom;

  /// @param name the prefix of the names of the field (`Search`), the list (`List`) and the message
  ///   (`Message`)
  /// @param placeholder the text in the empty field
  /// @param candidates everything that can be chosen, asked again on every [#refresh]
  /// @param text the text of a row and what a query is matched against
  /// @param alias more text a query can match, such as an action id, or an empty string
  /// @param key a stable key of a row, for the recents
  /// @param cells how a row looks
  /// @param recents what was chosen lately
  /// @param emptyMessage what to say when nothing matches; told whether the query is blank, which
  ///   means there is nothing at all to pick from
  /// @param choose called with the chosen row; it returns whether the picker should close
  public QuickPicker(
      String name,
      String placeholder,
      Supplier<List<T>> candidates,
      Function<T, String> text,
      Function<T, String> alias,
      Function<T, String> key,
      Function<T, ListRows.Cell> cells,
      Recents recents,
      java.util.function.Function<Boolean, String> emptyMessage,
      Predicate<T> choose) {
    this(
        item -> choose.test(item) ? Choice.CLOSE : Choice.KEEP_OPEN,
        name,
        placeholder,
        candidates,
        text,
        alias,
        key,
        cells,
        recents,
        emptyMessage);
  }

  /// Creates a picker whose choice handler can give the anchor priority when closing.
  public QuickPicker(
      Function<T, Choice> choose,
      String name,
      String placeholder,
      Supplier<List<T>> candidates,
      Function<T, String> text,
      Function<T, String> alias,
      Function<T, String> key,
      Function<T, ListRows.Cell> cells,
      Recents recents,
      Function<Boolean, String> emptyMessage) {
    super(new BorderLayout(0, StudioTheme.px("space-8")));
    this.candidates = candidates;
    this.text = text;
    this.alias = alias;
    this.key = key;
    this.recents = recents;
    this.choose = choose;
    this.cells = cells;
    this.emptyMessage = emptyMessage;
    int pad = StudioTheme.px("space-8");
    setBorder(Ui.pad(pad, pad, pad, pad));
    setOpaque(false);
    installSearchResults(name, placeholder);
    installFooter(name, pad);
    installInputHandlers();
    refresh();
  }

  private void installSearchResults(String name, String placeholder) {
    search.setName(name + "Search");
    search.putClientProperty("JTextField.placeholderText", placeholder);
    search.putClientProperty("JTextField.leadingIcon", Icons.get("search"));
    search.getAccessibleContext().setAccessibleName(placeholder);
    list.setName(name + "List");
    ListRows.install(list, cells, search::hasFocus);
    list.setFocusable(false);
    list.addListSelectionListener(event -> updateSelection());
    search.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            list.repaint();
          }

          @Override
          public void focusLost(FocusEvent event) {
            list.repaint();
          }
        });
    scroll.setBorder(null);
    scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.getAccessibleContext().setAccessibleName("Search results");
  }

  private void installFooter(String name, int pad) {
    message.setName(name + "Message");
    message.setBorder(Ui.pad(0, pad, 0, pad));
    emptyActions.setOpaque(false);
    clear.setName(name + "ClearSearch");
    clear.addActionListener(event -> {
      search.setText("");
      search.requestFocusInWindow();
    });
    emptyActions.add(clear);
    emptyArea.setOpaque(false);
    emptyArea.add(message, BorderLayout.NORTH);
    emptyArea.add(emptyActions, BorderLayout.CENTER);
    emptyArea.setVisible(false);

    add(search, BorderLayout.NORTH);
    add(scroll, BorderLayout.CENTER);
    footer.setOpaque(false);
    footer.add(emptyArea, BorderLayout.NORTH);
    selectionNote.setName(name + "SelectionDetail");
    selectionNote.setBorder(Ui.pad(0, StudioTheme.px("space-6"), 0, StudioTheme.px("space-6")));
    selectionNote.setVisible(false);
    footer.add(selectionNote, BorderLayout.CENTER);
    footer.add(navigation(), BorderLayout.SOUTH);
    add(footer, BorderLayout.SOUTH);
  }

  private void installInputHandlers() {
    search
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                refresh();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                refresh();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                refresh();
              }
            });
    bind(search, "ENTER", "choose", this::chooseSelected);
    bind(search, "UP", "previous", () -> move(-1));
    bind(search, "DOWN", "next", () -> move(1));
    bind(
        this,
        WHEN_ANCESTOR_OF_FOCUSED_COMPONENT,
        "ESCAPE",
        "close",
        () -> closePopup(popup, Choice.CLOSE));
    bind(search, "PAGE_UP", "pageUp", () -> move(-MAX_ROWS));
    bind(search, "PAGE_DOWN", "pageDown", () -> move(MAX_ROWS));
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseReleased(MouseEvent event) {
            int index = list.locationToIndex(event.getPoint());
            if (index >= 0 && list.getCellBounds(index, index).contains(event.getPoint())) {
              list.setSelectedIndex(index);
              chooseSelected();
            }
          }
        });
  }

  private JPanel navigation() {
    var row = new StudioPanel(new BorderLayout());
    row.setOpaque(false);
    row.setBorder(
        Ui.pad(StudioTheme.px("space-4"), StudioTheme.px("space-6"), 0, StudioTheme.px("space-6")));
    var keys = new StudioPanel(new BorderLayout(StudioTheme.px("space-12"), 0));
    keys.setOpaque(false);
    keys.add(moveHint, BorderLayout.WEST);
    keys.add(chooseHint, BorderLayout.EAST);
    row.add(keys, BorderLayout.WEST);
    row.add(Ui.small("Esc  Close", "text-secondary"), BorderLayout.EAST);
    return row;
  }

  /// Limits displayed matches, without limiting which candidates are searched.
  public void displayLimit(int limit) {
    displayLimit = limit;
    refresh();
  }

  private void updateSelection() {
    var selected = list.getSelectedValue();
    var cell = selected == null ? null : cells.apply(selected);
    var tip = cell == null ? null : cell.tooltip();
    search.setToolTipText(tip);
    search.getAccessibleContext().setAccessibleDescription(tip);
    if (matchesCapped) {
      selectionNote.setText("Showing " + displayLimit + " matches. Type to narrow your search.");
    }
    selectionNote.setVisible(matchesCapped);
    moveHint.setVisible(model.size() > 1);
    chooseHint.setVisible(cell != null && !cell.dimmed());
  }

  /// Lists the rows that cannot be used at the moment after every row that can, whatever the match
  /// quality, so a builder meets the choices that work before the near names that do not.
  public void unavailableLast(Predicate<T> unavailable) {
    this.unavailable = unavailable;
    list.clearSelection();
    refresh();
  }

  public void groupRecentMatches() {
    recentGroups = true;
    var renderer = list.getCellRenderer();
    var group = new StudioPanel(new BorderLayout());
    group.setOpaque(false);
    var heading = Ui.small("", "text-secondary");
    heading.setBorder(Ui.pad(0, StudioTheme.px("space-6"), 0, 0));
    group.add(heading, BorderLayout.NORTH);
    list.setFixedCellHeight(-1);
    list.setCellRenderer((owner, item, index, selected, focus) -> {
      var row = renderer.getListCellRendererComponent(owner, item, index, selected, focus);
      if (index == unavailableStart) heading.setText("Unavailable actions");
      else if (recentCount > 0 && index == 0) heading.setText("Recent matches");
      else if (recentCount > 0 && index == recentCount) heading.setText("Other matches");
      else return row;
      group.add(row, BorderLayout.CENTER);
      group.setToolTipText(((JComponent) row).getToolTipText());
      group
          .getAccessibleContext()
          .setAccessibleName(row.getAccessibleContext().getAccessibleName());
      group
          .getAccessibleContext()
          .setAccessibleDescription(row.getAccessibleContext().getAccessibleDescription());
      // CellRendererPane can paint without validating the nested header and row.
      group.setSize(Math.max(1, owner.getWidth()), group.getPreferredSize().height);
      group.doLayout();
      return group;
    });
    refresh();
  }

  /// Runs `start` whenever the picker is put on screen and the runnable it returns when the picker
  /// leaves it, for a source that changes while the picker is open and calls [#refresh].
  public void whileShowing(Supplier<Runnable> start) {
    this.start = start;
  }

  @Override
  public void addNotify() {
    super.addNotify();
    stop.run();
    stop = start.get();
    refresh();
  }

  @Override
  public void removeNotify() {
    // Disposal through the dialog, focus loss, and reparenting all end this attachment.
    popup = null;
    stop.run();
    stop = () -> {};
    super.removeNotify();
  }

  /// Adds a command button under the empty message. Activating it dismisses the picker's own popup
  /// as Escape does, then runs the command. An embedded picker runs the command in place.
  ///
  /// @param shown whether to show the button, checked when added and after every refresh
  public void emptyAction(JButton button, BooleanSupplier shown, Runnable command) {
    button.addActionListener(event -> {
      closePopup(popup, Choice.CLOSE);
      command.run();
    });
    emptyActionRows.add(new EmptyAction(button, shown));
    emptyActions.add(button);
    button.setVisible(shown.getAsBoolean());
  }

  private record EmptyAction(JButton button, BooleanSupplier shown) {}

  /// Orders the matches of a query.
  ///
  /// Everything that matches stays; what does not is dropped. What the builder chose lately comes
  /// first, newest first, then rows by match quality (the whole text, its start, the start of one
  /// of its words, anywhere in it, then the alias), then the order the source gave.
  ///
  /// @param key a stable key of an item, matched against the recents
  /// @param recentKeys the keys of recent choices, newest first
  public static <T> List<T> rank(
      List<T> items,
      Function<T, String> text,
      Function<T, String> alias,
      Function<T, String> key,
      String query,
      List<String> recentKeys) {
    return rank(items, text, alias, key, query, recentKeys, item -> false);
  }

  /// As [#rank], with the rows that `unavailable` names after all the others.
  public static <T> List<T> rank(
      List<T> items,
      Function<T, String> text,
      Function<T, String> alias,
      Function<T, String> key,
      String query,
      List<String> recentKeys,
      Predicate<T> unavailable) {
    var folded = query.strip().toLowerCase(Locale.ROOT);
    record Match<T>(T item, int unavailable, int recent, int tier, int order) {}
    var matches = new ArrayList<Match<T>>();
    for (int order = 0; order < items.size(); order++) {
      var item = items.get(order);
      int tier = tier(text.apply(item), alias.apply(item), folded);
      if (tier < 0) {
        continue;
      }
      int recent = recentKeys.indexOf(key.apply(item));
      matches.add(
          new Match<>(
              item,
              unavailable.test(item) ? 1 : 0,
              recent < 0 ? Integer.MAX_VALUE : recent,
              tier,
              order));
    }
    matches.sort(
        Comparator.<Match<T>>comparingInt(Match::unavailable)
            .thenComparingInt(Match::recent)
            .thenComparingInt(Match::tier)
            .thenComparingInt(Match::order));
    return matches.stream().map(Match::item).toList();
  }

  /// How well a query matches: 0 the whole text, 1 its start, 2 the start of a word, 3 inside the
  /// text, 4 only the alias, or -1 for no match. An empty query matches everything alike.
  static int tier(String text, String alias, String folded) {
    if (folded.isEmpty()) {
      return 0;
    }
    var name = text.toLowerCase(Locale.ROOT);
    if (name.equals(folded)
        || (name.endsWith("…")
            && name.length() == folded.length() + 1
            && name.startsWith(folded))) {
      return 0;
    }
    if (name.startsWith(folded)) {
      return 1;
    }
    for (int index = name.indexOf(folded); index >= 0; index = name.indexOf(folded, index + 1)) {
      if (index == 0 || !Character.isLetterOrDigit(name.charAt(index - 1))) {
        return 2;
      }
    }
    if (name.contains(folded)) {
      return 3;
    }
    return alias.toLowerCase(Locale.ROOT).contains(folded) ? 4 : -1;
  }

  /// Ranks the candidates again for the text in the field.
  public void refresh() {
    var query = search.getText();
    var previous = !recentGroups || query.equals(lastQuery) ? list.getSelectedValue() : null;
    lastQuery = query;
    var recent = recents.keys();
    var available = candidates.get();
    var ranked = rank(available, text, alias, key, query, recent, unavailable);
    matchesCapped = ranked.size() > displayLimit;
    if (matchesCapped) ranked = ranked.subList(0, displayLimit);
    updateGroupBoundaries(ranked, recent);
    showMatches(ranked, previous);
    updateEmptyState(available, query);
    updateSelection();
    list.repaint();
    revalidate();
    if (popup != null) popup.requestFit();
  }

  private void updateGroupBoundaries(List<T> ranked, List<String> recent) {
    // Ranking places unavailable rows last. Only displayed, available rows can be recent.
    unavailableStart = ranked.size();
    for (int index = 0; index < ranked.size(); index++) {
      if (unavailable.test(ranked.get(index))) {
        unavailableStart = index;
        break;
      }
    }
    recentCount = 0;
    if (recentGroups)
      while (recentCount < unavailableStart && recent.contains(key.apply(ranked.get(recentCount))))
        recentCount++;
  }

  private void showMatches(List<T> ranked, @Nullable T previous) {
    model.clear();
    model.addAll(ranked);
    if (model.isEmpty()) {
      list.clearSelection();
    } else if (previous != null && model.contains(previous)) {
      list.setSelectedValue(previous, true);
    } else {
      list.setSelectedIndex(0);
    }
  }

  private void updateEmptyState(List<T> available, String query) {
    message.setText(emptyMessage.apply(search.getText().isBlank()));
    emptyActions.setVisible(true);
    clear.setVisible(model.isEmpty() && !available.isEmpty() && !query.isBlank());
    for (var action : emptyActionRows) {
      action.button().setVisible(action.shown().getAsBoolean());
    }
    emptyArea.setVisible(model.isEmpty());
    scroll.setVisible(!model.isEmpty());
  }

  /// Chooses the selected row, as Enter does.
  public void chooseSelected() {
    var selected = list.getSelectedValue();
    if (selected == null) {
      return;
    }
    var shown = popup;
    var choice = choose.apply(selected);
    if (choice != Choice.KEEP_OPEN) {
      recents.touch(key.apply(selected));
      closePopup(shown, choice);
    } else {
      updateSelection();
      list.repaint();
    }
  }

  private void closePopup(@Nullable Popup shown, Choice choice) {
    if (shown == null || popup != shown) return;
    var window = shown.window;
    if (choice == Choice.CLOSE_TO_ANCHOR && window.isFocused()) returnToAnchorFrom = window;
    popup = null;
    window.dispose();
  }

  /// Opens the picker as an undecorated popup over the window that holds `parent`, with the focus
  /// in its field. Escape closes it.
  public JDialog show(Component parent) {
    // The first pack attaches the content and runs its refresh before measuring it.
    var window =
        DialogScaffold.popup(
            parent,
            this,
            search.getAccessibleContext().getAccessibleName(),
            closed -> {
              if (returnToAnchorFrom != closed) return false;
              returnToAnchorFrom = null;
              return true;
            });
    var shown = new Popup(window);
    popup = shown;
    SwingUtilities.invokeLater(shown::focusSearch);
    return window;
  }

  // One attachment owns the fit. A later attachment can never inherit its queued work.
  private final class Popup {
    private final JDialog window;
    private Dimension fittedSize;
    private boolean fitPending;

    private Popup(JDialog window) {
      this.window = window;
      fittedSize = window.getPreferredSize();
    }

    private void requestFit() {
      if (fitPending || !window.isShowing()) return;
      // Let document changes settle and a choice in the same event dismiss the popup first.
      fitPending = true;
      SwingUtilities.invokeLater(this::fit);
    }

    private void fit() {
      fitPending = false;
      if (!isCurrent()) return;
      var preferred = window.getPreferredSize();
      if (preferred.equals(fittedSize)) return;
      fittedSize = preferred;
      if (!preferred.equals(window.getSize())) window.pack();
    }

    private void focusSearch() {
      if (isCurrent()) search.requestFocusInWindow();
    }

    private boolean isCurrent() {
      return popup == this && window.isShowing();
    }
  }

  /// The search field.
  public JTextField search() {
    return search;
  }

  /// The list of matches.
  public JList<T> results() {
    return list;
  }

  /// The line shown when nothing matches.
  public javax.swing.JLabel message() {
    return message;
  }

  /// The scroll pane around the list.
  public JScrollPane scroll() {
    return scroll;
  }

  /// The rows now shown, best match first.
  public List<T> rows() {
    return java.util.Collections.list(model.elements());
  }

  @Override
  public Dimension getPreferredSize() {
    int rows = Math.max(1, Math.min(model.size(), MAX_ROWS));
    var insets = getInsets();
    int height = insets.top + insets.bottom + search.getPreferredSize().height;
    int gap = StudioTheme.px("space-8");
    if (!model.isEmpty()) height += gap + rows * StudioTheme.px("row-height");
    if (!model.isEmpty() && list.getFixedCellHeight() < 0) {
      var bounds = list.getCellBounds(0, rows - 1);
      if (bounds != null) height += bounds.height - rows * StudioTheme.px("row-height");
    }
    if (footer.getPreferredSize().height > 0) height += gap + footer.getPreferredSize().height;
    return new Dimension(DialogScaffold.Width.WIDE.pixels(), height);
  }

  private void move(int direction) {
    int size = model.size();
    if (size == 0) {
      list.clearSelection();
      return;
    }
    int selected = list.getSelectedIndex();
    int next = selected < 0 ? 0 : Math.max(0, Math.min(size - 1, selected + direction));
    list.setSelectedIndex(next);
    list.ensureIndexIsVisible(next);
  }

  private static void bind(JComponent component, String key, String name, Runnable operation) {
    bind(component, WHEN_FOCUSED, key, name, operation);
  }

  private static void bind(
      JComponent component, int condition, String key, String name, Runnable operation) {
    component.getInputMap(condition).put(KeyStroke.getKeyStroke(key), name);
    component
        .getActionMap()
        .put(
            name,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                operation.run();
              }
            });
  }
}
