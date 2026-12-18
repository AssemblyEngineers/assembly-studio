package org.assemblyengine.studio.workspace.worldchange;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.ListCellRenderer;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationRuns.Run;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.command.CommandDefaults;

/// Presents the retained runs without deriving identity from their mutable position or status.
final class MutationHistory {
  private record Entry(long number, String label, String dayAndTime, String fullTime) {
    static Entry of(long number, Run run) {
      var review = run.review();
      var mode =
          switch (review.mode()) {
            case APPLY -> "Apply plan";
            case ROLLBACK -> "Roll back receipt";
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
          seen == null ? "" : "Seen " + Dates.dayAndTime(seen),
          seen == null ? "" : "Result seen by Studio on " + Dates.format(seen) + ".");
    }
  }

  private final JComboBox<Run> picker = new JComboBox<>();
  private final JButton refresh = Buttons.secondary("Refresh history");
  private final Prose caption = Prose.small("", "text-secondary");
  private final Disclosure disclosure;
  private final Map<Run, Entry> entries = new IdentityHashMap<>();
  private long sequence;
  private boolean replacing;
  private boolean evicted;

  MutationHistory(Consumer<Run> selected, Consumer<Boolean> expanded, Runnable reload) {
    picker.setName("mutationHistory");
    picker.getAccessibleContext().setAccessibleName("Earlier runs");
    picker.setRenderer(renderer());
    picker.addActionListener(event -> {
      if (replacing) return;
      evicted = false;
      selected.accept((Run) picker.getSelectedItem());
    });
    refresh.setName("mutationRefreshHistory");
    refresh.addActionListener(event -> reload.run());
    caption.setName("mutationRunCaption");
    caption.setVisible(false);
    disclosure = new Disclosure("Earlier runs", "mutationEarlierRuns", picker, expanded);
    disclosure.setVisible(false);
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

  void updateControls(boolean showingRun) {
    caption.setVisible(showingRun && !caption.getText().isEmpty());
    refresh.setVisible(disclosure.isVisible() && picker.isVisible());
  }

  /// Keeps numbers for runs still in the list, so retries in the same minute stay distinguishable
  /// and an eviction does not rename the other rows. The numbers belong only to this dialog.
  Run replace(List<Run> all, Run shown, Run preferred) {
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

  String title(Run run) {
    return entry(run).label();
  }

  void describe(Run run) {
    var text = entry(run).fullTime();
    if (evicted) {
      var notice = evictionNotice();
      text = text.isEmpty() ? notice : notice + "\n" + text;
    }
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
