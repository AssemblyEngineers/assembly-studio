package org.assemblyengine.studio.workspace.agent;

import java.awt.Cursor;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.JToggleButton;
import org.assemblyengine.studio.agent.AgentToolText;
import org.assemblyengine.studio.agent.AgentToolText.Kind;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.agent.AgentThread.CallRow;

/// One run of the agent's tool calls between two things it said, shown as a single step: a check
/// icon, a summary of what the run did and a chevron at the right end that opens its rows.
///
/// The calls stay rows of the thread, so each keeps its id and its permission request. Collapsing
/// only hides the rows that need nothing from the reader. A call that waits for an answer, that
/// failed, or that the builder decided on stays visible whether the run is open or not, so nothing
/// that needs the reader is ever behind a toggle. The run's icon warns while a call waits, and the
/// turn's last step is the one place that says so in words.
final class AgentActivity extends AgentStep {
  private final List<CallRow> calls = new ArrayList<>();
  // The chevron is the control. The summary beside it is a paragraph that wraps, since its words
  // grow with the run and no width is wide enough for all of them. Pressing the words does what
  // pressing the chevron does.
  private final JToggleButton toggle =
      Buttons.quietToggle(Icons.get("chevron-right"), "Tool activity", Buttons.Height.COMPACT);
  private final Prose words = Prose.small("", "text-primary");
  private final Supplier<Path> site;
  // The icon the run shows now, so it is replaced only when the state it stands for changes.
  private String shownIcon = "";

  AgentActivity(Supplier<Path> site) {
    this.site = site;
    setName("agentActivity");
    toggle.setName("agentActivityToggle");
    toggle.setSelectedIcon(Icons.get("chevron-down"));
    // The chevron is the one control of the run, so the keyboard reaches it.
    toggle.setFocusable(true);
    toggle.addActionListener(event -> refresh());
    words.setName("agentActivitySummary");
    words.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    words.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            if (words.getSelectedText() == null) toggle.doClick();
          }
        });
    content(words);
    trailing(toggle);
    refresh();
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
    var tip = tip(summary);
    if (!summary.equals(words.getText())) {
      words.setText(summary);
      toggle.getAccessibleContext().setAccessibleName(summary);
    }
    if (!tip.equals(toggle.getToolTipText())) toggle.setToolTipText(tip);
    showIcon();
    boolean moved = false;
    for (var row : calls) {
      boolean show = expanded() || row.alwaysShown();
      if (row.isVisible() != show) {
        row.setVisible(show);
        row.revalidate();
        moved = true;
      }
    }
    // The line of the rail joins the steps that show, so the steps around the rows repaint.
    if (moved && getParent() != null) getParent().repaint();
  }

  /// What the chevron says on hover. A run Studio allowed calls in says so, since nobody was asked.
  private String tip(String summary) {
    var tip = "Show or hide the tool calls: " + summary;
    for (var row : calls) if (row.allowedByStudio()) return tip + ", allowed by Studio";
    return tip;
  }

  /// A check for a run that went well. A run that waits for the reader or has a call that failed
  /// says so with the icon, since its rows may be folded away.
  private void showIcon() {
    boolean waiting = false;
    boolean failed = false;
    for (var row : calls) {
      waiting |= row.waits();
      failed |= "failed".equals(AgentToolText.status(row.latest())) || row.turnedDown();
    }
    var icon = waiting ? "warning" : failed ? "error" : "tick";
    if (icon.equals(shownIcon)) return;
    shownIcon = icon;
    icon(icon, waiting ? "warning-text" : failed ? "danger-text" : "text-secondary");
  }

  private String summary() {
    var counts = new LinkedHashMap<String, Integer>();
    var edited = new LinkedHashSet<String>();
    int failed = 0;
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
    }
    var parts = new ArrayList<String>();
    for (var entry : counts.entrySet())
      if (!entry.getKey().equals("edits")) parts.add(phrase(entry.getKey(), entry.getValue()));
    int edits = edited.size() + counts.getOrDefault("edits", 0);
    if (edits > 0) parts.add("Edited " + edits + (edits == 1 ? " file" : " files"));
    if (failed > 0) parts.add(failed + " failed");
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
