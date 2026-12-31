package org.assemblyengine.studio.workspace.agent;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LayoutManager;
import java.awt.RenderingHints;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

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

    /// The connection in words, which is the name of its dot for a screen reader.
    String state();

    /// The agent's name, or an empty text when no agent is known.
    default String agent() {
      return "";
    }

    /// How the dot is colored.
    Dot dot();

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
      public String state() {
        return "Looking for an agent";
      }

      @Override
      public Dot dot() {
        return Dot.WARNING;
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
      public String state() {
        return "No agent set up";
      }

      @Override
      public Dot dot() {
        return Dot.MUTED;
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
            + TURN_NOTE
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
      public String state() {
        return "Not connected";
      }

      @Override
      public String agent() {
        return agent;
      }

      @Override
      public Dot dot() {
        return Dot.MUTED;
      }

      @Override
      public String headline() {
        return "Agent found";
      }

      @Override
      public String explanation(String site) {
        return "Connect the agent Studio found to work on "
            + site
            + ". "
            + ACCESS
            + " "
            + TURN_NOTE
            + " "
            + NOT_KEPT;
      }
    }

    record Starting(String agent) implements Connection {
      @Override
      public String line() {
        return "Connecting to " + agent + "…";
      }

      @Override
      public String state() {
        return "Connecting";
      }

      @Override
      public String agent() {
        return agent;
      }

      @Override
      public Dot dot() {
        return Dot.WARNING;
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
      public String state() {
        return "Connected";
      }

      @Override
      public String agent() {
        return agent;
      }

      @Override
      public Dot dot() {
        return Dot.SUCCESS;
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
      public String state() {
        return "Recorded sample";
      }

      @Override
      public Dot dot() {
        return Dot.MUTED;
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

  /// What file access means, said before connecting and again in the sample. Studio judges only the
  /// requests an agent sends. omp, for one, reads and edits files with no request at all, so this
  /// must not promise that every read or edit is checked.
  static final String ACCESS =
      "Once connected, the agent can read and edit files in this site. When the agent asks"
          + " permission, Studio allows what only reads or checks, and asks you about the rest."
          + " Some agents read and edit files without asking. Studio takes a checkpoint before"
          + " each turn.";

  /// What a running turn does to the site. An agent writes its files as it goes, before anything is
  /// reviewed, so this is said before the first connection and kept under "About agent turns" in
  /// the options menu, not as a paragraph in every conversation.
  static final String TURN_NOTE =
      "The agent changes files in this site as it works. Stop keeps the edits already made."
          + " Review follows when the turn ends.";

  /// Said wherever a conversation would be expected back: Studio holds a conversation only in the
  /// open window, and the agent's session ends with its process. So an earlier conversation is
  /// still in the pane after a reconnect, under the new conversation line, but the agent has not
  /// seen it, and none is there after the window closes.
  static final String NOT_KEPT =
      "Each connection starts a new conversation. Earlier ones stay in this pane until the window"
          + " closes, and the agent doesn’t see them.";

  /// How the connection dot is colored, always with the state in words beside it for a screen
  /// reader.
  enum Dot {
    SUCCESS("success-text"),
    WARNING("warning-text"),
    MUTED("text-muted");

    private final String token;

    Dot(String token) {
      this.token = token;
    }
  }

  private final ConnectionDot dot = new ConnectionDot();
  private final JLabel site = Ui.title("");
  private boolean world;
  private final JLabel agent = Ui.small("", "text-secondary");
  private final JTextArea line = AgentPanel.note("", "text-secondary");
  private final AgentText lineText;
  private final JCheckBoxMenuItem transcript = new JCheckBoxMenuItem("Show complete transcript");
  private final JMenuItem setup = new JMenuItem("Set up agent…");
  private final Function<String, @Nullable String> availability;
  private final JPopupMenu optionsMenu = new JPopupMenu();
  private final JMenuItem about = new JMenuItem("About agent turns");
  private final JMenuItem sent = new JMenuItem("What Studio sends");
  private final JMenuItem disconnect = new JMenuItem("Disconnect agent");
  private final JButton newConversation =
      Buttons.quiet(Icons.get("new-conversation"), "New conversation", Buttons.Height.COMPACT);
  private final JPanel titles = new StudioPanel(new TitleLayout());
  private @Nullable Connection shown;
  private @Nullable String shownTooltip;

  /// @param failure told when the agent's words cannot be shown
  /// @param changed runs after the header's words change
  /// @param availability the reason an action cannot run, or null
  /// @param run runs an action by id
  /// @param transcript told when the builder chooses the complete transcript
  AgentHeader(
      String siteName,
      Consumer<RuntimeException> failure,
      Runnable changed,
      Function<String, @Nullable String> availability,
      Consumer<String> run,
      Consumer<Boolean> transcript) {
    super(new BorderLayout());
    this.availability = availability;
    setOpaque(false);
    int quarter = StudioTheme.px("space-4");
    // One compact control tall, with a quiet line under it.
    setBorder(
        BorderFactory.createCompoundBorder(
            Ui.line(0, 0, StudioTheme.px("stroke-hairline"), 0), Ui.pad(quarter, 0, quarter, 0)));
    site.setText(siteName);
    site.setName("agentSite");
    site.setToolTipText(siteName);
    agent.setName("agentName");
    line.setName("agentDiscovery");
    line.setBorder(Ui.pad(StudioTheme.px("space-2"), 0, 0, 0));
    lineText = new AgentText(line, failure, changed);
    newConversation.setName("agentNewConversationButton");
    newConversation.setActionCommand("agent.new-conversation");
    newConversation.addActionListener(event -> run.accept("agent.new-conversation"));
    var options = Buttons.quiet(Icons.get("more"), "Agent options", Buttons.Height.COMPACT);
    options.setName("agentOptions");
    // The menu has no key of its own, so the button keeps the keyboard's way to it.
    options.setFocusable(true);
    var menu = optionsMenu;
    menu.getAccessibleContext().setAccessibleName("Agent options");
    menu.add(setup);
    menu.add(this.transcript);
    menu.add(sent);
    menu.add(about);
    menu.addSeparator();
    menu.add(disconnect);
    setup.addActionListener(event -> run.accept("agent.configure"));
    disconnect.addActionListener(event -> run.accept("agent.stop"));
    // Both are actions, so the palette and the Agent menu reach them as this menu does.
    about.addActionListener(event -> run.accept("agent.about-turns"));
    sent.addActionListener(event -> run.accept("agent.show-sent"));
    this.transcript.addActionListener(event -> transcript.accept(this.transcript.isSelected()));
    options.addActionListener(event -> {
      refreshActions();
      menu.show(options, 0, options.getHeight());
    });
    titles.setOpaque(false);
    titles.add(site);
    titles.add(agent);
    var buttons = Ui.row(0, newConversation, options);
    var row = new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
    row.setOpaque(false);
    row.add(dot, BorderLayout.WEST);
    row.add(titles, BorderLayout.CENTER);
    row.add(buttons, BorderLayout.EAST);
    // The words under the row wrap before they push anything out of the pane.
    add(row, BorderLayout.NORTH);
    add(line, BorderLayout.CENTER);
    getAccessibleContext().setAccessibleName("Agent connection");
  }

  void refreshActions() {
    for (var entry : Map.of("agent.configure", setup, "agent.stop", disconnect).entrySet()) {
      var reason = availability.apply(entry.getKey());
      entry.getValue().setEnabled(reason == null);
      entry.getValue().setToolTipText(reason);
    }
  }

  void showWorld(String world, String assembly) {
    this.world = true;
    var name = world + " · " + assembly;
    site.setText(name);
    site.setToolTipText(name);
  }

  String explanation(Connection connection) {
    var text = connection.explanation(siteName());
    return world ? text.replace("files in this site", "files in this world") : text;
  }

  /// Says what a running turn does to the site.
  void showAbout() {
    Messages.inform(
        this,
        "About agent turns",
        world ? TURN_NOTE.replace("in this site", "in this world") : TURN_NOTE);
  }

  /// Shows the whole text Studio sends with every message. The dock shows only a chip for each
  /// part, so this is where the rest can be read, by keyboard like the rest of the menu.
  void showSent(String text) {
    var area = AgentPanel.note(text, "text-primary");
    area.setFont(StudioTheme.font("code-small"));
    area.setName("agentSentFull");
    area.setFocusable(true);
    area.getAccessibleContext()
        .setAccessibleName(
            world
                ? "World and assembly details sent with every message"
                : "Site details sent with every message");
    var scroll = new JScrollPane(area);
    scroll.setBorder(null);
    scroll.setOpaque(false);
    scroll.getViewport().setOpaque(false);
    new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
        .heading("What Studio sends")
        .intro(
            world
                ? "Every message carries these world and assembly details, after the words you write."
                : "Every message carries these site details, after the words you write.")
        .fill(scroll, 12)
        .closeLabel("Close")
        .showModal(this, "What Studio sends");
  }

  /// The menu the options button opens.
  JPopupMenu optionsMenu() {
    return optionsMenu;
  }

  /// The button that starts a new conversation, which the pane blocks with a reason when none can
  /// start.
  JButton newConversation() {
    return newConversation;
  }

  /// The words under the site's name, which carry the agent's own name and so are set through
  /// [AgentText]. They show only while no session is open.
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

  /// The label that names the agent beside the site, which a narrow pane leaves out.
  JLabel agentName() {
    return agent;
  }

  /// The dot that says whether the agent is connected.
  JComponent connectionDot() {
    return dot;
  }

  /// Says how the agent is connected. The words are set only when they change, since setting them
  /// again would announce them again.
  void show(Connection connection, @Nullable String command) {
    if (!connection.equals(shown)) {
      shown = connection;
      lineText.setText(connection.line());
      lineText.flush();
      line.getAccessibleContext().setAccessibleName(connection.line());
      // The words are the dot's once a session is open, and stay as text only before.
      line.setVisible(!connection.connected());
      agent.setText(connection.agent());
      agent.setVisible(!connection.agent().isEmpty());
      titles.revalidate();
      dot.show(connection);
    }
    var tooltip = connection.connected() ? command : null;
    if (Objects.equals(tooltip, shownTooltip)) return;
    shownTooltip = tooltip;
    dot.setToolTipText(
        tooltip == null ? connection.line() : connection.line() + " (" + tooltip + ")");
  }

  @Nullable Connection connection() {
    return shown;
  }

  /// A round mark of the connection's state. It says the state in words to a screen reader, and the
  /// line of words is its description.
  private static final class ConnectionDot extends JComponent {
    private Dot kind = Dot.MUTED;

    ConnectionDot() {
      setName("agentConnection");
    }

    void show(Connection connection) {
      kind = connection.dot();
      getAccessibleContext().setAccessibleName(connection.state());
      getAccessibleContext().setAccessibleDescription(connection.line());
      repaint();
    }

    @Override
    public AccessibleContext getAccessibleContext() {
      if (accessibleContext == null) {
        accessibleContext =
            new AccessibleJComponent() {
              @Override
              public AccessibleRole getAccessibleRole() {
                return AccessibleRole.LABEL;
              }
            };
      }
      return accessibleContext;
    }

    @Override
    public Dimension getPreferredSize() {
      int side = UIScale.scale(StudioTheme.px("icon-sm"));
      return new Dimension(side, side);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      var g = (Graphics2D) graphics.create();
      try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(StudioTheme.color(kind.token));
        int side =
            Math.min(Math.min(getWidth(), getHeight()), UIScale.scale(StudioTheme.px("space-8")));
        g.fillOval((getWidth() - side) / 2, (getHeight() - side) / 2, side, side);
      } finally {
        g.dispose();
      }
    }
  }

  /// Lays out the site's name and, beside it, the agent's. The agent's name is the one to go: it is
  /// dropped in a narrow pane, and whenever the site's name would otherwise be cut to make room for
  /// it.
  private final class TitleLayout implements LayoutManager {
    @Override
    public void addLayoutComponent(String name, Component component) {}

    @Override
    public void removeLayoutComponent(Component component) {}

    private int gap() {
      return UIScale.scale(StudioTheme.px("space-8"));
    }

    /// Whether the pane is narrower than the width under which the agent's name is left out. The
    /// pane's own width is read here, at layout, so the name never lags a resize.
    private boolean narrow() {
      var pane = SwingUtilities.getAncestorOfClass(AgentPanel.class, AgentHeader.this);
      int width = (pane != null ? pane : AgentHeader.this).getWidth();
      return UIScale.unscale(width) < StudioTheme.px("agent-narrow-width");
    }

    private boolean names() {
      return agent.isVisible() && !narrow();
    }

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      var one = site.getPreferredSize();
      if (!names()) return one;
      var two = agent.getPreferredSize();
      return new Dimension(one.width + gap() + two.width, Math.max(one.height, two.height));
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
      return new Dimension(0, preferredLayoutSize(parent).height);
    }

    @Override
    public void layoutContainer(Container parent) {
      int width = parent.getWidth();
      int height = parent.getHeight();
      var one = site.getPreferredSize();
      var two = agent.getPreferredSize();
      boolean both = names() && one.width + gap() + two.width <= width;
      site.setBounds(0, 0, both ? one.width : width, height);
      agent.setBounds(both ? one.width + gap() : 0, 0, both ? two.width : 0, both ? height : 0);
    }
  }
}
