package org.assemblyengine.studio.workspace.engine;

import java.awt.Dimension;
import java.awt.GridLayout;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.text.View;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Chooses the banner an editor shows for the language server's state.
///
/// A ready server needs no banner. The other states each say what the editor can no longer trust
/// and what the user can do about it.
public final class ServerBanners {
  static final String SLOW_START_MESSAGE =
      "Design checks and the preview will appear when it is ready.";

  /// The finding code of a syntax error, which stops the server from binding any file.
  private static final String SYNTAX_FINDING = "AE1001";

  private static final String LOADING = "loading";
  private static final int VISIBLE_PAUSED_ROWS = 3;
  private static final int VISIBLE_STOPPED_ROWS = 5;

  private final LanguageServer lsp;
  private final Consumer<LanguageServer.Diagnostic> goTo;
  private final boolean recordedDemo;
  private final @Nullable LanguageStartup startup;
  private final @Nullable ActionContext actions;
  private long acknowledgedStart = -1;

  /// @param goTo moves the editor to a diagnostic, for the paused banner's link
  ServerBanners(
      LanguageServer lsp, Consumer<LanguageServer.Diagnostic> goTo, boolean recordedDemo) {
    this(lsp, goTo, recordedDemo, null);
  }

  /// @param startup what starts the service on its own, or null when nothing does
  ServerBanners(
      LanguageServer lsp,
      Consumer<LanguageServer.Diagnostic> goTo,
      boolean recordedDemo,
      @Nullable LanguageStartup startup) {
    this(lsp, goTo, recordedDemo, startup, null);
  }

  public ServerBanners(
      LanguageServer lsp,
      Consumer<LanguageServer.Diagnostic> goTo,
      boolean recordedDemo,
      @Nullable LanguageStartup startup,
      @Nullable ActionContext actions) {
    this.lsp = lsp;
    this.goTo = goTo;
    this.recordedDemo = recordedDemo;
    this.startup = startup;
    this.actions = actions;
  }

  public void keepWaiting() {
    acknowledgedStart = lsp.connectionGeneration();
  }

  /// The banner for the editor of `file` under the server's current state, or null when it needs
  /// none.
  public @Nullable JComponent bannerFor(Path file) {
    return switch (lsp.state()) {
      case READY -> null;
      case PAUSED -> paused(file);
      case RELOADING -> reloading();
      case STOPPED -> stopped();
      case UNAVAILABLE -> unavailable();
    };
  }

  /// What a service that is not connected says, which depends on why Studio did not start it.
  private JComponent unavailable() {
    // A phase comes from the startup, so below each one there is one to ask.
    var phase = startup == null ? null : startup.phase();
    if (phase == LanguageStartup.Phase.UNTRUSTED) {
      boolean world = Objects.requireNonNull(startup).isWorld();
      var trust =
          action(
              world ? "Trust this world…" : "Trust this site…",
              "language.trust",
              Objects.requireNonNull(startup)::trust);
      return new Banner(
          Banner.Kind.INFO,
          "The engine needs your permission.",
          world
              ? "Trust this world to check designs and show the preview."
              : "Trust this site to check designs and show the preview.",
          world
              ? "The engine can run code from the world’s components. Trust only worlds you know."
              : "The engine can run code from the site’s components. Trust only sites you know.",
          null,
          trust);
    }
    if (phase == LanguageStartup.Phase.SEARCHING) {
      var choose =
          action(
              "Choose engine…",
              "language.choose-engine",
              Objects.requireNonNull(startup)::chooseEngine);
      return new Banner(
          Banner.Kind.INFO,
          "Looking for the engine.",
          "Choose it now if you know where it is installed.",
          null,
          null,
          choose);
    }
    if (phase == LanguageStartup.Phase.NO_ENGINE) {
      var choose =
          action(
              "Choose engine…",
              "language.choose-engine",
              Objects.requireNonNull(startup)::chooseEngine);
      choose.setName("chooseEngine");
      return new Banner(
          Banner.Kind.INFO,
          "No engine found.",
          "Choose an engine to check designs and show the preview.",
          null,
          null,
          choose);
    }
    if (phase == LanguageStartup.Phase.RUNNING) {
      boolean starting = lsp instanceof LanguageServerSession session && session.connected();
      return new Banner(
          Banner.Kind.INFO,
          starting ? "The engine is starting." : "The engine is stopped.",
          starting
              ? "Design checks and the preview will appear when it is ready."
              : "Restart it to check designs and update the preview.",
          null,
          null,
          starting
              ? action("language.disconnect", lsp::close, Buttons.Role.SECONDARY)
              : action(
                  "language.restart",
                  Objects.requireNonNull(startup)::restart,
                  Buttons.Role.PRIMARY));
    }
    var choose =
        action(
            recordedDemo ? "Reset recorded demo" : "Choose engine…",
            recordedDemo ? "demo.ready" : "language.choose-engine",
            lsp::restart);
    return new Banner(
        Banner.Kind.INFO,
        "The engine is not running.",
        "Choose an engine to continue.",
        null,
        null,
        choose);
  }

  /// The banner for a paused server, or null in the file whose syntax finding caused the pause:
  /// that file already shows the finding where it is.
  private @Nullable JComponent paused(Path file) {
    var findings = lsp.diagnostics();
    // A broken kit no member names pauses nothing, so it is named only when no error in the design
    // explains the pause.
    boolean inDesign = findings.stream().anyMatch(SolveStanding::designError);
    var broken =
        findings.stream()
            .filter(d -> d.code().equals(SYNTAX_FINDING) && !(inDesign && SolveStanding.inKit(d)))
            .findFirst();
    if (broken.isEmpty() || broken.get().file().equals(file.toString())) {
      return null;
    }

    var diagnostic = broken.get();
    var name = Path.of(diagnostic.file()).getFileName().toString();
    var target = name + ":" + (diagnostic.line() + 1);
    var go = Buttons.secondary("Go to finding", Buttons.Height.COMPACT);
    go.setToolTipText("Go to " + target);
    go.getAccessibleContext().setAccessibleName("Go to " + target);
    go.addActionListener(e -> goTo.accept(diagnostic));

    return new Banner(
        Banner.Kind.WARN,
        recordedDemo ? "Recorded demo: design checks paused." : "Design checks paused.",
        name.endsWith(".aekit")
            ? "A kit file has a syntax finding."
            : "A design file has a syntax finding.",
        recordedDemo
            ? "These findings are recorded sample data and do not update from edits."
            : "Fix the syntax finding to check the whole design again.",
        detailsScroll(
            copyableText(
                diagnostic.file() + ":" + (diagnostic.line() + 1),
                "Finding location",
                "text-secondary",
                "code-small"),
            VISIBLE_PAUSED_ROWS,
            "findingLocationScroll"),
        go);
  }

  private @Nullable JComponent reloading() {
    // A live engine that is starting has no components to list, and an ordinary start needs no
    // banner: the status bar already says it is starting. Only a slow start asks for attention.
    if (!recordedDemo && lsp.reloads().isEmpty()) return slowStart();
    var rows = new StudioPanel(new GridLayout(0, 3, 0, StudioTheme.px("space-4")));
    rows.setOpaque(false);
    for (var reload : lsp.reloads()) {
      var loading = reload.state().equals(LOADING);
      var change =
          reload.from().equals(reload.to()) ? reload.to() : reload.from() + " → " + reload.to();
      rows.add(Ui.mono(reload.id(), "text-primary", 12f));
      rows.add(Ui.mono(change, "text-secondary", 12f));
      rows.add(
          Ui.small(
              loading ? "Loading" : "Unchanged, kept", loading ? "accent-text" : "text-muted"));
    }

    // No percentage is available; a recorded state must not imply active work.
    var bar = new JProgressBar(0, 100);
    bar.setIndeterminate(!recordedDemo);
    bar.setVisible(!recordedDemo);
    bar.getAccessibleContext().setAccessibleName("Reloading components");
    bar.setPreferredSize(new Dimension(10, 4));

    return new Banner(
        Banner.Kind.INFO,
        recordedDemo ? "Recorded demo: component reload." : "The engine is updating.",
        recordedDemo
            ? "This is a recorded state. No engine is updating."
            : startup != null && startup.isWorld()
                ? "Loading the world’s components to check your design."
                : "Loading the site’s components to check your design.",
        null,
        Ui.column(StudioTheme.px("space-8"), rows, bar),
        action(
            recordedDemo ? "Reset recorded demo" : Actions.get("language.restart").name(),
            recordedDemo ? "demo.ready" : "language.restart",
            lsp::restart));
  }

  private @Nullable JComponent slowStart() {
    if (!lsp.startingSlowly() || acknowledgedStart == lsp.connectionGeneration()) return null;
    return new Banner(
        Banner.Kind.WARN,
        DesignState.SLOW_ENGINE_START + ".",
        SLOW_START_MESSAGE,
        null,
        null,
        action("engine.keep-waiting", this::keepWaiting, Buttons.Role.PRIMARY),
        action("language.disconnect", lsp::close, Buttons.Role.SECONDARY));
  }

  private JComponent stopped() {
    var restart =
        action(
            recordedDemo ? "Reset recorded demo" : Actions.get("language.restart").name(),
            recordedDemo ? "demo.ready" : "language.restart",
            lsp::restart);
    if (lsp.exit().isEmpty()) {
      return new Banner(
          Banner.Kind.WARN,
          recordedDemo ? "Recorded demo: engine stopped." : "The engine stopped.",
          "Restart it to check designs and update the preview.",
          "No exit details are available. Your unsaved edits are still open.",
          null,
          restart);
    }
    var exit = lsp.exit().get();
    var failedStart = !recordedDemo && exit.status() < 0;
    var refusal = failedStart ? lsp.refusal().orElse(null) : null;
    if (refusal != null) return refused(exit, refusal, restart);
    var startFailure = failedStart ? lsp.notice().orElse(null) : null;

    return new Banner(
        Banner.Kind.ERROR,
        recordedDemo ? "Recorded demo: engine stopped." : "The engine stopped.",
        startFailure != null ? startFailure : "Exit status " + exit.status() + ".",
        recordedDemo
            ? "The exit details below are recorded samples. Reset restores the demo state; it starts no process."
            : "Design checks and the preview will not update until you restart the engine.",
        stoppedDetails(exit, startFailure == null),
        restart);
  }

  /// The engine's own reason, in full above the details, without advice to restart. The command to
  /// restart stays where starting again could change the answer.
  private Banner refused(
      LanguageServer.Exit exit, LanguageServer.Refusal refusal, JButton restart) {
    return new Banner(
        Banner.Kind.ERROR,
        "The engine didn’t start.",
        Html.escape(refusal.message()),
        "Design checks and the preview will not update.",
        stoppedDetails(exit, false),
        refusal.restartCanHelp() ? new JComponent[] {restart} : new JComponent[0]);
  }

  private JScrollPane stoppedDetails(LanguageServer.Exit exit, boolean withNotice) {
    var text = new StringBuilder();
    if (withNotice) lsp.notice().ifPresent(notice -> text.append(notice).append("\n\n"));
    if (!exit.stderr().isEmpty()) text.append(String.join("\n", exit.stderr())).append("\n\n");
    text.append(exit.command()).append(" · in ").append(exit.cwd());
    var area = copyableText(text.toString(), "Engine details", "text-secondary", "code-small");
    area.setRows(VISIBLE_STOPPED_ROWS);
    area.setColumns(1);
    return detailsScroll(area, VISIBLE_STOPPED_ROWS, "languageServiceDetailsScroll");
  }

  private JButton action(String id, Runnable standalone, Buttons.Role role) {
    return action(Actions.get(id).name(), id, standalone, role);
  }

  private JButton action(String title, String id, Runnable standalone) {
    return action(title, id, standalone, Buttons.Role.PRIMARY);
  }

  private JButton action(String title, String id, Runnable standalone, Buttons.Role role) {
    var button =
        role == Buttons.Role.PRIMARY
            ? Buttons.primary(title, Buttons.Height.COMPACT)
            : Buttons.secondary(title, Buttons.Height.COMPACT);
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> {
      if (actions != null) actions.run(id);
      else standalone.run();
    });
    return button;
  }

  private static JScrollPane detailsScroll(JTextArea area, int visibleRows, String name) {
    var scroll = new DetailsScrollPane(area, visibleRows);
    scroll.setName(name);
    scroll.setOpaque(false);
    scroll.setBorder(null);
    scroll.getViewport().setOpaque(false);
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
    scroll.getVerticalScrollBar().setUnitIncrement(area.getFontMetrics(area.getFont()).getHeight());
    return scroll;
  }

  private static JTextArea copyableText(
      String text, String accessibleName, String colorToken, String fontToken) {
    var area = new WrappingTextArea();
    area.setText(text);
    area.setName(accessibleName);
    area.setLineWrap(true);
    area.setWrapStyleWord(false);
    area.setEditable(false);
    area.setFocusable(true);
    area.setOpaque(true);
    int stroke = StudioTheme.px("stroke-hairline");
    int vertical = StudioTheme.px("space-8");
    int horizontal = StudioTheme.px("space-12");
    area.setBorder(
        BorderFactory.createCompoundBorder(
            Ui.line(stroke, stroke, stroke, stroke),
            Ui.pad(vertical, horizontal, vertical, horizontal)));
    area.setFont(StudioTheme.font(fontToken));
    area.getAccessibleContext().setAccessibleName(text);
    StudioTheme.fg(area, colorToken);
    StudioTheme.bg(area, "surface-editor");
    return area;
  }

  /// Measures selectable text against the width assigned to the banner's content column.
  private static final class WrappingTextArea extends JTextArea {
    @Override
    public Dimension getPreferredSize() {
      var preferred = super.getPreferredSize();
      int componentWidth = availableComponentWidth();
      int textWidth = componentWidth - getInsets().left - getInsets().right;
      if (textWidth <= 0 || getDocument().getLength() == 0) return preferred;

      var root = getUI().getRootView(this);
      root.setSize(textWidth, Float.MAX_VALUE);
      float height = root.getPreferredSpan(View.Y_AXIS);
      if (!Float.isFinite(height) || height <= 0) {
        return new Dimension(componentWidth, preferred.height);
      }

      var insets = getInsets();
      return new Dimension(componentWidth, (int) Math.ceil(height + insets.top + insets.bottom));
    }

    private int availableComponentWidth() {
      var parent = getParent();
      if (parent == null) return getWidth();
      var parentInsets = parent.getInsets();
      return parent.getWidth() - parentInsets.left - parentInsets.right;
    }
  }

  /// Keeps the stopped-state text readable without making its banner taller than the editor.
  private static final class DetailsScrollPane extends JScrollPane {
    private final int visibleRows;

    DetailsScrollPane(JTextArea text, int visibleRows) {
      super(text);
      this.visibleRows = visibleRows;
    }

    @Override
    public Dimension getPreferredSize() {
      var preferred = super.getPreferredSize();
      var parent = getParent();
      if (parent == null || parent.getWidth() <= 0) return preferred;

      int width = parent.getWidth();
      int lineHeight =
          getViewport().getView().getFontMetrics(getViewport().getView().getFont()).getHeight();
      return new Dimension(width, lineHeight * visibleRows);
    }
  }
}
