package org.assemblyengine.studio.workspace.setup;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineLocator;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.FileBrowser;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// The way from a server to a site on screen: a dialog of six steps that takes a person who has a
/// server and no site to their world in the 3D view.
///
/// The steps are choosing the server, naming the site (which lists it under the server and makes
/// it), choosing a dimension with `ae info`, choosing a region, getting the asset archive, and
/// fetching. Every command that reaches the server is shown before it runs and runs in the Run pane
/// beside the step. The only things Studio writes before the last step are the two that the person
/// confirms: the entry in `servers.json`, and the site's folder. When the fetch finishes, Studio
/// records the folder it made as trusted, so the site opens without asking.
///
/// The dialog is not tied to a window. It is given a function that opens a site, which it calls
/// when the person chooses to open the one they fetched.
public final class StartFromServer extends DialogScaffold {
  private static final String CARD_PREFIX = "step";
  private static final String TITLE = "New site from a server";

  /// Why a step cannot go on while one of its commands runs.
  static final String WAIT_FOR_COMMAND = "Wait for the command in the Run pane to finish.";

  private final Journey journey;
  private final SiteStep site;
  private final List<WizardStep> steps;
  private final CardLayout cards = new CardLayout();
  private final JPanel deck = new StudioPanel(cards);
  private final JPanel runs = new StudioPanel(new BorderLayout());
  private final JLabel runtime = Ui.small("", "text-secondary");
  private final JButton chooseRuntime = Buttons.secondary("Choose engine…");
  private final JButton back = Buttons.secondary("Back");
  private final JButton next;
  private int index = -1;
  private Runnable closeAction = () -> {};

  StartFromServer(Journey journey) {
    super(Width.WIDE, Risk.WORLD_OR_SERVER);
    this.journey = journey;
    this.site = new SiteStep(journey);
    var dimension = new DimensionStep(journey);
    this.steps =
        List.of(
            new ServerStep(journey),
            site,
            dimension,
            new RegionStep(journey),
            new AssetsStep(journey),
            new FetchStep(journey));
    setName("startFromServer");

    runtime.setName("startRuntime");
    chooseRuntime.setName("startChooseRuntime");
    closeLabel("Cancel").closeButton().setName("startCancel");
    back.setName("startBack");
    next = primary(steps.getFirst().nextLabel());
    next.setName("startNext");

    for (int i = 0; i < steps.size(); i++) {
      deck.add(steps.get(i).panel(), CARD_PREFIX + i);
    }
    deck.setOpaque(false);
    runs.setOpaque(false);
    runs.add(new RunPane(journey.log), BorderLayout.CENTER);
    runs.setVisible(false);
    var lower = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-12")));
    lower.setOpaque(false);
    lower.add(runs, BorderLayout.CENTER);
    lower.add(FormLayout.inline(runtime, chooseRuntime), BorderLayout.SOUTH);
    var middle = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-12")));
    middle.setOpaque(false);
    middle.add(deck, BorderLayout.CENTER);
    middle.add(lower, BorderLayout.SOUTH);
    body(middle);

    chooseRuntime.setVisible(false);
    chooseRuntime.addActionListener(e -> pickRuntime());
    back.addActionListener(e -> go(index - 1));
    next.addActionListener(e -> {
      if (!journey.closed()) steps.get(index).next();
    });
    secondary(back);
    onDismiss(this::close);

    journey.changed = this::refresh;
    journey.advance = () -> go(index + 1);
    journey.returnToDimension = () -> go(steps.indexOf(dimension));
    journey.onClose = this::finishClosing;
    journey.owner = this;
  }

  /// Opens the dialog over `parent`. It closes itself when the person cancels or opens the site.
  ///
  /// @param openSite called with the site's folder when the person chooses to open it
  public static JDialog show(
      @Nullable Component parent, StudioPreferences preferences, Consumer<Path> openSite) {
    return show(parent, preferences, new SiteCommandOwnership(), openSite);
  }

  /// Shares admission with the session so an active wizard command also blocks Quit.
  public static JDialog show(
      @Nullable Component parent,
      StudioPreferences preferences,
      SiteCommandOwnership ownership,
      Consumer<Path> openSite) {
    var journey =
        new Journey(
            preferences,
            ServerEditPanel::show,
            FileBrowser.CHOOSERS,
            () -> discover(preferences),
            openSite,
            ownership);
    var wizard = new StartFromServer(journey);
    wizard.closeAction =
        () -> {
          if (wizard.isDisplayable()) wizard.dismiss();
        };
    wizard.begin();
    return wizard.show(parent, TITLE);
  }

  /// Shows the first step and starts looking for the engine.
  void begin() {
    go(0);
    journey.searching = true;
    refresh();
    journey.work(
        "studio-start-runtime",
        () -> {
          Optional<Engine> found;
          try {
            found = journey.finder.get();
          } catch (RuntimeException failure) {
            found = Optional.empty();
          }
          var engine = found;
          journey.postIfOpen(() -> {
            journey.searching = false;
            if (engine.isPresent()) useEngine(engine.get());
            else refreshEngine();
          });
        });
  }

  /// The engine Studio runs, found as a workspace window finds it (see [EngineLocator]).
  static Optional<Engine> discover(StudioPreferences preferences) {
    return EngineLocator.locate(
        preferences.enginePath().orElse(null), preferences.runtimesDirectory());
  }

  private void pickRuntime() {
    if (journey.closed()) return;
    journey.browser.engine(this, "Choose the ae program").ifPresent(this::engineChosen);
  }

  private void engineChosen(Path chosen) {
    if (journey.closed()) return;
    chooseRuntime.setEnabled(false);
    runtime.setText("Checking the engine…");
    journey.work(
        "studio-start-picked-engine",
        () -> {
          try {
            var engine = WorkspaceEngine.resolvePickedEngine(chosen);
            journey.postIfOpen(() -> {
              chooseRuntime.setEnabled(true);
              useEngine(engine);
            });
          } catch (IllegalArgumentException invalid) {
            journey.postIfOpen(() -> {
              chooseRuntime.setEnabled(true);
              runtime.setText(invalid.getMessage());
            });
          }
        });
  }

  private void useEngine(Engine engine) {
    journey.engine = engine;
    try {
      journey.preferences.setEnginePath(engine.executable());
    } catch (IOException unsaved) {
      // The engine is used for this fetch; it is just not remembered.
    }
    refreshEngine();
  }

  private void refreshEngine() {
    if (journey.engine != null) {
      runtime.setText("Engine: " + journey.engine.name());
    } else if (journey.searching) {
      runtime.setText("Looking for the engine…");
    } else {
      runtime.setText("Studio found no engine. Choose the ae program.");
    }
    chooseRuntime.setVisible(journey.engine == null && !journey.searching);
    if (index >= 0) steps.get(index).enter();
    refresh();
  }

  private void go(int to) {
    if (journey.closed() || journey.running() || to < 0 || to >= steps.size()) return;
    index = to;
    var step = steps.get(to);
    cards.show(deck, CARD_PREFIX + to);
    heading(step.title() + " (" + (to + 1) + " of " + steps.size() + ").");
    intro(step.explanation());
    Objects.requireNonNull(introText()).setName("startStepExplanation");
    runs.setVisible(step.showsRuns());
    step.enter();
    refresh();
    fit();
  }

  /// Brings the buttons in line with the step shown and with whether a command is running.
  private void refresh() {
    if (journey.closed() || index < 0) return;
    var step = steps.get(index);
    boolean running = journey.running();
    next.setText(step.nextLabel());
    // Blocked, not disabled: a keyboard user reaches the button and hears why.
    Buttons.block(next, running ? WAIT_FOR_COMMAND : step.blocker());
    back.setEnabled(index > 0 && step.mayGoBack() && !running);
    boolean opens = index == steps.size() - 1 && next.getText().equals("Open the site");
    closeLabel(opens ? "Close" : "Cancel");
    revalidate();
    repaint();
  }

  /// Ends what is running, saves what the person asked to keep, and closes the dialog. Nothing is
  /// undone: the site and the entry in servers.json exist once they were confirmed.
  void close() {
    journey.close();
  }

  @Override
  public void removeNotify() {
    super.removeNotify();
    // Owner disposal removes the panel before Swing delivers the queued window-closed event.
    close();
  }

  private void finishClosing() {
    site.stopValidation();
    next.setEnabled(false);
    back.setEnabled(false);
    chooseRuntime.setEnabled(false);
    closeAction.run();
  }

  /// The step shown, from zero, for tests.
  int index() {
    return index;
  }

  Journey journey() {
    return journey;
  }

  WizardStep step(int at) {
    return steps.get(at);
  }

  /// Replaces what closing does, for a test with no dialog.
  void onClose(Runnable action) {
    closeAction = action;
  }
}
