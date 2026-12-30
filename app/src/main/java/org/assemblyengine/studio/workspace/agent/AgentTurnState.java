package org.assemblyengine.studio.workspace.agent;

import java.awt.BorderLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The last step of a turn that is running: what the turn is doing now, with the command when the
/// agent named one.
///
/// It is the one place that says a turn is running, in place of a status line and a progress bar.
/// While the builder is asked it says so, once, with the command the request in the dock is about.
final class AgentTurnState extends AgentStep {
  /// What the running turn is doing.
  enum Phase {
    RUNNING,
    WAITING,
    STOPPING
  }

  private final JLabel words = Ui.small("", "text-secondary");
  // The command the agent runs, which is the agent's own text and so is never read as markup.
  private final JLabel command = AgentThread.agentLine("");
  private final JComponent spinner = Progress.spinner("Agent working");
  private @Nullable Phase shown;

  AgentTurnState() {
    setName("agentTurnStep");
    words.setName("agentTurnState");
    command.setName("agentTurnCommand");
    var strip = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
    strip.setOpaque(false);
    strip.add(words, BorderLayout.WEST);
    strip.add(command, BorderLayout.CENTER);
    content(strip, strip);
  }

  /// Says what the turn is doing. Words that have not changed are not set again, since setting them
  /// again would announce them again.
  ///
  /// @param says the words for assistive technology
  /// @param acts the command the turn runs or waits on, or an empty text
  void show(Phase phase, String says, String acts) {
    if (phase != shown) {
      shown = phase;
      words.setText(
          switch (phase) {
            case RUNNING -> "Running";
            case WAITING -> "Waiting for you";
            case STOPPING -> "Stopping the turn…";
          });
      if (phase == Phase.WAITING) icon("warning", "warning-text");
      else marker(spinner);
    }
    if (!says.equals(words.getAccessibleContext().getAccessibleName()))
      words.getAccessibleContext().setAccessibleName(says);
    if (!acts.equals(command.getText())) {
      command.setText(acts);
      // A long command is cut to the width, so its words are whole on hover.
      command.setToolTipText(acts.isEmpty() ? null : AgentText.tip(acts));
    }
    command.setVisible(!acts.isEmpty());
  }

  /// The words the step shows for the turn.
  String shown() {
    return words.getText();
  }
}
