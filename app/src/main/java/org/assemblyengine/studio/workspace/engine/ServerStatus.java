package org.assemblyengine.studio.workspace.engine;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.nio.file.Path;
import java.util.Objects;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.EngineChoice;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.jspecify.annotations.Nullable;

/// An engine summary at the end of the status bar. Only states needing attention take a label.
public final class ServerStatus {
  public enum State {
    READY("", "text-secondary", "Ready", "success-text"),
    DEMO("", "text-secondary", null, null),
    STARTING("Starting engine", "accent-text", "Starting", "accent-text"),
    SLOW_START(DesignState.SLOW_ENGINE_START, "warning-text", "Starting slowly", "warning-text"),
    CHECKING("Checking design", "accent-text", "Ready", "success-text"),
    STOPPED("Engine stopped", "danger-text", "Stopped", "danger-text"),
    NO_ENGINE("No engine found", "warning-text", "No engine found", "warning-text"),
    UNTRUSTED("Site not trusted", "warning-text", "Site not trusted", "warning-text");

    final String label;
    final String token;
    public final EngineChoice.@Nullable State settingsState;

    State(
        String label,
        String token,
        @Nullable String settingsLabel,
        @Nullable String settingsToken) {
      this.label = label;
      this.token = token;
      // A stage gives Settings both a label and a color, or neither.
      settingsState =
          settingsLabel == null
              ? null
              : new EngineChoice.State(settingsLabel, Objects.requireNonNull(settingsToken));
    }
  }

  public record Inputs(
      String engine,
      @Nullable String executable,
      String snapshotSummary,
      @Nullable String snapshot,
      @Nullable String blockList,
      @Nullable Path archive,
      String lastCheck,
      int worldTiles) {}

  /// What the control and its popover say of the site's engine, read afresh each time it is shown.
  public interface Facts {
    State state();

    /// What the popover lists while the engine is ready.
    Inputs inputs();

    LanguageServer language();

    String siteName();

    EngineChoice engines();
  }

  private static final String WIDTH = "engine-popover-width";
  private static final String ACTION = "studio.actionId";
  private static final Buttons.Height COMPACT = Buttons.Height.COMPACT;
  private final ActionContext actions;
  private final JButton anchor = Buttons.quiet("", COMPACT);
  private final JPanel body = new StudioPanel(new BorderLayout());
  private final Popover popover = new Popover(WIDTH, body);
  private @Nullable State state;
  private @Nullable Frame frame;
  private @Nullable JLabel loadedTiles;
  private int shownTiles;
  private boolean restartCanHelp = true;

  private record Frame(
      State state,
      @Nullable Inputs inputs,
      @Nullable String file,
      LanguageServer.@Nullable Exit exit,
      String siteName,
      boolean findingEngine) {}

  public ServerStatus(ActionContext actions) {
    this.actions = actions;
    body.setOpaque(false);
    anchor.setName("engineStatus");
    anchor.putClientProperty(ACTION, "engine.details");
    anchor.setFont(StudioTheme.font("ui-small"));
    anchor.setHorizontalTextPosition(JButton.LEFT);
    anchor.addActionListener(event -> actions.run("engine.details"));
  }

  public JButton control() {
    return anchor;
  }

  public boolean isOpen() {
    return popover.isOpen();
  }

  public boolean showingWorldTiles() {
    return popover.isOpen() && frame != null && frame.state() == State.READY;
  }

  public void updateWorldTiles(int tiles) {
    if (tiles == shownTiles) return;
    shownTiles = tiles;
    var text = worldTilesText(tiles);
    // Only asked for while showingWorldTiles, and the ready popover made the label.
    var label = Objects.requireNonNull(loadedTiles);
    label.setText(text);
    label.setToolTipText(text);
    label.getAccessibleContext().setAccessibleName(text);
  }

  public void show(
      @Nullable Inputs inputs,
      @Nullable String file,
      LanguageServer.@Nullable Exit exit,
      String siteName,
      boolean searching) {
    if (!anchor.isShowing()) return;
    if (popover.isOpen()) {
      close();
      return;
    }
    // The window follows the engine's stage from its first status fill, before it can be asked.
    var shown = Objects.requireNonNull(state);
    var first = updateContent(new Frame(shown, inputs, file, exit, siteName, searching));
    popover.showAt(anchor, first);
  }

  public void close() {
    popover.dismiss();
  }

  /// Shows the engine's stage in the control, with the chosen engine's executable in its tooltip,
  /// and follows it in the popover when that is open.
  public void follow(Facts facts) {
    var next = facts.state();
    update(next);
    var name = anchor.getAccessibleContext().getAccessibleName();
    var engine = facts.engines().current().orElse(null);
    anchor.setToolTipText(engine == null ? name : name + ": " + engine.executable());
    if (!isOpen()) return;
    var lsp = facts.language();
    restartCanHelp = next != State.STOPPED || lsp.restartCanHelp();
    refresh(
        next == State.READY ? facts.inputs() : null,
        next == State.CHECKING ? checkingFile(lsp) : null,
        lsp.exit().orElse(null),
        facts.siteName(),
        facts.engines().searching());
  }

  /// Opens the popover on the engine's details, or closes it when it is open.
  public void showDetails(Facts facts) {
    var current = facts.state();
    var lsp = facts.language();
    restartCanHelp = current != State.STOPPED || lsp.restartCanHelp();
    show(
        current == State.READY ? facts.inputs() : null,
        current == State.CHECKING ? checkingFile(lsp) : null,
        lsp.exit().orElse(null),
        facts.siteName(),
        facts.engines().searching());
  }

  private String label(State state) {
    return state == State.UNTRUSTED && actions.worldWorkspace() ? "World not trusted" : state.label;
  }

  public void update(State next) {
    if (state == next) return;
    state = next;
    anchor.setText(label(next));
    anchor.setIcon(Icons.get("engine", StudioTheme.px("icon-sm"), next.token));
    StudioTheme.fg(anchor, next.token);
    var name = label(next).isEmpty() ? "Engine details" : label(next) + ": engine details";
    anchor.setToolTipText(name);
    anchor.getAccessibleContext().setAccessibleName(name);
  }

  public void refresh(
      @Nullable Inputs inputs,
      @Nullable String file,
      LanguageServer.@Nullable Exit exit,
      String siteName,
      boolean searching) {
    if (!popover.isOpen()) return;
    // An open popover was shown from a stage.
    var next = new Frame(Objects.requireNonNull(state), inputs, file, exit, siteName, searching);
    if (next.equals(frame)) return;
    var first = updateContent(next);
    popover.refit(anchor);
    if (first != null) SwingUtilities.invokeLater(first::requestFocusInWindow);
  }

  private @Nullable JButton updateContent(Frame next) {
    var focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    var id = focused instanceof JComponent component ? component.getClientProperty(ACTION) : null;
    var content =
        content(
            next.state(),
            next.inputs(),
            next.file(),
            next.exit(),
            next.siteName(),
            next.findingEngine());
    body.removeAll();
    body.add(content);
    frame = next;
    return firstButton(content, id);
  }

  private static @Nullable JButton firstButton(JComponent content, @Nullable Object id) {
    JButton fallback = null;
    for (var child : content.getComponents()) {
      if (!(child instanceof JComponent component)) continue;
      var button = child instanceof JButton found ? found : firstButton(component, id);
      if (button == null || !Buttons.acts(button)) continue;
      if (id != null && id.equals(button.getClientProperty(ACTION))) return button;
      if (fallback == null) fallback = button;
    }
    return fallback;
  }

  JComponent content(
      State state,
      @Nullable Inputs inputs,
      @Nullable String file,
      LanguageServer.@Nullable Exit exit,
      String siteName,
      boolean searching) {
    return switch (state) {
      // The facts are read for the stage being shown, so a ready one comes with them.
      case READY -> ready(Objects.requireNonNull(inputs));
      case DEMO ->
          statePanel(
              "Engine",
              icon("info", "text-secondary"),
              prose("This site uses recorded demo data. Open a local site to run the engine."),
              foot(action("Open site…", "file.open-site", Buttons.Role.PRIMARY)));
      case STARTING, SLOW_START, CHECKING -> waiting(state, file, searching);
      case STOPPED -> stopped(exit);
      case NO_ENGINE ->
          statePanel(
              label(state),
              icon("warning", state.token),
              prose(
                  actions.worldWorkspace()
                      ? "Choose an Assembly Engine folder or an ae executable to check and draw the assembly."
                      : "Choose an Assembly Engine folder or an ae executable to check and draw the site."),
              foot(
                  Box.createHorizontalGlue(),
                  action("Choose engine…", "language.choose-engine", Buttons.Role.PRIMARY)));
      case UNTRUSTED ->
          statePanel(
              label(state),
              icon("warning", state.token),
              prose(
                  (actions.worldWorkspace()
                          ? "The engine can run code from this world’s extensions. Start it only if you trust "
                          : "The engine can run code from this site’s extensions. Start it only if you trust ")
                      + siteName
                      + "."),
              foot(
                  Box.createHorizontalGlue(),
                  action("Review trust…", "language.trust", Buttons.Role.PRIMARY)));
    };
  }

  private JComponent ready(Inputs inputs) {
    var columns = new StudioPanel(new GridBagLayout());
    columns.setOpaque(false);
    fact(
        columns,
        0,
        "Installation",
        inputs.engine(),
        inputs.executable(),
        true,
        action("Change engine…", "language.choose-engine", Buttons.Role.QUIET));
    String snapshot = inputs.snapshotSummary();
    String dateSeparator = " · File modified ";
    int separator = snapshot.indexOf(dateSeparator);
    var undated = snapshot.startsWith("File modified ") ? inputs.snapshot() : null;
    boolean unscopedDate = undated != null;
    String snapshotName =
        separator >= 0
            ? snapshot.substring(0, separator)
            : undated != null ? CommandDefaults.shortId(undated) : snapshot;
    fact(
        columns,
        1,
        "World snapshot",
        snapshotName,
        inputs.snapshot(),
        unscopedDate,
        action(
            Actions.get("engine.change-snapshot").name(),
            "engine.change-snapshot",
            Buttons.Role.QUIET));
    if (separator >= 0) snapshotDate(columns, snapshot.substring(separator + " · ".length()));
    else if (unscopedDate) snapshotDate(columns, snapshot);
    fact(
        columns,
        3,
        "Block list",
        inputs.blockList() == null ? "None chosen" : CommandDefaults.shortId(inputs.blockList()),
        inputs.blockList(),
        true,
        action(
            Actions.get("engine.change-block-list").name(),
            "engine.change-block-list",
            Buttons.Role.QUIET));
    var archive = inputs.archive();
    fact(
        columns,
        4,
        "Asset archive",
        archive == null ? "None chosen" : archive.getFileName().toString(),
        archive == null ? null : archive.toString(),
        true,
        action("Change archive…", "scene.choose-assets", Buttons.Role.QUIET));
    fact(columns, 5, "Last check", inputs.lastCheck(), null, false, null);
    shownTiles = inputs.worldTiles();
    loadedTiles = fact(columns, 6, "World loaded", worldTilesText(shownTiles), null, false, null);
    return panel(
        Ui.heading("Engine"),
        columns,
        foot(
            action("language.restart", Buttons.Role.SECONDARY),
            action("language.disconnect", Buttons.Role.SECONDARY),
            Box.createHorizontalGlue(),
            action("engine.settings", Buttons.Role.QUIET)));
  }

  private static void snapshotDate(JPanel columns, String text) {
    var cell = new GridBagConstraints();
    cell.gridy = 2;
    cell.gridx = 1;
    cell.gridwidth = 2;
    cell.anchor = GridBagConstraints.LINE_START;
    cell.insets = new Insets(0, StudioTheme.px("space-8"), 0, 0);
    columns.add(Ui.small(text, "text-secondary"), cell);
  }

  private static String worldTilesText(int tiles) {
    return tiles == 0
        ? "No tiles in view"
        : tiles + (tiles == 1 ? " tile in view" : " tiles in view");
  }

  private JComponent waiting(State state, @Nullable String file, boolean searching) {
    var paragraph =
        switch (state) {
          case STARTING ->
              searching
                  ? "Looking for an Assembly Engine installation."
                  : "Waiting for the engine to respond.";
          case SLOW_START -> ServerBanners.SLOW_START_MESSAGE;
          default ->
              (file == null ? "Checking the design." : "Checking changes to " + file + ".")
                  + " The preview keeps the last checked design when one is available.";
        };
    int gap = StudioTheme.px("space-12");
    var text = Ui.column(gap, prose(paragraph), Progress.bar(state.label));
    var stop = action("language.disconnect", Buttons.Role.SECONDARY);
    var settings = action("engine.settings", Buttons.Role.QUIET);
    var footer =
        state == State.SLOW_START
            ? foot(action("engine.keep-waiting", Buttons.Role.PRIMARY), stop)
            : Buttons.acts(stop)
                ? foot(stop, Box.createHorizontalGlue(), settings)
                : foot(Box.createHorizontalGlue(), settings);
    return statePanel(state.label, Progress.spinner(state.label), text, footer);
  }

  private JComponent stopped(LanguageServer.@Nullable Exit exit) {
    var message =
        prose(
            exit == null
                ? "Start the engine to check designs and update the preview."
                : exit.status() < 0
                    ? "Studio couldn’t start the engine."
                    : "The engine process exited. Restart it to resume design checks.");
    var details =
        exit == null || exit.status() < 0
            ? message
            : Ui.column(
                StudioTheme.px("space-8"),
                message,
                Ui.small("Exit code: " + exit.status(), "text-secondary"));
    var footer = foot(action("engine.settings", Buttons.Role.QUIET), Box.createHorizontalGlue());
    if (restartCanHelp) footer.add(action("language.restart", Buttons.Role.PRIMARY));
    if (exit != null) footer.add(action("engine.output", Buttons.Role.QUIET), 0);
    return statePanel(State.STOPPED.label, icon("error", State.STOPPED.token), details, footer);
  }

  private static JPanel statePanel(
      String title, JComponent icon, JComponent content, JComponent footer) {
    return panel(Ui.row(StudioTheme.px("space-8"), icon, Ui.heading(title)), content, footer);
  }

  private static JPanel panel(JComponent heading, JComponent content, JComponent footer) {
    int pad = StudioTheme.px("space-16");
    var panel = Ui.column(pad, heading, content, footer);
    panel.setBorder(Ui.pad(pad, pad, pad, pad));
    return panel;
  }

  private static JPanel foot(Component... components) {
    var row = Ui.row(StudioTheme.px("space-6"), components);
    var size = row.getMaximumSize();
    size.height = row.getPreferredSize().height;
    row.setMaximumSize(size);
    return row;
  }

  private static JComponent icon(String icon, String token) {
    var label = Ui.small("", token);
    label.setIcon(Icons.get(icon, StudioTheme.px("icon-md"), token));
    return label;
  }

  private static Prose prose(String text) {
    var prose = Prose.small(text, "text-primary");
    prose.setFocusable(false);
    prose.setWidthHint(StudioTheme.px(WIDTH) - 2 * StudioTheme.px("space-16"));
    return prose;
  }

  private JButton action(String id, Buttons.Role role) {
    return action(Actions.get(id).name(), id, role);
  }

  private JButton action(String title, String id, Buttons.Role role) {
    var button =
        switch (role) {
          case PRIMARY -> Buttons.primary(title, COMPACT);
          case SECONDARY -> Buttons.secondary(title, COMPACT);
          case QUIET -> Buttons.quiet(title, COMPACT);
        };
    button.putClientProperty(ACTION, id);
    var reason = actions.unavailableReason(id);
    Buttons.block(button, reason);
    button.addActionListener(event -> {
      close();
      actions.run(id);
    });
    return button;
  }

  private static JLabel fact(
      JPanel panel,
      int row,
      String title,
      String text,
      @Nullable String full,
      boolean mono,
      @Nullable JButton change) {
    int gap = StudioTheme.px("space-8");
    var cell = new GridBagConstraints();
    cell.gridy = row;
    cell.anchor = GridBagConstraints.LINE_START;
    cell.insets = new Insets(row == 5 ? gap : 0, 0, 0, 0);
    panel.add(Ui.small(title, "text-secondary"), cell);
    cell.gridx = 1;
    cell.weightx = 1;
    cell.fill = GridBagConstraints.HORIZONTAL;
    cell.insets.left = gap;
    var value = Ui.small(text, "text-primary");
    if (mono) value.setFont(StudioTheme.font("code-small"));
    value.setMinimumSize(new Dimension(0, value.getPreferredSize().height));
    value.setToolTipText(full == null ? text : full);
    value.getAccessibleContext().setAccessibleName(text + (full == null ? "" : ": " + full));
    panel.add(value, cell);
    if (change != null) {
      cell.gridx = 2;
      cell.weightx = 0;
      cell.fill = GridBagConstraints.NONE;
      panel.add(change, cell);
    }
    return value;
  }

  public static State state(
      LanguageServer lsp, boolean demo, LanguageStartup.@Nullable Phase phase) {
    if (demo) return State.DEMO;
    if (phase == LanguageStartup.Phase.UNTRUSTED) return State.UNTRUSTED;
    if (phase == LanguageStartup.Phase.NO_ENGINE) return State.NO_ENGINE;
    if (phase == LanguageStartup.Phase.SEARCHING) return State.STARTING;
    return switch (lsp.state()) {
      case RELOADING -> lsp.startingSlowly() ? State.SLOW_START : State.STARTING;
      case UNAVAILABLE ->
          lsp instanceof LanguageServerSession session && session.connected()
              ? State.STARTING
              : State.STOPPED;
      case STOPPED -> State.STOPPED;
      case READY, PAUSED -> lsp.checkingDesign() ? State.CHECKING : State.READY;
    };
  }

  public static @Nullable String checkingFile(LanguageServer lsp) {
    var drawn = lsp.elementVersions();
    return lsp.fileVersions().entrySet().stream()
        .filter(entry -> !entry.getValue().equals(drawn.get(entry.getKey())))
        .map(entry -> Path.of(entry.getKey()).getFileName().toString())
        .findFirst()
        .orElse(null);
  }

  public static DialogScaffold output(LanguageServer.Exit exit) {
    var dialog = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    if (exit.stderr().isEmpty()) return dialog.heading("The engine did not record any output.");
    dialog.heading("Studio saved this output from the engine.");
    var output = Prose.mono(String.join("\n", exit.stderr()), "text-primary");
    output.setName("engineOutput");
    output.getAccessibleContext().setAccessibleName("Engine output");
    return dialog.body(output);
  }

  public static String lastCheck(LanguageServer lsp) {
    var facts = DesignState.withKitErrors(DesignState.site(lsp, false), lsp.diagnostics());
    return new DesignState(facts).lastCheck(lsp.elements().size(), lsp.designCurrent());
  }

  public static @Nullable String selector(LanguageContext.@Nullable Input input) {
    return input == null ? null : input.selector();
  }
}
