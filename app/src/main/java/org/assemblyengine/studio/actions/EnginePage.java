package org.assemblyengine.studio.actions;

import java.awt.BorderLayout;
import java.awt.Component;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineCheck;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The Engine page of Settings: which engine Studio runs, whether it works, and how to change it.
///
/// The page shows the engine's path and version and its state, which is "Ready" or the problem and
/// what to do about it. Choosing another engine, or taking the one Studio found, runs the check
/// again, so the state always belongs to the engine shown.
final class EnginePage {
  private EngineChoice engines;
  private ActionContext context;
  private final Component owner;
  private final int width;
  private final FormLayout.Form form = FormLayout.form();
  private final Prose path = Prose.mono("", "text-primary");
  private final Prose version = Prose.of("", "text-primary");
  private final Prose state = Prose.of("", "text-secondary");
  private final Prose fix = Prose.of("", "text-secondary");
  private final JPanel details = new StudioPanel(new BorderLayout());
  private final JButton choose = Buttons.secondary("Choose…");
  private final JButton retry = Buttons.link("Retry", Buttons.Height.COMPACT);
  private final JButton useFound =
      Buttons.link("Use the engine Studio found", Buttons.Height.COMPACT);
  private static final String DEFAULT_ENGINE = "language.use-default-engine";
  private final JButton useDefault =
      Buttons.link(Actions.get(DEFAULT_ENGINE).name(), Buttons.Height.COMPACT);
  private final Prose foundNote = Prose.small("", "text-secondary");
  private final Prose refusal = Prose.of("", "danger-text");
  private final Prose saveProblem = Prose.of("", "danger-text");
  private final JButton retrySave = Buttons.link("Retry", Buttons.Height.COMPACT);
  private final JComponent retryRow;
  private final JComponent saveRow;
  private @Nullable Runnable unsubscribe;
  private @Nullable Engine checked;
  private EngineCheck.@Nullable Result result;
  private long check;
  private Optional<Engine> found = Optional.empty();
  private boolean attached;
  private @Nullable String shownDetails;
  private Picker picker =
      (parent, start) ->
          FilePickers.file(parent, "Choose the ae program", "Use this engine", start);

  /// The native file panel, which a test replaces.
  interface Picker {
    Optional<Path> pick(Component owner, @Nullable Path start);
  }

  void picker(Picker picker) {
    this.picker = Objects.requireNonNull(picker);
  }

  /// @param owner the component the native file panel belongs to
  /// @param width the width of the page's column, for text that wraps
  EnginePage(EngineChoice engines, ActionContext context, Component owner, int width) {
    this.engines = Objects.requireNonNull(engines);
    this.context = Objects.requireNonNull(context);
    this.owner = owner;
    this.width = width;
    form.setWidthHint(width);
    name(path, "engineSettingsPath", "Engine path");
    name(version, "engineSettingsVersion", "Engine version");
    name(state, "engineSettingsState", "Engine state");
    name(fix, "engineSettingsFix", "What to do about it");
    name(foundNote, "engineSettingsFound", "Engine Studio found");
    name(refusal, "engineSettingsRefusal", "Engine not chosen");
    name(saveProblem, "engineSettingsSaveProblem", "Engine choice not saved");
    // Shown only once a choice is refused; empty, it would still hold a row of the form.
    refusal.setVisible(false);
    details.setOpaque(false);
    details.setName("engineSettingsDetails");
    choose.setName("engineSettingsChoose");
    choose.putClientProperty("studio.actionId", "language.choose-engine");
    choose.addActionListener(event -> choose());
    retry.setName("engineSettingsRetry");
    retry.getAccessibleContext().setAccessibleName("Retry checking the engine");
    retry.addActionListener(event -> recheck());
    useFound.setName("engineSettingsUseFound");
    useFound.addActionListener(event -> found.ifPresent(engines::use));
    useDefault.setName("engineSettingsUseDefault");
    useDefault.putClientProperty("studio.actionId", DEFAULT_ENGINE);
    useDefault.addActionListener(event -> {
      refusal.setVisible(false);
      MenuBars.dispatch(context, DEFAULT_ENGINE);
    });
    retrySave.setName("engineSettingsRetrySave");
    retrySave.getAccessibleContext().setAccessibleName("Retry saving the engine choice");
    retrySave.addActionListener(event -> {
      engines.retrySave();
      refresh();
    });

    int gap = StudioTheme.px("space-4");
    // Stacks rather than columns: a part that is hidden takes its gap with it, so the page's card
    // ends at the last line it shows instead of after a band of gaps left by hidden parts.
    retryRow = Ui.row(0, retry);
    var stateBox = Ui.stack(gap, state, fix, retryRow, details);
    var actions = Ui.row(StudioTheme.px("space-8"), choose, useDefault, useFound);
    saveRow = Ui.stack(gap, saveProblem, Ui.row(0, retrySave));
    form.field("Location", path)
        .field("Version", version)
        .field("State", stateBox)
        .full(actions)
        .full(foundNote)
        .full(refusal)
        .full(saveRow);
  }

  private static void name(Prose text, String name, String accessible) {
    text.setName(name);
    text.getAccessibleContext().setAccessibleName(accessible);
  }

  FormLayout.Form component() {
    return form;
  }

  /// Starts following the engine, and looks for the one Studio would find.
  void attach() {
    if (attached) return;
    attached = true;
    unsubscribe = engines.onChange(this::refresh);
    findInstalled();
    refresh();
  }

  void detach() {
    attached = false;
    check++;
    // Opening Settings again checks the engine again, since a file can change in between.
    checked = null;
    result = null;
    if (unsubscribe != null) {
      unsubscribe.run();
      unsubscribe = null;
    }
  }

  /// Follows another window's engine and actions, as when Settings is opened from a second window.
  void use(EngineChoice engines, ActionContext context) {
    if (engines == this.engines && context == this.context) return;
    boolean wasAttached = attached;
    detach();
    this.engines = Objects.requireNonNull(engines);
    this.context = Objects.requireNonNull(context);
    found = Optional.empty();
    if (wasAttached) attach();
  }

  private void findInstalled() {
    engines.findInstalled(installed -> {
      if (!attached) return;
      found = installed;
      refresh();
    });
  }

  /// Shows the engine as it is now, and checks it when it is not the one last checked.
  void refresh() {
    var engine = engines.current().orElse(null);
    boolean demo = context.demo();
    var unavailable =
        demo
            ? "The demo uses recorded replies and runs no engine."
            : context.unavailableReason("language.choose-engine");
    Buttons.block(choose, unavailable);
    refreshEngineState(engine, demo);
    refreshAlternatives(engine, demo, unavailable);
    refreshSaveProblem();
    repaintPage();
  }

  private void refreshEngineState(@Nullable Engine engine, boolean demo) {
    if (demo) {
      show(
          "Recorded engine replies",
          false,
          null,
          "This demo uses recorded engine replies. It runs no engine, so there is nothing to choose.",
          "text-secondary",
          null,
          null);
    } else if (engine == null) {
      showNoEngine();
    } else if (!engine.equals(checked)) {
      result = null;
      showChecking(engine);
      checkEngine(engine);
    } else if (result != null) {
      showResult(engine, result);
    } else {
      showChecking(engine);
    }
  }

  private void showNoEngine() {
    checked = null;
    result = null;
    check++;
    boolean searching = engines.searching();
    show(
        searching ? "Looking for the engine…" : "No engine chosen",
        false,
        null,
        searching ? "Looking for the engine…" : "No engine yet.",
        "text-secondary",
        searching ? null : "Choose the ae program of an installed engine.",
        null);
  }

  private void checkEngine(Engine engine) {
    // Only an attached page may run a check, and its result belongs to that engine and attachment.
    if (!attached) return;
    checked = engine;
    long mine = ++check;
    engines.check(
        engine,
        outcome -> {
          if (mine != check || !attached) return;
          result = outcome;
          showResult(engine, outcome);
          repaintPage();
        });
  }

  private void refreshAlternatives(
      @Nullable Engine engine, boolean demo, @Nullable String unavailable) {
    var foundNow = found.filter(candidate -> !candidate.equals(engine));
    boolean overridesDefault = !demo && engines.hasEngineOverride();
    SettingsDialog.setAvailability(context, DEFAULT_ENGINE, useDefault, overridesDefault);
    useFound.setVisible(!demo && !overridesDefault && foundNow.isPresent());
    Buttons.block(useFound, unavailable);
    var note =
        engines
            .defaultEngineProblem()
            .orElseGet(() ->
                foundNow
                    .map(candidate ->
                        (overridesDefault ? "Default engine: " : "Studio found an engine at ")
                            + candidate.executable()
                            + (overridesDefault ? "" : "."))
                    .orElse(null));
    foundNote.setVisible(!demo && note != null);
    if (note != null) setText(foundNote, note);
  }

  private void refreshSaveProblem() {
    var saved = engines.saveProblem();
    saveProblem.setVisible(saved.isPresent());
    retrySave.setVisible(saved.isPresent());
    saveRow.setVisible(saved.isPresent());
    saved.ifPresent(saveProblem::setText);
  }

  private void showChecking(Engine engine) {
    show(
        engine.executable().toString(),
        true,
        "Checking…",
        "Checking the engine…",
        "text-secondary",
        null,
        null);
  }

  private void showResult(Engine engine, EngineCheck.Result outcome) {
    var versionText = outcome.version() == null ? "Not reported by this engine" : outcome.version();
    if (outcome.ready()) {
      show(engine.executable().toString(), true, versionText, "Ready", "success-text", null, null);
    } else {
      show(
          engine.executable().toString(),
          true,
          versionText,
          // A check that is not ready says what is wrong.
          Objects.requireNonNull(outcome.problem()),
          "danger-text",
          outcome.fix(),
          outcome.details());
    }
  }

  private void show(
      String location,
      boolean exactLocation,
      @Nullable String versionText,
      String stateText,
      String stateToken,
      @Nullable String fixText,
      @Nullable String detailsText) {
    // A path is exact text, in the mono face; a sentence about there being none is not.
    path.setFont(StudioTheme.font(exactLocation ? "code-small" : "ui-body"));
    setText(path, location);
    version.setVisible(versionText != null);
    if (versionText != null) setText(version, versionText);
    // The executable check supplies the version, not the state of this workspace's process.
    var session = exactLocation ? engines.sessionState() : null;
    setText(state, session == null ? stateText : session.label());
    StudioTheme.fg(state, session == null ? stateToken : session.token());
    fix.setVisible(fixText != null);
    if (fixText != null) setText(fix, fixText);
    retry.setVisible(result != null && !result.ready());
    retryRow.setVisible(retry.isVisible());
    // The disclosure keeps its open or closed state while the same problem stays on show.
    if (!Objects.equals(detailsText, shownDetails)) {
      shownDetails = detailsText;
      details.removeAll();
      if (detailsText != null) {
        details.add(ProblemDetails.disclosure("engineSettingsProblem", detailsText));
      }
    }
    details.setVisible(detailsText != null);
  }

  private void setText(Prose text, String value) {
    text.setWidthHint(width);
    if (!text.getText().equals(value)) text.setText(value);
    text.getAccessibleContext().setAccessibleDescription(value);
  }

  private void repaintPage() {
    form.revalidate();
    form.repaint();
    DialogScaffold.refit(form);
  }

  private void recheck() {
    checked = null;
    refresh();
  }

  /// Opens the native panel at the current engine's folder and makes the answer the engine.
  private void choose() {
    var start = engines.current().map(engine -> engine.executable().getParent()).orElse(null);
    picker.pick(owner, start).ifPresent(this::use);
  }

  private void use(Path picked) {
    refusal.setVisible(false);
    var before = engines.current();
    engines.usePath(
        picked,
        why -> {
          if (why.isPresent()) {
            var current = engines.current();
            setText(
                refusal,
                why.get()
                    + (current.isPresent()
                        ? " Studio is still using " + current.get().executable() + "."
                        : " No engine is set."));
            refusal.setVisible(true);
          } else {
            // Choosing the engine already in use changes nothing to follow, so the check runs here.
            if (engines.current().equals(before)) recheck();
            findInstalled();
          }
          repaintPage();
        });
  }

  /// What the page says about the engine, for tests.
  String stateText() {
    return state.getText();
  }
}
