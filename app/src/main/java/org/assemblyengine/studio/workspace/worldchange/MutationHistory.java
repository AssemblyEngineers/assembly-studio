package org.assemblyengine.studio.workspace.worldchange;

import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.ListCellRenderer;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationRuns.Run;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.jspecify.annotations.Nullable;

/// Presents the retained runs without deriving identity from their mutable position or status.
final class MutationHistory {
  /// @param label tells the run apart in the list of them, by its number
  /// @param command what it did and where, for the heading of a result on its own
  private record Entry(
      long number, String label, String command, String dayAndTime, String fullTime) {
    static Entry of(long number, Run run) {
      var review = run.review();
      var mode =
          switch (review.mode()) {
            case APPLY -> "Apply plan";
            case ROLLBACK -> "Roll back change";
            case ROLLBACK_STAGED -> "Roll back stages";
          };
      // A frozen review accepts only contract plan and receipt IDs as its artifact.
      var id = review.artifact();
      var target = id.startsWith("r-") ? CommandDefaults.shortId(id) : id;
      var seen =
          run.running()
              ? null
              : run.evidence().map(MutationEvidence.Result::observedAt).orElse(null);
      return new Entry(
          number,
          "Run " + number + " · " + mode + " · " + target,
          mode
              + " "
              + CommandDefaults.shortId(id)
              + (review.mode() == MutationReview.Mode.APPLY ? " to " : " on ")
              + review.server().name(),
          seen == null ? "" : "Seen " + Dates.dayAndTime(seen),
          seen == null ? "" : "Result seen by Studio on " + Dates.format(seen) + ".");
    }
  }

  private final JComboBox<Run> picker = new JComboBox<>();
  private final JButton refresh = Buttons.secondary("Refresh history");
  private final Prose caption = Prose.small("", "text-secondary");
  private final Disclosure disclosure;
  private final Map<Run, Entry> entries = new IdentityHashMap<>();
  private final MutationRuns runs;
  private final Path site;
  private final Loaded loaded;
  // Runs whose completion already reloads the list, so a reload does not subscribe them twice.
  private final Set<Run> observed = Collections.newSetFromMap(new IdentityHashMap<>());
  private long sequence;
  private boolean replacing;
  private boolean evicted;
  private long generation;
  private @Nullable SwingWorker<List<Run>, Void> worker;
  private boolean closed;

  /// What a history read found, given on the event thread.
  interface Loaded {
    /// @param all every run kept for the site, oldest first
    /// @param preferred the run to select when it is listed, or null
    void loaded(List<Run> all, @Nullable Run preferred);

    /// The site could not be resolved, or the list could not be shown.
    void unreadable();
  }

  /// @param selected takes the run picked in the list
  /// @param expanded takes whether the list of earlier runs is open
  MutationHistory(
      MutationRuns runs,
      Path site,
      Consumer<@Nullable Run> selected,
      Consumer<Boolean> expanded,
      Loaded loaded) {
    this.runs = Objects.requireNonNull(runs);
    this.site = Objects.requireNonNull(site);
    this.loaded = Objects.requireNonNull(loaded);
    picker.setName("mutationHistory");
    picker.getAccessibleContext().setAccessibleName("Earlier runs");
    picker.setRenderer(renderer());
    picker.addActionListener(event -> {
      if (replacing) return;
      evicted = false;
      selected.accept((Run) picker.getSelectedItem());
    });
    refresh.setName("mutationRefreshHistory");
    refresh.addActionListener(event -> reload(null));
    caption.setName("mutationRunCaption");
    caption.setVisible(false);
    disclosure = new Disclosure("Earlier runs", "mutationEarlierRuns", picker, expanded);
    disclosure.setVisible(false);
  }

  /// Reads the site's runs on a worker and gives them to [Loaded]. Only the newest read answers,
  /// and none answers after [#close()]. A run still going reloads the list once it finishes.
  ///
  /// @param preferred the run to select when the read lists it, or null
  void reload(@Nullable Run preferred) {
    if (closed) return;
    long ticket = ++generation;
    if (worker != null) worker.cancel(true);
    worker =
        new SwingWorker<>() {
          protected List<Run> doInBackground() throws Exception {
            var canonical = runs.ownership().resolve(site);
            var all = new LinkedHashSet<>(runs.historyForCanonical(canonical));
            all.addAll(runs.history(site));
            return List.copyOf(all);
          }

          protected void done() {
            if (closed || ticket != generation || isCancelled()) return;
            try {
              var all = get();
              for (var run : all) observeCompletion(run);
              loaded.loaded(all, preferred);
            } catch (Exception e) {
              loaded.unreadable();
            }
          }
        };
    worker.execute();
  }

  /// Stops the read in progress, and keeps finishing runs from starting another.
  void close() {
    closed = true;
    if (worker != null) worker.cancel(true);
  }

  /// How many reads this list has started, so a test can tell that none started without waiting for
  /// a worker that may never run.
  long readsStartedForTest() {
    return generation;
  }

  private void observeCompletion(Run run) {
    if (!run.running() || !observed.add(run)) return;
    run.completion()
        .thenRun(() ->
            SwingUtilities.invokeLater(() -> {
              observed.remove(run);
              if (!closed) reload(null);
            }));
  }

  Disclosure disclosure() {
    return disclosure;
  }

  JButton refreshButton() {
    return refresh;
  }

  Prose caption() {
    return caption;
  }

  /// @param showing the run on show, or null
  void updateControls(@Nullable Run showing) {
    if (showing != null) describe(showing);
    caption.setVisible(showing != null && !caption.getText().isEmpty());
    refresh.setVisible(disclosure.isVisible() && picker.isVisible());
  }

  /// Keeps numbers for runs still in the list, so retries in the same minute stay distinguishable
  /// and an eviction does not rename the other rows. The numbers belong only to this dialog.
  @Nullable Run replace(List<Run> all, @Nullable Run shown, @Nullable Run preferred) {
    var retained = new IdentityHashMap<Run, Entry>();
    for (var run : all) {
      var previous = entries.get(run);
      retained.put(run, Entry.of(previous == null ? ++sequence : previous.number(), run));
    }
    if (shown != null && !retained.containsKey(shown)) evicted = true;
    var selection = shown;
    if (retained.containsKey(preferred)) {
      selection = preferred;
      evicted = false;
    } else if (!retained.containsKey(shown)) {
      selection = all.isEmpty() ? null : all.getLast();
    }
    entries.clear();
    entries.putAll(retained);
    var model = new DefaultComboBoxModel<>(all.toArray(Run[]::new));
    model.setSelectedItem(selection);
    replacing = true;
    try {
      picker.setModel(model);
    } finally {
      replacing = false;
    }
    disclosure.setVisible(!all.isEmpty());
    return selection;
  }

  boolean selectionEvicted() {
    return evicted;
  }

  String evictionNotice() {
    return evicted ? "The previous result is no longer listed. Showing another saved result." : "";
  }

  boolean anyListedRun(Predicate<Run> test) {
    for (int row = 0; row < picker.getItemCount(); row++)
      if (test.test(picker.getItemAt(row))) return true;
    return false;
  }

  /// Names a run on show, by its number only beside the list it was chosen from.
  private String title(Entry entry) {
    return disclosure.toggle().isSelected() ? entry.label() : entry.command();
  }

  /// The heading above says how the run ended, so this line says which command it was and when its
  /// result was seen. The heading of a run still going names the command itself, so the line is
  /// there only to number the run beside the list.
  private void describe(Run run) {
    var entry = entry(run);
    boolean named = run.running() && !disclosure.toggle().isSelected();
    var text = named ? "" : (title(entry) + ". " + entry.fullTime()).strip();
    if (evicted) text = (evictionNotice() + "\n" + text).strip();
    caption.setText(text);
    caption.getAccessibleContext().setAccessibleName(text);
  }

  private Entry entry(Run run) {
    // A submission is presented before the asynchronous read installs its picker row.
    return entries.computeIfAbsent(run, pending -> Entry.of(++sequence, pending));
  }

  private ListRows.Cell cell(Run run) {
    var entry = entries.get(run);
    if (entry == null) return new ListRows.Cell("", null);
    var status = status(run);
    var time = entry.dayAndTime();
    var detail = status.isEmpty() || time.isEmpty() ? status + time : status + " · " + time;
    return new ListRows.Cell(
        entry.label(), null, null, false, entry.label() + ", " + detail, detail);
  }

  private ListCellRenderer<Run> renderer() {
    var closedValue = new DefaultListCellRenderer();
    closedValue.putClientProperty("html.disable", true);
    var rows = ListRows.<Run>renderer(this::cell);
    return (list, run, index, selected, focus) -> {
      if (index < 0) {
        var entry = entries.get(run);
        return closedValue.getListCellRendererComponent(
            list, entry == null ? "" : entry.label(), index, selected, focus);
      }
      var row = rows.getListCellRendererComponent(list, run, index, selected, focus);
      var accessible = row.getAccessibleContext();
      var detail = accessible.getAccessibleDescription();
      // Some screen readers announce only the row name, even when its description has a status.
      if (detail != null && !detail.isEmpty()) {
        accessible.setAccessibleName(accessible.getAccessibleName() + ", " + detail);
        accessible.setAccessibleDescription(null);
      }
      return row;
    };
  }

  private static String status(Run run) {
    if (run.running()) return "Running";
    if (run.ownershipUnresolved()) return "May still be running";
    return run.terminationWasUnconfirmed() ? "Outcome unknown" : "";
  }
}
