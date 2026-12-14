package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.DocumentFilter;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// A connection belongs to the workspace, so dismissing its settings keeps the server running.
///
/// The engine it starts is the workspace's engine, shown here read only. It is chosen in one place,
/// the Engine page of Settings, which a link here opens.
///
/// Studio starts `ae serve` with no snapshot or registry. The stored files it compiles against are
/// chosen here once it runs, and the context the service accepted is shown back.
///
/// Start is the primary button only while the engine is stopped. Once it is starting, ready or has
/// failed, Close is what Enter presses, and Stop and Restart sit beside it as secondary buttons.
final class LanguageConnectionPanel extends DialogScaffold {
  /// Where the engine is, as far as the buttons are concerned.
  enum Phase {
    STOPPED,
    STARTING,
    READY,
    FAILED
  }

  enum Input {
    WORLD_SNAPSHOT,
    BLOCK_LIST
  }

  private final Path site;
  private final LanguageServerSession session;
  private final WorkspaceEngine engines;
  private final AssetArchive assets;
  private final SiteTrust trust;
  private final ActionContext actions;
  private final JTextField archive = new JTextField();
  private final JButton clearArchive = Buttons.secondary("Remove asset archive");
  private final javax.swing.JLabel engineInUse = Ui.label("", "text-primary");
  private final JComboBox<Choice> snapshot = new JComboBox<>();
  private final JComboBox<Choice> registry = new JComboBox<>();
  private final CommandBlock engineCommand = new CommandBlock("engine");
  private final JPanel engineDetails = detailSlot();
  private final JPanel selectionDetails = detailSlot();
  private final Prose selectionStatus = Prose.small("", "text-secondary");
  // Hidden whole with its parts: a row of hidden parts still took a line and a gap in the form.
  private final FormLayout.Inline selectionRow;
  private final Prose storedStatus = Prose.small("", "text-secondary");
  private final JButton recoverSelection = Buttons.secondary("Retry");
  private final JPanel storedDetails = detailSlot();
  private final JButton retryChecks = Buttons.secondary("Retry");
  private final Prose status = Prose.small("Choose an engine in Settings.", "text-secondary");
  private final JButton connect = Buttons.primary(Actions.get("language.start").name());
  private final JButton disconnect = Buttons.secondary(Actions.get("language.disconnect").name());
  private final JButton restart = Buttons.secondary(Actions.get("language.restart").name());
  private final JButton setContext = Buttons.secondary("Use selected files");
  private final JButton refreshStored = Buttons.secondary("Refresh list");
  private final JButton fetchWorld = Buttons.secondary("Fetch world…");
  private final JButton trustSite = Buttons.secondary("Trust this site…");
  private final Prose contextStatus = Prose.small("", "text-secondary");
  private final FormLayout.Form contextControls;
  private final Prose startReason = Prose.small("", "text-secondary");
  private String executableProblem;
  private Engine previewedEngine;
  private long applyingInputsOn = -1;
  private boolean listingStored;
  private Throwable storedFailure;
  private final Runnable unsubscribe;
  private final Runnable unsubscribeEngine;
  private boolean closed;
  private final Runnable unsubscribeActions;
  private long contextRequest;
  private long storedRequest;
  private SelectionFailure contextFailure;
  private boolean storedListed;
  private List<StoredInputs.Stored> storedSnapshots = List.of();
  private Following following;

  private record SelectionFailure(
      LanguageContext.Change snapshot,
      LanguageContext.Change registry,
      Throwable cause,
      boolean restarted) {}

  /// The scene owns the per-site archive choice and persistence; settings only invokes its
  /// controls.
  record AssetArchive(Supplier<Optional<Path>> current, Runnable choose, Runnable clear) {}

  record SiteTrust(BooleanSupplier trusted, Runnable request) {}

  /// Which inputs keep a file the user chose for the site, and a way to let them follow the newest
  /// fetch again. Without it the choosers offer only files.
  ///
  /// @param chosen whether the world snapshot (true) or the block list (false) in use was chosen
  /// @param follow forgets the choice for the world snapshot, the block list or both
  /// @param choose sends the files the user chose here and remembers them for the site, so a file
  ///   Studio chose itself is never taken for one the user chose
  record Following(
      java.util.function.Predicate<Boolean> chosen,
      java.util.function.BiConsumer<Boolean, Boolean> follow,
      java.util.function.BiFunction<
              LanguageContext.Change,
              LanguageContext.Change,
              java.util.concurrent.CompletableFuture<LanguageContext>>
          choose,
      java.util.function.Supplier<String> rememberedSnapshot) {
    Following(
        java.util.function.Predicate<Boolean> chosen,
        java.util.function.BiConsumer<Boolean, Boolean> follow,
        java.util.function.BiFunction<
                LanguageContext.Change,
                LanguageContext.Change,
                java.util.concurrent.CompletableFuture<LanguageContext>>
            choose) {
      this(chosen, follow, choose, () -> null);
    }
  }

  /// One entry of a stored-file chooser: what the request does with the input, and its label.
  private record Choice(String label, LanguageContext.Change change, String details) {
    @Override
    public String toString() {
      return label;
    }
  }

  private static final Choice KEEP =
      new Choice("Keep current choice", LanguageContext.Change.KEEP, null);
  private static final Choice CLEAR = new Choice("None", LanguageContext.Change.CLEAR, null);
  // Not a change the engine is sent: Studio forgets the choice and picks the newest file itself.
  private static final Choice FOLLOW =
      new Choice(
          "Follow the newest fetch",
          LanguageContext.Change.KEEP,
          "Forget the file chosen for this site and use the newest saved one, now and after each"
              + " fetch.");

  /// Lets nothing into a document or out of it.
  private static final class Frozen extends DocumentFilter {
    @Override
    public void insertString(
        FilterBypass bypass, int offset, String text, AttributeSet attributes) {}

    @Override
    public void remove(FilterBypass bypass, int offset, int length) {}

    @Override
    public void replace(
        FilterBypass bypass, int offset, int length, String text, AttributeSet attributes) {}
  }

  LanguageConnectionPanel(
      Path site,
      LanguageServerSession session,
      WorkspaceEngine engines,
      AssetArchive assets,
      SiteTrust trust) {
    this(site, session, engines, assets, trust, null);
  }

  // A dialog this wide holds a path, two pickers and an archive in one column of stacked fields,
  // so the compact width is enough and the long paths wrap inside their own fields.
  LanguageConnectionPanel(
      Path site,
      LanguageServerSession session,
      WorkspaceEngine engines,
      AssetArchive assets,
      SiteTrust trust,
      ActionContext actions) {
    super(Width.COMPACT, Risk.ORDINARY);
    heading("Choose the engine and saved world data for this site.");
    this.site = site;
    this.session = session;
    this.engines = engines;
    this.assets = assets;
    this.trust = trust;
    this.actions = actions;
    var change = prepareEngineField();
    var chooseArchive = prepareArchiveField();
    prepareDetails();
    prepareIntroduction();

    selectionRow = FormLayout.inline(selectionStatus, recoverSelection);
    selectionRow.setName("languageSelectionRow");
    contextControls = savedFileFields();
    buildForm(change, chooseArchive);
    bindActions();

    unsubscribeActions =
        actions == null ? () -> {} : actions.onAvailabilityChanged(this::updateState);
    unsubscribe = session.onChange(() -> SwingUtilities.invokeLater(this::updateState));
    unsubscribeEngine = engines.onChange(this::engineChanged);
    updatePreview();
    listStored();
  }

  private JButton prepareEngineField() {
    engineInUse.setName("languageEngine");
    engineInUse.getAccessibleContext().setAccessibleName("Engine in use");
    var change = Buttons.secondary(Actions.get("engine.settings").name());
    change.putClientProperty("studio.actionId", "engine.settings");
    change.addActionListener(event -> changeInSettings());
    return change;
  }

  private JButton prepareArchiveField() {
    archive.setEditable(false);
    archive.setName("engineAssetArchive");
    archive.getAccessibleContext().setAccessibleName("Asset archive");
    var chooseArchive = Buttons.secondary("Choose asset archive…");
    chooseArchive.putClientProperty("studio.actionId", "scene.choose-assets");
    clearArchive.putClientProperty("studio.actionId", "scene.clear-assets");
    chooseArchive.addActionListener(event -> {
      assets.choose().run();
      updateArchive();
    });
    clearArchive.addActionListener(event -> {
      assets.clear().run();
      updateArchive();
    });
    updateArchive();
    return chooseArchive;
  }

  private void prepareDetails() {
    engineCommand.withDetails("Full arguments and environment");
    engineCommand.area().getAccessibleContext().setAccessibleName("Engine command");
    engineCommand.details().getAccessibleContext().setAccessibleName("Engine command preview");
    retryChecks.putClientProperty("studio.actionId", "language.retry-design-checks");
    retryChecks.addActionListener(event -> session.retryDesignChecks());
    recoverSelection.addActionListener(event -> recoverSelection());
  }

  private void recoverSelection() {
    var failure = selectionFailure();
    if (failure == null) return;
    var input = failedInput(failure);
    if (input != null) {
      focusInput("registry".equals(input) ? Input.BLOCK_LIST : Input.WORLD_SNAPSHOT);
    } else if (contextFailure != null) {
      retrySelection();
    } else {
      session.retrySavedInputs();
    }
  }

  private void prepareIntroduction() {
    intro(
        "The engine checks designs and builds the preview. It receives unsaved edits and "
            + "can run code from this site's extensions. Trust only engines and sites you know.");
    var about = introText();
    about.getAccessibleContext().setAccessibleName("About the engine");
    // Assistive tools set an area's text without asking whether it is editable, so the document
    // refuses every change as well.
    ((AbstractDocument) about.getDocument()).setDocumentFilter(new Frozen());
  }

  private FormLayout.Form savedFileFields() {
    snapshot.getAccessibleContext().setAccessibleName("World snapshot");
    registry.getAccessibleContext().setAccessibleName("Block list");
    fill(snapshot, List.of());
    fill(registry, List.of());
    // The filler keeps Use selected files aligned with the dialog's right edge.
    var filler = new StudioPanel();
    filler.setOpaque(false);
    return FormLayout.form()
        .field("World snapshot", snapshot)
        .field("Block list", registry)
        .full(FormLayout.inline(filler, setContext));
  }

  private void buildForm(JButton change, JButton chooseArchive) {
    fetchWorld.setVisible(actions != null);
    var form =
        FormLayout.form()
            .field("Engine in use", FormLayout.inline(engineInUse, change))
            .full(Ui.title("Design checks"))
            .full(contextStatus);
    form.full(FormLayout.inline(storedStatus, refreshStored))
        .full(storedDetails)
        .full(selectionRow)
        .full(selectionDetails);
    if (actions != null) form.full(Ui.row(0, fetchWorld));
    var archiveHelp =
        Prose.small(
            "Without an archive, 3D shows blocks in plain colors. Render needs an archive"
                + " for the game's version.",
            "text-secondary");
    archiveHelp.setName("engineAssetHelp");
    form.full(contextControls)
        .field("Asset archive (optional)", FormLayout.inline(archive, chooseArchive, clearArchive))
        .full(archiveHelp)
        .full(status)
        .full(Ui.row(0, retryChecks))
        .full(engineDetails)
        .full(engineCommand);
    startReason.setName("languageEngineStartReason");
    body(form);
    acknowledgement(startReason);
  }

  private void bindActions() {
    fetchWorld.putClientProperty("studio.actionId", "server.fetch-world");
    if (actions != null) fetchWorld.addActionListener(event -> actions.run("server.fetch-world"));
    trustSite.addActionListener(event -> {
      if (actions != null) actions.run("language.trust");
      else trust.request().run();
    });
    trustSite.putClientProperty("studio.actionId", "language.trust");
    secondary(disconnect, restart, trustSite);
    onDismiss(this::close);

    snapshot.addActionListener(event -> updateState());
    registry.addActionListener(event -> updateState());
    setContext.addActionListener(event -> chooseContext());
    refreshStored.addActionListener(event -> listStored());
    connect.putClientProperty("studio.actionId", "language.start");
    connect.addActionListener(event -> connect());
    disconnect.putClientProperty("studio.actionId", "language.disconnect");
    disconnect.addActionListener(event -> {
      if (actions != null) actions.run("language.disconnect");
      else session.disconnect();
    });
    restart.addActionListener(event -> {
      if (actions != null) actions.run("language.restart");
      else if (!trust.trusted().getAsBoolean()) trust.request().run();
      else if (session.connected()) session.restart();
      else connect();
    });
    restart.putClientProperty("studio.actionId", "language.restart");
    refreshStored.putClientProperty("studio.actionId", "language.refresh-saved-files");
  }

  private void updateArchive() {
    var selected = assets.current().get();
    String text = selected.map(Path::toString).orElse("None: untextured preview");
    archive.setText(text);
    archive.setToolTipText(text);
    archive.getAccessibleContext().setAccessibleDescription(text);
    clearArchive.setVisible(selected.isPresent());
    clearArchive.getAccessibleContext().setAccessibleName("Remove asset archive");
    clearArchive.setToolTipText(selected.isEmpty() ? "No asset archive is selected." : null);
    clearArchive.setEnabled(selected.isPresent());
    fit();
  }

  /// Offers the choice to follow the newest fetch, which the window's startup carries out.
  void following(Following following) {
    this.following = following;
    var snapshotChoice = snapshot.getSelectedItem();
    var registryChoice = registry.getSelectedItem();
    for (var chooser : List.of(snapshot, registry)) {
      var files = new java.util.ArrayList<Choice>();
      for (int i = 0; i < chooser.getItemCount(); i++)
        if (chooser.getItemAt(i).details() != null && chooser.getItemAt(i) != FOLLOW)
          files.add(chooser.getItemAt(i));
      chooser.removeAllItems();
      addFixed(chooser);
      files.forEach(chooser::addItem);
    }
    if (snapshotChoice != null) snapshot.setSelectedItem(snapshotChoice);
    if (registryChoice != null) registry.setSelectedItem(registryChoice);
    updateState();
  }

  private void addFixed(JComboBox<Choice> chooser) {
    chooser.addItem(KEEP);
    if (following != null) chooser.addItem(FOLLOW);
    chooser.addItem(CLEAR);
  }

  private void fill(JComboBox<Choice> chooser, List<StoredInputs.Stored> stored) {
    chooser.removeAllItems();
    addFixed(chooser);
    for (var file : stored) {
      var name = file.kind().equals("registry dump") ? "Block list" : "World snapshot";
      var label = name + " · " + ArtifactDate.fileTime(file.modified());
      if (file.kind().equals("manifest")) label += " (whole site)";
      chooser.addItem(
          new Choice(label, LanguageContext.Change.select(file.digest()), file.digest()));
    }
  }

  void refreshStored() {
    listStored();
  }

  void focusInput(Input input) {
    var field =
        switch (input) {
          case WORLD_SNAPSHOT -> snapshot;
          case BLOCK_LIST -> registry;
        };
    SwingUtilities.invokeLater(field::requestFocusInWindow);
  }

  /// Reads the site's store off the event thread. A result for a closed panel or an older request
  /// is dropped.
  private void listStored() {
    long request = ++storedRequest;
    listingStored = true;
    updateState();
    Thread.ofVirtual()
        .start(() -> {
          try {
            var found = StoredInputs.list(site);
            SwingUtilities.invokeLater(() -> finishStored(request, found, null));
          } catch (java.io.IOException | SecurityException unreadable) {
            SwingUtilities.invokeLater(() -> finishStored(request, null, unreadable));
          }
        });
  }

  private void finishStored(long request, StoredInputs found, Throwable failure) {
    if (closed || request != storedRequest) return;
    if (found != null) {
      var snapshotChoice = snapshot.getSelectedItem();
      var registryChoice = registry.getSelectedItem();
      storedSnapshots = found.snapshots();
      fill(
          snapshot,
          StoredInputs.choices(
              found.snapshots(),
              org.assemblyengine.studio.artifacts.SiteArtifacts.digest(
                  session.context().map(used -> selector(used.snapshot())).orElse(null)),
              following == null ? null : following.rememberedSnapshot().get()));
      fill(registry, found.registries());
      if (snapshotChoice != null) snapshot.setSelectedItem(snapshotChoice);
      if (registryChoice != null) registry.setSelectedItem(registryChoice);
    }
    listingStored = false;
    storedListed = found != null;
    storedFailure = failure;
    updateState();
  }

  private void chooseContext() {
    if (snapshot.getSelectedItem() == null || registry.getSelectedItem() == null) return;
    var snapshotChoice = (Choice) snapshot.getSelectedItem();
    var registryChoice = (Choice) registry.getSelectedItem();
    if (!canApplyInputs()) return;
    if (following != null && (snapshotChoice == FOLLOW || registryChoice == FOLLOW)) {
      following.follow().accept(snapshotChoice == FOLLOW, registryChoice == FOLLOW);
      if (snapshotChoice == FOLLOW) snapshot.setSelectedItem(KEEP);
      if (registryChoice == FOLLOW) registry.setSelectedItem(KEEP);
    }
    var snapshotChange = snapshotChoice.change();
    var registryChange = registryChoice.change();
    if (snapshotChange == LanguageContext.Change.KEEP
        && registryChange == LanguageContext.Change.KEEP) updateState();
    else chooseContext(snapshotChange, registryChange);
  }

  private void chooseContext(
      LanguageContext.Change snapshotChange, LanguageContext.Change registryChange) {
    if (!canApplyInputs()) return;
    long request = ++contextRequest;
    long connection = session.connectionGeneration();
    applyingInputsOn = connection;
    updateState();
    (following != null
            ? following.choose().apply(snapshotChange, registryChange)
            : session.setContext(snapshotChange, registryChange))
        .whenComplete((accepted, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (closed || request != contextRequest) return;
              applyingInputsOn = -1;
              if (connection != session.connectionGeneration()) {
                contextFailure =
                    new SelectionFailure(
                        snapshotChange,
                        registryChange,
                        failure == null
                            ? new IllegalStateException(
                                "Selection completed on a previous connection.")
                            : failure,
                        true);
              } else {
                contextFailure =
                    failure == null
                        ? null
                        : new SelectionFailure(snapshotChange, registryChange, failure, false);
              }
              if (contextFailure == null) {
                snapshot.setSelectedItem(KEEP);
                registry.setSelectedItem(KEEP);
              }
              updateState();
            }));
  }

  boolean canApplyInputs() {
    return !closed && EngineReadiness.accepts(session.state()) && applyingInputsOn < 0;
  }

  boolean canRetrySelection() {
    return contextFailure != null
        && failedInput(contextFailure.cause()) == null
        && canApplyInputs();
  }

  void retrySelection() {
    if (canRetrySelection()) chooseContext(contextFailure.snapshot(), contextFailure.registry());
  }

  boolean canRefreshStored() {
    return !closed && !listingStored;
  }

  boolean canStart() {
    return !closed && !session.connected() && executableProblem == null;
  }

  void startEngine() {
    if (canStart()) connect();
  }

  static String describe(Throwable failure) {
    var cause = unwrap(failure);
    if (cause instanceof ServeRefusal refusal) return refusal.describe();
    if (cause instanceof TimeoutException) return "The engine didn’t answer in time.";
    if (cause instanceof LiveLanguageServer.RequestFailure request) return request.getMessage();
    return "Studio couldn’t set the world snapshot or block list.";
  }

  static Throwable unwrap(Throwable failure) {
    while ((failure instanceof CompletionException
            || failure instanceof java.io.UncheckedIOException)
        && failure.getCause() != null) failure = failure.getCause();
    return failure;
  }

  static String failureDetails(Throwable failure) {
    var cause = unwrap(failure);
    if (cause instanceof ServeRefusal refusal) return refusal.details();
    if (cause instanceof LiveLanguageServer.RequestFailure request) return request.details();
    if (cause instanceof LiveLanguageServer.RequestTimeout timeout) return timeout.details();
    return cause.toString();
  }

  static String failedInput(Throwable failure) {
    return unwrap(failure) instanceof ServeRefusal refusal ? refusal.failedInput() : null;
  }

  static WorkspaceEngine.Problem savedInputProblem(Throwable failure) {
    var input = failedInput(failure);
    return new WorkspaceEngine.Problem(
        input == null
            ? "Studio couldn’t select the previous world snapshot or block list."
            : describe(failure),
        null,
        failureDetails(failure),
        switch (input) {
          case "snapshot" -> "engine.change-snapshot";
          case "registry" -> "engine.change-block-list";
          case null, default -> "language.retry-saved-files";
        },
        switch (input) {
          case "snapshot" -> Actions.get("engine.change-snapshot").name();
          case "registry" -> Actions.get("engine.change-block-list").name();
          case null, default -> "Retry";
        });
  }

  private Throwable selectionFailure() {
    return contextFailure != null
        ? contextFailure.cause()
        : session.savedInputFailure().orElse(null);
  }

  /// Settings is a sheet on the same window as this one, so this one goes first.
  private void changeInSettings() {
    dismiss();
    SwingUtilities.invokeLater(() -> {
      if (actions != null) actions.run("engine.settings");
      else engines.choose();
    });
  }

  /// Follows the engine chosen in Settings.
  private void engineChanged() {
    if (!closed) updatePreview();
  }

  /// The engine in use is the window's engine, which Settings chooses, and it is what Start runs.
  private void updatePreview() {
    previewedEngine = engines.current().orElse(null);
    executableProblem = previewedEngine == null ? "Choose an engine in Settings." : null;
    var text =
        previewedEngine == null ? "No engine chosen" : previewedEngine.executable().toString();
    engineInUse.setText(text);
    engineInUse.setToolTipText(previewedEngine == null ? null : text);
    engineInUse.getAccessibleContext().setAccessibleDescription(text);
    updateState();
  }

  private void connect() {
    Engine engine = previewedEngine;
    if (engine == null) return;
    // A trusted site starts the service with a new engine itself, so the dialog connects only when
    // that did not happen.
    long before = session.connectionGeneration();
    engines.use(engine);
    if (!trust.trusted().getAsBoolean()) {
      trust.request().run();
      return;
    }
    if (session.connectionGeneration() != before) return;
    session.connect(List.of(engine.executable().toString(), "serve"), site, engine.environment());
  }

  private void showCommand(boolean connected) {
    var runningCommand = session.command();
    Invocation invocation = null;
    if (connected && !runningCommand.isEmpty()) {
      var engine = new Engine(Path.of(runningCommand.getFirst()));
      invocation =
          new Invocation(
              engine.executable(), site, runningCommand.subList(1, runningCommand.size()), engine);
    } else if (previewedEngine != null) {
      invocation =
          new Invocation(previewedEngine.executable(), site, List.of("serve"), previewedEngine);
    }
    engineCommand.setVisible(invocation != null);
    if (invocation == null) {
      engineCommand.show("");
      return;
    }
    engineCommand.review(connected ? restart.getText() : connect.getText(), 1, 1);
    engineCommand.show(CommandConfirmation.commands(List.of(invocation)));
    engineCommand.area().getAccessibleContext().setAccessibleName("Engine command");
    var details = invocation.preview();
    if (!engineCommand.details().getText().equals(details)) engineCommand.setDetails(details);
  }

  private void updateState() {
    if (closed) return;
    boolean connected = session.connected();
    var state = session.state();
    updateConnectionActions(connected, state);
    updateSavedFiles(EngineReadiness.accepts(state));
    updateSelectionRecovery();
    updateEngineStatus(connected, state);
    showCommand(connected);
    showPhase(phase(connected, state));
    fit();
  }

  private void updateConnectionActions(boolean connected, LanguageServer.State state) {
    boolean canStop = connected && state != LanguageServer.State.STOPPED;
    disconnect.setVisible(canStop);
    unavailable(disconnect, canStop ? null : "The engine is not running.");
    boolean trusted = trust.trusted().getAsBoolean();
    String restartReason =
        !trusted
            ? "Trust this site before restarting the engine."
            : session.command().isEmpty() ? "Start the engine first." : null;
    restart.setVisible(connected && restartReason == null);
    unavailable(restart, restartReason);
    trustSite.setVisible(!trusted);
    if (actions != null) {
      var reason = actions.unavailableReason("server.fetch-world");
      fetchWorld.setEnabled(reason == null);
      fetchWorld.setToolTipText(reason);
    }
  }

  private void updateSavedFiles(boolean running) {
    String inputReason =
        !running
            ? "Start the engine to choose saved files."
            : applyingInputsOn >= 0 ? "Wait for the engine to accept the selected files." : null;
    contextControls.setVisible(running);
    unavailable(
        setContext,
        inputReason != null
            ? inputReason
            : hasInputChange() ? null : "Choose a world snapshot or block list to change.");
    refreshStored.setText(storedFailure != null ? "Retry" : "Refresh list");
    refreshStored.setVisible(running || storedFailure != null);
    unavailable(refreshStored, listingStored ? "Wait for the list to finish loading." : null);
    for (var chooser : List.of(snapshot, registry)) {
      chooser.setEnabled(inputReason == null);
      var choice = (Choice) chooser.getSelectedItem();
      chooser.setToolTipText(
          inputReason != null ? inputReason : choice == null ? null : choice.details());
    }
    say(contextStatus, inputReason != null && running ? inputReason : contextText(running));
    contextStatus.setVisible(storedFailure == null);
    say(storedStatus, storedFailure == null ? "" : "Studio couldn’t read the saved world files.");
    storedStatus.setVisible(storedFailure != null);
    showDetails(
        storedDetails,
        "savedWorldListDetails",
        storedFailure == null ? null : failureDetails(storedFailure));
  }

  private boolean hasInputChange() {
    var snapshotChoice = snapshot.getSelectedItem();
    var registryChoice = registry.getSelectedItem();
    return snapshotChoice != null
        && registryChoice != null
        && (snapshotChoice != KEEP || registryChoice != KEEP);
  }

  private void updateSelectionRecovery() {
    var failure = selectionFailure();
    if (failure == null) {
      selectionRow.setVisible(false);
      selectionStatus.setVisible(false);
      recoverSelection.setVisible(false);
      showDetails(selectionDetails, "savedWorldSelectionDetails", null);
    } else {
      var problem = savedInputProblem(failure);
      say(
          selectionStatus,
          contextFailure == null
              ? problem.headline()
              : contextFailure.restarted()
                  ? "The engine restarted before it could use the selected files."
                  : describe(failure));
      selectionRow.setVisible(true);
      selectionStatus.setVisible(true);
      showDetails(selectionDetails, "savedWorldSelectionDetails", problem.details());
      boolean chooseInput = failedInput(failure) != null;
      recoverSelection.setText(problem.actionLabel());
      recoverSelection.putClientProperty(
          "studio.actionId",
          chooseInput || contextFailure == null ? problem.actionId() : "language.retry-selection");
      recoverSelection.setVisible(true);
      recoverSelection.setEnabled(
          chooseInput
              ? canApplyInputs()
              : contextFailure != null ? canRetrySelection() : session.canRetrySavedInputs());
    }
  }

  private void updateEngineStatus(boolean connected, LanguageServer.State state) {
    retryChecks.setVisible(session.canRetryDesignChecks());
    var message = session.notice().orElseGet(() -> engineStatus(connected, state));
    say(status, message);
    status.setVisible(!message.isEmpty());
    unavailable(connect, executableProblem);
    say(startReason, executableProblem == null ? "" : executableProblem);
    startReason.setVisible(!connected && executableProblem != null);
    var engineOutput = session.exit().map(exit -> String.join("\n", exit.stderr())).orElse(null);
    showDetails(
        engineDetails, "engineProblemDetails", session.noticeDetails().orElse(engineOutput));
  }

  private String engineStatus(boolean connected, LanguageServer.State state) {
    if (!connected) return "The engine is stopped.";
    return switch (state) {
      case READY -> "";
      case PAUSED -> "Design checks are paused.";
      case RELOADING ->
          session.startingSlowly() ? DesignState.SLOW_ENGINE_START + "." : EngineReadiness.STARTING;
      case UNAVAILABLE -> EngineReadiness.STARTING;
      case STOPPED -> "The engine stopped.";
    };
  }

  private static void unavailable(JButton button, String reason) {
    button.setEnabled(reason == null);
    button.setToolTipText(reason);
  }

  static Phase phase(boolean connected, LanguageServer.State state) {
    if (!connected) return Phase.STOPPED;
    return switch (state) {
      case READY, PAUSED -> Phase.READY;
      case RELOADING, UNAVAILABLE -> Phase.STARTING;
      case STOPPED -> Phase.FAILED;
    };
  }

  /// Makes Start the primary button while the engine is stopped and takes it away otherwise, so
  /// that Enter presses Close once there is an engine to leave alone.
  void showPhase(Phase phase) {
    boolean stopped = phase == Phase.STOPPED;
    connect.setVisible(stopped);
    if (stopped && primaryButton() != connect) primary(connect);
    else if (!stopped && primaryButton() != null) primary((JButton) null);
    var root = SwingUtilities.getRootPane(this);
    if (root != null) root.setDefaultButton(defaultButton());
  }

  /// Sets a status paragraph and the name a screen reader reads for it.
  private static void say(Prose paragraph, String text) {
    paragraph.setText(text);
    paragraph.getAccessibleContext().setAccessibleName(text);
  }

  private String contextText(boolean running) {
    if (listingStored) return "Reading saved world files.";
    var accepted = session.context();
    contextStatus.setToolTipText(
        accepted
            .map(selection ->
                "World snapshot: "
                    + selector(selection.snapshot())
                    + "; block list: "
                    + selector(selection.registry()))
            .orElse(null));
    boolean noSelection = accepted.isEmpty() || accepted.get().empty();
    if (noSelection && nothingStored())
      return "This site has no saved world snapshot or block list.";
    if (!running)
      return "Design checks use a saved world snapshot and block list once the engine is ready.";
    if (noSelection)
      return "Choose a world snapshot or block list, then use the selected files for design checks.";
    var selection = accepted.get();
    String snapshotText =
        selection.snapshot() == null
            ? "No world snapshot chosen"
            : storedSnapshots.stream()
                .filter(file -> file.digest().equals(selection.snapshot().selector()))
                .findFirst()
                .map(file -> LanguageStartup.snapshotLabel(file.modified()))
                .orElse("World snapshot date unavailable");
    if (following == null)
      return snapshotText
          + (selection.registry() == null ? ". No block list chosen." : ". Block list chosen.");
    // Whether a later fetch changes what is used, which a choice made here decides.
    if (selection.snapshot() != null)
      snapshotText +=
          following.chosen().test(true) ? ", chosen for this site" : ", follows the newest fetch";
    return snapshotText
        + ". "
        + (selection.registry() == null
            ? "No block list chosen."
            : following.chosen().test(false)
                ? "Block list chosen for this site."
                : "Block list follows the newest fetch.");
  }

  private static JPanel detailSlot() {
    var slot = new StudioPanel(new java.awt.BorderLayout());
    slot.setOpaque(false);
    slot.setVisible(false);
    return slot;
  }

  private static void showDetails(JPanel slot, String name, String details) {
    if (java.util.Objects.equals(slot.getClientProperty("details"), details)) return;
    slot.putClientProperty("details", details);
    slot.removeAll();
    if (details != null && !details.isBlank()) slot.add(ProblemDetails.disclosure(name, details));
    slot.setVisible(slot.getComponentCount() != 0);
  }

  /// Whether the lists, once read, hold no stored file besides the two choices every list has.
  private boolean nothingStored() {
    int fixed = following == null ? 2 : 3;
    return storedListed && snapshot.getItemCount() == fixed && registry.getItemCount() == fixed;
  }

  private static String selector(LanguageContext.Input input) {
    return input == null ? "none" : input.selector();
  }

  void close() {
    if (closed) return;
    closed = true;
    contextRequest++;
    storedRequest++;
    unsubscribe.run();
    unsubscribeEngine.run();
    unsubscribeActions.run();
  }
}
