package org.assemblyengine.studio.workspace.agent;

import java.awt.BorderLayout;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTextArea;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// What the top of the pane says: which site, and how the agent is connected to it, with setup and
/// diagnostics in a small menu.
///
/// The words follow one [Connection], so the heading, the empty pane and the accessible names
/// cannot disagree about whether a session is open.
final class AgentHeader extends StudioPanel {
  /// Whether and how an agent is connected, as the pane describes it.
  sealed interface Connection {
    /// A line under the site's name.
    String line();

    /// What the pane says in place of a conversation when there is none.
    String headline();

    /// What connecting does, so nobody connects without knowing what file access means.
    String explanation(String site);

    /// Whether a conversation is open.
    default boolean connected() {
      return false;
    }

    record Looking() implements Connection {
      @Override
      public String line() {
        return "Looking for an agent…";
      }

      @Override
      public String headline() {
        return "Looking for an agent…";
      }

      @Override
      public String explanation(String site) {
        return "Studio is checking for an agent.";
      }
    }

    /// @param reason why no agent was found, in Studio's words, or empty
    record Missing(String reason) implements Connection {
      @Override
      public String line() {
        return reason.isBlank() ? "No agent set up" : reason;
      }

      @Override
      public String headline() {
        return "No agent connected";
      }

      @Override
      public String explanation(String site) {
        return "Set up an agent to work on design files in "
            + site
            + ". "
            + ACCESS
            + " "
            + NOT_KEPT;
      }
    }

    /// An agent Studio found, not yet connected.
    record Ready(String agent) implements Connection {
      @Override
      public String line() {
        return "Not connected · " + agent;
      }

      @Override
      public String headline() {
        return "Agent found";
      }

      @Override
      public String explanation(String site) {
        return "Connect the agent Studio found to work on " + site + ". " + ACCESS + " " + NOT_KEPT;
      }
    }

    record Starting(String agent) implements Connection {
      @Override
      public String line() {
        return "Connecting to " + agent + "…";
      }

      @Override
      public String headline() {
        return "Connecting…";
      }

      @Override
      public String explanation(String site) {
        return "Opening the agent session.";
      }
    }

    record Connected(String agent) implements Connection {
      @Override
      public String line() {
        return "Connected to " + agent;
      }

      @Override
      public String headline() {
        return "";
      }

      @Override
      public String explanation(String site) {
        return "";
      }

      @Override
      public boolean connected() {
        return true;
      }
    }

    /// The sample conversation, which no agent is part of.
    record Recorded() implements Connection {
      @Override
      public String line() {
        return "Recorded sample · read-only";
      }

      @Override
      public String headline() {
        return "";
      }

      @Override
      public String explanation(String site) {
        return "";
      }
    }
  }

  /// What file access means, said before connecting and again in the sample.
  static final String ACCESS =
      "Once connected, the agent can read and edit files in this site. Studio allows what only"
          + " reads or checks, and asks you about the rest. Studio takes a checkpoint before each"
          + " turn.";

  /// Said wherever a conversation would be expected back: Studio holds a conversation only in the
  /// open window, and the agent's session ends with its process.
  static final String NOT_KEPT = "An earlier conversation is not kept.";

  private final JLabel site = Ui.title("");
  private final JTextArea line = AgentPanel.note("", "text-secondary");
  private final AgentText lineText;
  private final JCheckBoxMenuItem transcript = new JCheckBoxMenuItem("Show complete transcript");
  private final JMenuItem setup = new JMenuItem("Set up agent…");
  private final JMenuItem disconnect = new JMenuItem("Disconnect agent");
  private Connection shown;
  private String shownTooltip;

  /// @param failure told when the agent's words cannot be shown
  /// @param changed runs after the header's words change
  /// @param availability the reason an action cannot run, or null
  /// @param run runs an action by id
  /// @param transcript told when the builder chooses the complete transcript
  AgentHeader(
      String siteName,
      Consumer<RuntimeException> failure,
      Runnable changed,
      Function<String, String> availability,
      Consumer<String> run,
      Consumer<Boolean> transcript) {
    super(new BorderLayout(StudioTheme.px("space-6"), 0));
    setOpaque(false);
    site.setText(siteName);
    site.setName("agentSite");
    line.setName("agentDiscovery");
    lineText = new AgentText(line, failure, changed);
    var options = Buttons.quiet("Options", Buttons.Height.COMPACT);
    options.setName("agentOptions");
    options.setIcon(Icons.get("more"));
    options.getAccessibleContext().setAccessibleName("Agent options");
    var menu = new JPopupMenu();
    menu.getAccessibleContext().setAccessibleName("Agent options");
    menu.add(setup);
    menu.add(this.transcript);
    menu.addSeparator();
    menu.add(disconnect);
    setup.addActionListener(event -> run.accept("agent.configure"));
    disconnect.addActionListener(event -> run.accept("agent.stop"));
    this.transcript.addActionListener(event -> transcript.accept(this.transcript.isSelected()));
    options.addActionListener(event -> {
      for (var entry : Map.of("agent.configure", setup, "agent.stop", disconnect).entrySet()) {
        var reason = availability.apply(entry.getKey());
        entry.getValue().setEnabled(reason == null);
        entry.getValue().setToolTipText(reason);
      }
      menu.show(options, 0, options.getHeight());
    });
    // The words wrap before they push the options button out of the pane.
    var words = Ui.column(StudioTheme.px("space-2"), site, line);
    add(words, BorderLayout.CENTER);
    add(options, BorderLayout.EAST);
    getAccessibleContext().setAccessibleName("Agent connection");
  }

  /// The words under the site's name, which carry the agent's own name and so are set through
  /// [AgentText].
  JTextArea line() {
    return line;
  }

  AgentText lineText() {
    return lineText;
  }

  JCheckBoxMenuItem transcriptItem() {
    return transcript;
  }

  String siteName() {
    return site.getText();
  }

  /// Says how the agent is connected. The words are set only when they change, since setting them
  /// again would announce them again.
  void show(Connection connection, String command) {
    if (!connection.equals(shown)) {
      shown = connection;
      lineText.setText(connection.line());
      lineText.flush();
      line.getAccessibleContext().setAccessibleName(connection.line());
    }
    var tooltip = connection.connected() ? command : null;
    if (Objects.equals(tooltip, shownTooltip)) return;
    shownTooltip = tooltip;
    line.setToolTipText(tooltip);
  }

  Connection connection() {
    return shown;
  }
}
