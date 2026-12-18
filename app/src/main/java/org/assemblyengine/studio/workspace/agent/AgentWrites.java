package org.assemblyengine.studio.workspace.agent;

import java.awt.BorderLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.BoxLayout;
import javax.swing.JTextArea;
import org.assemblyengine.studio.agent.AgentLimits;
import org.assemblyengine.studio.agent.AgentToolText;
import org.assemblyengine.studio.agent.AgentToolText.Change;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The writes of a call, each under the file it is for.
///
/// The heading of each write is Studio's: the word "File" in the interface's face with the path
/// beside it, a component of its own outside the block that holds the agent's lines. Nothing an
/// agent writes in its lines is drawn by the same component or in the same place as a heading, so a
/// line of a diff that reads "File: other.ae" cannot pass for one. The headings are never inside
/// what scrolls, so every file is named however long the writes are.
final class AgentWrites extends StudioPanel {
  private final String name;
  private final String says;
  private final AgentDiffs diffs;
  private final Supplier<Path> site;
  private final int lines;
  private final int linesOfMany;
  private List<Change> shown = List.of();
  private final List<CodeScroll> blocks = new ArrayList<>();
  private final List<JTextArea> headings = new ArrayList<>();
  private Runnable again = () -> {};
  // The one thing this block asks to be told with, however often it asks: a write that is still
  // being compared is asked for again each time another arrives, and each asking must not add
  // another telling, or they would double with every write.
  private final Runnable arrived = () -> again.run();
  // The writes whose lines are final: compared, or said not to be.
  private final java.util.BitSet settled = new java.util.BitSet();

  /// @param name the component name of the whole, which the parts add to
  /// @param says what a screen reader calls the lines of a write
  /// @param lines the most lines a write takes before it scrolls, when it is the only one
  /// @param linesOfMany the same, when there are several
  AgentWrites(
      String name, String says, AgentDiffs diffs, Supplier<Path> site, int lines, int linesOfMany) {
    super(null);
    this.name = name;
    this.says = says;
    this.diffs = diffs;
    this.site = site;
    this.lines = lines;
    this.linesOfMany = linesOfMany;
    setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
    setOpaque(false);
    setName(name);
    setAlignmentX(LEFT_ALIGNMENT);
  }

  /// Shows `changes`. The lines are compared off the event thread ([AgentDiffs]); when some are
  /// still to come, `again` runs once they are here, for the caller to call this again.
  void set(List<Change> changes, Runnable again) {
    this.again = again;
    if (!changes.equals(shown)) {
      shown = List.copyOf(changes);
      removeAll();
      blocks.clear();
      headings.clear();
      settled.clear();
      int most = changes.size() > 1 ? linesOfMany : lines;
      for (var change : changes) {
        if (!blocks.isEmpty()) add(javax.swing.Box.createVerticalStrut(StudioTheme.px("space-8")));
        var word = Ui.small("File", "text-primary");
        word.setFont(StudioTheme.font("ui-title"));
        word.setVerticalAlignment(javax.swing.SwingConstants.TOP);
        var path = CodeScroll.code();
        path.setName(name + "File");
        path.setText(AgentToolText.inSite(change.path(), site.get()).codeLine(AgentLimits.TITLE));
        path.getAccessibleContext().setAccessibleName("File the lines below are written to");
        var heading = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
        heading.setOpaque(false);
        heading.setName(name + "Heading");
        heading.add(word, BorderLayout.WEST);
        heading.add(path, BorderLayout.CENTER);
        heading.setAlignmentX(LEFT_ALIGNMENT);
        add(heading);
        var block = new CodeScroll(name + "Lines", says, most);
        var words = AgentThread.agents(block);
        words.setAlignmentX(LEFT_ALIGNMENT);
        add(words);
        headings.add(path);
        blocks.add(block);
      }
    }
    for (int at = 0; at < shown.size(); at++) {
      // A write whose lines are here is not asked for again. Asking would compare it once more
      // whenever the few answers that are kept had moved on to other writes, without end.
      if (settled.get(at)) continue;
      var lines = diffs.lines(shown.get(at), arrived);
      blocks.get(at).setText(lines);
      if (!lines.startsWith(AgentDiffs.COMPARING)) settled.set(at);
    }
    revalidate();
    repaint();
  }

  boolean isEmpty() {
    return shown.isEmpty();
  }

  /// The paths the headings name, in order.
  List<String> files() {
    return headings.stream().map(JTextArea::getText).toList();
  }

  /// The blocks of lines, one for each write, in order.
  List<CodeScroll> blocks() {
    return List.copyOf(blocks);
  }

  /// All of it as text, each write under a line that names its file, for a test to read.
  String text() {
    var text = new StringBuilder();
    for (int at = 0; at < blocks.size(); at++) {
      if (at > 0) text.append("\n\n");
      text.append("File: ").append(headings.get(at).getText()).append('\n');
      text.append(blocks.get(at).area().getText());
    }
    return text.toString();
  }
}
