package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.JToggleButton;
import javax.swing.SwingConstants;
import org.assemblyengine.studio.agent.AgentToolText;
import org.assemblyengine.studio.agent.AgentToolText.Kind;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.AgentThread.CallRow;

/// One run of the agent's tool calls between two things it said, shown as a single summary line.
///
/// The calls stay rows of the thread, so each keeps its id and its permission request. Collapsing
/// only hides the rows that need nothing from the reader. A call that waits for an answer, that
/// failed, or that the builder decided on stays visible whether the run is open or not, so nothing
/// that needs the reader is ever behind a toggle.
final class AgentActivity extends StudioPanel {
  private final List<CallRow> calls = new ArrayList<>();
  private final JToggleButton toggle = Buttons.quietToggle("", Buttons.Height.COMPACT);
  private final Supplier<Path> site;

  AgentActivity(Supplier<Path> site) {
    super(new BorderLayout());
    this.site = site;
    setOpaque(false);
    setName("agentActivity");
    toggle.setName("agentActivityToggle");
    toggle.setHorizontalAlignment(SwingConstants.LEADING);
    toggle.setIcon(Icons.get("chevron-right"));
    toggle.setSelectedIcon(Icons.get("chevron-down"));
    toggle.setToolTipText("Show or hide the tool calls");
    toggle.addActionListener(event -> refresh());
    setBorder(Ui.pad(0, 0, StudioTheme.px("space-4"), 0));
    add(toggle, BorderLayout.WEST);
  }

  void add(CallRow row) {
    calls.add(row);
    refresh();
  }

  boolean expanded() {
    return toggle.isSelected();
  }

  void setExpanded(boolean open) {
    toggle.setSelected(open);
    refresh();
  }

  /// Says what the run did and shows or hides its rows. Only a change is applied, so a row the
  /// reader is pressing does not move when another one reports.
  void refresh() {
    var summary = summary();
    if (!summary.equals(toggle.getText())) {
      toggle.setText(summary);
      toggle.getAccessibleContext().setAccessibleName(summary);
    }
    for (var row : calls) {
      boolean show = expanded() || row.needsAttention();
      if (row.isVisible() != show) {
        row.setVisible(show);
        row.revalidate();
      }
    }
  }

  private String summary() {
    var counts = new LinkedHashMap<String, Integer>();
    var edited = new LinkedHashSet<String>();
    int failed = 0;
    int waiting = 0;
    for (var row : calls) {
      var fields = row.latest();
      var kind = AgentToolText.kind(fields);
      if (kind == Kind.WRITE) {
        var files = AgentToolText.files(fields, site.get());
        if (files.isEmpty()) counts.merge("edits", 1, Integer::sum);
        for (var file : files) edited.add(file.code());
      } else {
        counts.merge(verb(kind), 1, Integer::sum);
      }
      if ("failed".equals(AgentToolText.status(fields))) failed++;
      if (row.waits()) waiting++;
    }
    var parts = new ArrayList<String>();
    for (var entry : counts.entrySet())
      if (!entry.getKey().equals("edits")) parts.add(phrase(entry.getKey(), entry.getValue()));
    int edits = edited.size() + counts.getOrDefault("edits", 0);
    if (edits > 0) parts.add("Edited " + edits + (edits == 1 ? " file" : " files"));
    if (failed > 0) parts.add(failed + " failed");
    if (waiting > 0) parts.add("waiting for you");
    return parts.isEmpty() ? "Tool activity" : String.join(" · ", parts);
  }

  private static String verb(Kind kind) {
    return switch (kind) {
      case READ -> "read";
      case TERMINAL -> "ran";
      case SEARCH -> "searched";
      case FETCH -> "fetched";
      case WEB_SEARCH -> "searched the web";
      case DELETE -> "deleted";
      case MOVE -> "moved";
      case NETWORK -> "connected";
      case HELPER -> "helper";
      default -> "used";
    };
  }

  private static String phrase(String verb, int count) {
    return switch (verb) {
      case "read" -> "Read " + count + (count == 1 ? " file" : " files");
      case "ran" -> "Ran " + count + (count == 1 ? " command" : " commands");
      case "searched" -> "Searched " + count + (count == 1 ? " time" : " times");
      case "fetched" -> "Fetched " + count + (count == 1 ? " page" : " pages");
      case "searched the web" -> "Searched the web " + count + (count == 1 ? " time" : " times");
      case "deleted" -> "Deleted " + count + (count == 1 ? " file" : " files");
      case "moved" -> "Moved " + count + (count == 1 ? " file" : " files");
      case "connected" -> "Connected to " + count + (count == 1 ? " host" : " hosts");
      case "helper" -> "Started " + count + (count == 1 ? " helper agent" : " helper agents");
      default -> "Used " + count + (count == 1 ? " other tool" : " other tools");
    };
  }

  /// The rows the run holds, for tests.
  List<CallRow> calls() {
    return List.copyOf(calls);
  }
}
