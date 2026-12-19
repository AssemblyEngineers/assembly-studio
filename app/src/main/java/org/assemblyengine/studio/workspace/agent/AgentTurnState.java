package org.assemblyengine.studio.workspace.agent;

import java.awt.BorderLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The last step of a turn that is running: what the turn is doing now, with the command when the
/// agent named one.
///
/// It is the one place that says a turn is running, in place of a status line, a progress bar and a
/// button that led to the request. While the builder is asked, the command is that button: it takes
/// the keys to the request, so the way to it never goes with the line that held it.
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
  private final JButton request =
      Buttons.link("", Buttons.Height.COMPACT, StudioTheme.font("code-small"));
  // Holds the command while the turn runs, and the way to the request while the builder is asked.
  private final JPanel what = new StudioPanel(new BorderLayout());
  private final JComponent spinner = Progress.spinner("Agent working");
  private Phase shown;
  private Runnable showRequest = () -> {};

  AgentTurnState() {
    setName("agentTurnStep");
    words.setName("agentTurnState");
    command.setName("agentTurnCommand");
    request.setName("agentTurnRequest");
    request.putClientProperty("html.disable", Boolean.TRUE);
    request.setHorizontalAlignment(SwingConstants.LEADING);
    request.addActionListener(event -> showRequest.run());
    what.setOpaque(false);
    var strip = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
    strip.setOpaque(false);
    strip.add(words, BorderLayout.WEST);
    strip.add(what, BorderLayout.CENTER);
    content(strip, strip);
  }

  /// Says what the turn is doing. Words that have not changed are not set again, since setting them
  /// again would announce them again.
  ///
  /// @param says the words for assistive technology
  /// @param acts the command the turn runs or waits on, or an empty text
  /// @param show brings the request into view, for the command to do while the builder is asked
  void show(Phase phase, String says, String acts, Runnable show) {
    showRequest = show;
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
      what.removeAll();
      what.add(phase == Phase.WAITING ? request : command, BorderLayout.CENTER);
      what.revalidate();
    }
    if (!says.equals(words.getAccessibleContext().getAccessibleName()))
      words.getAccessibleContext().setAccessibleName(says);
    // The way to the request is always there while the builder is asked, even when the agent named
    // no command, so a keyboard never loses it.
    var label = acts.isEmpty() ? "Show request" : acts;
    if (!acts.equals(command.getText())) command.setText(acts);
    if (!label.equals(request.getText())) {
      request.setText(label);
      // The words are the button's name and tooltip whole, since a long command is cut to fit.
      request.getAccessibleContext().setAccessibleName(label);
      request.getAccessibleContext().setAccessibleDescription("Show the request");
      request.setToolTipText(label);
    }
    command.setVisible(!acts.isEmpty());
    request.setVisible(true);
  }

  /// The words the step shows for the turn.
  String shown() {
    return words.getText();
  }
}
