package org.assemblyengine.studio.workspace.plan;

import java.awt.BorderLayout;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.DefaultListModel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.jspecify.annotations.Nullable;

/// What this site has applied to a world or rolled back from one, newest first. A plan that was
/// never applied changed nothing, so it is not listed here. Comparing plans has its own command.
///
/// Opening a row belongs to the Plan pane. Refreshing the catalog never opens anything.
public final class AppliedChanges extends StudioPanel {
  private static final String OPEN = "open-applied-change";
  static final String ROLLED_BACK = "Rolled back";

  /// What the sentence of a rolled back plan ends with while Apply would open for it: the same plan
  /// comes back when it is created again from the same design and world snapshot, so "Rolled back"
  /// alone would read as a plan that was finished with.
  static final String APPLY_AGAIN = "It can be applied again.";

  record Row(String id, String what, String date, boolean rollback) {}

  private final DefaultListModel<Row> model = new DefaultListModel<>();
  private final JList<Row> list =
      new JList<>(model) {
        @Override
        public boolean getScrollableTracksViewportWidth() {
          // A long server name is cut rather than scrolled to.
          return true;
        }
      };
  private Consumer<String> chosen = id -> {};
  private SiteArtifacts.@Nullable Snapshot shown;
  private Map<String, ArtifactDate> shownDates = Map.of();

  AppliedChanges() {
    super(new BorderLayout());
    setOpaque(false);
    list.setName("appliedChanges");
    list.getAccessibleContext().setAccessibleName("Applied changes, newest first");
    StudioTheme.bg(list, "surface-panel");
    ListRows.install(list, AppliedChanges::cell);
    // Each row has a second line, so the renderer sets the height.
    list.setFixedCellHeight(-1);
    installOpening();
    var scroll =
        new JScrollPane(
            list, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setBorder(null);
    StudioTheme.bg(scroll.getViewport(), "surface-panel");
    add(scroll);
  }

  private static ListRows.Cell cell(Row row) {
    var icon = Icons.get(row.rollback() ? "rollback" : "apply");
    return new ListRows.Cell(row.what(), null, icon, false, row.id(), row.date());
  }

  /// What the run did to the world, as far as its record says.
  static String what(SiteArtifacts.Receipt change) {
    boolean rollback = rollback(change.kind());
    var server = change.server() == null ? "" : change.server();
    String to = server.isBlank() ? "" : (rollback ? " on " : " to ") + server;
    return switch (Objects.requireNonNullElse(change.state(), "")) {
      case "done" -> (rollback ? ROLLED_BACK : "Applied") + to;
      case "rolled_back" -> "Applied" + to + ", then rolled back";
      case "failed" -> (rollback ? "Rollback" : "Apply") + to + " failed";
      // The run may have written some of its cells before Studio or the engine stopped.
      default -> (rollback ? "Rollback" : "Apply") + to + " may not have finished";
    };
  }

  static boolean rollback(@Nullable String kind) {
    return "rollback".equals(kind);
  }

  /// What a record of a kind is called on show.
  static String title(@Nullable String kind) {
    return rollback(kind) ? "Rollback" : "Applied change";
  }

  /// Says when a plan was rolled back, as a sentence.
  ///
  /// @param applicable whether the plan can be applied again now: it is not out of date and Apply
  ///   would open for it
  static String rolledBack(
      SiteArtifacts.Receipt rollback, Map<String, ArtifactDate> dates, boolean applicable) {
    var when = ArtifactDate.label(dates, rollback.id(), rollback.modified());
    return ROLLED_BACK
        + ", "
        + Character.toLowerCase(when.charAt(0))
        + when.substring(1)
        + "."
        + (applicable ? " " + APPLY_AGAIN : "");
  }

  void onChosen(Consumer<String> listener) {
    chosen = Objects.requireNonNull(listener);
  }

  void show(
      SiteArtifacts.Snapshot catalog, Map<String, ArtifactDate> dates, @Nullable String selected) {
    if (catalog.equals(shown) && dates.equals(shownDates)) return;
    shown = catalog;
    shownDates = dates;
    model.clear();
    catalog.receipts().stream()
        .sorted(
            Comparator.comparing((SiteArtifacts.Receipt change) -> time(dates, change)).reversed())
        .forEach(change ->
            model.addElement(
                new Row(
                    change.id(),
                    what(change),
                    ArtifactDate.label(dates, change.id(), change.modified()),
                    rollback(change.kind()))));
    highlight(selected);
  }

  private static Instant time(Map<String, ArtifactDate> dates, SiteArtifacts.Receipt change) {
    var known = dates.get(change.id());
    var time = known == null ? change.modified() : known.time();
    return time == null ? Instant.EPOCH : time;
  }

  /// Selects the row of `id`, or none, without opening it.
  void highlight(@Nullable String id) {
    for (int i = 0; i < model.size(); i++)
      if (model.get(i).id().equals(id)) {
        list.setSelectedIndex(i);
        list.ensureIndexIsVisible(i);
        return;
      }
    list.clearSelection();
  }

  /// Puts the keyboard in the list, on the newest change when none is selected.
  void focusList() {
    if (list.getSelectedIndex() < 0 && !model.isEmpty()) list.setSelectedIndex(0);
    list.requestFocusInWindow();
  }

  /// Selecting only marks a row, so the arrow keys can browse. A click or Return opens it.
  private void installOpening() {
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            int index = list.locationToIndex(event.getPoint());
            if (SwingUtilities.isLeftMouseButton(event)
                && index >= 0
                && list.getCellBounds(index, index).contains(event.getPoint())) open();
          }
        });
    list.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), OPEN);
    list.getActionMap()
        .put(
            OPEN,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                open();
              }
            });
  }

  private void open() {
    var row = list.getSelectedValue();
    if (row != null) chosen.accept(row.id());
  }
}
