package org.assemblyengine.studio.workspace.setup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.cli.AssetsBuild;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.DetailSlot;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.command.GameAssets.BuildOutput;
import org.jspecify.annotations.Nullable;

/// Lets the person choose whether to use textures in the 3D view before the fetch review.
final class AssetsStep implements WizardStep {
  private static final String WITHOUT_TEXTURES = "Continue without textures";

  private enum Choice {
    UNDECIDED,
    SELECTED,
    SKIPPED
  }

  private enum BuildState {
    IDLE,
    BUILDING,
    SKIP_WHEN_FINISHED
  }

  /// The pending check is separate from the selected archive. A failed or abandoned replacement
  /// leaves the previous checked choice in place.
  private record ArchiveCheck(Path path, String game) {}

  private record ArchiveRecall(String game) {}

  private record ReviewedBuild(Invocation invocation, BuildOutput output) {}

  private final Journey journey;
  private final JPanel panel;
  private final JTextArea status = WizardStep.text("startAssetsStatus", "text-primary");
  private final JTextArea problem = WizardStep.text("startAssetsProblem", "danger-text");
  private final JPanel problemDetails = DetailSlot.create();
  private final JButton chooseExisting = Buttons.secondary("Choose archive…");
  private final JButton buildNew = Buttons.secondary("Build archive…");
  private final JButton without = Buttons.secondary(WITHOUT_TEXTURES);
  private final JButton cancelCheck = Buttons.secondary("Cancel archive check");
  private final JPanel form;
  private final JTextField client = WizardStep.field("startAssetsClient", 36, "Client jar");
  private final JTextField mods = WizardStep.field("startAssetsMods", 36, "Mods folder");
  private final JTextArea clientHint = WizardStep.text("startAssetsClientHint", "text-secondary");
  private final CommandBlock command = new CommandBlock("startAssets");
  private final JButton run = Buttons.secondary("Run ae assets build");
  private @Nullable String game;
  private Choice choice = Choice.UNDECIDED;
  private @Nullable Path archiveFolder;
  private @Nullable ArchiveCheck check;
  private @Nullable ArchiveRecall recall;
  private Function<String, Optional<Path>> readRememberedArchive;
  private BuildState buildState = BuildState.IDLE;
  private @Nullable BuildOutput draftOutput;
  private @Nullable ReviewedBuild shown;

  AssetsStep(Journey journey) {
    this.journey = journey;
    this.readRememberedArchive = journey.games::known;
    chooseExisting.setName("startAssetsChoose");
    buildNew.setName("startAssetsBuild");
    without.setName("startAssetsWithout");
    cancelCheck.setName("startAssetsCancelCheck");
    run.setName("startRunAssets");
    chooseExisting.addActionListener(e -> chooseArchive());
    without.addActionListener(e -> continueWithoutTextures());
    cancelCheck.addActionListener(e -> endCheck());
    run.addActionListener(e -> runBuild());
    var listener =
        new DocumentListener() {
          public void insertUpdate(DocumentEvent e) {
            refreshCommand();
          }

          public void removeUpdate(DocumentEvent e) {
            refreshCommand();
          }

          public void changedUpdate(DocumentEvent e) {
            refreshCommand();
          }
        };
    client.getDocument().addDocumentListener(listener);
    mods.getDocument().addDocumentListener(listener);

    var chooseClient = Buttons.secondary("Choose jar…");
    var chooseMods = Buttons.secondary("Choose folder…");
    form =
        WizardStep.page(
            Prose.small(
                "Studio reads the client jar of your own copy of the game. It does not fetch or"
                    + " ship one.",
                "text-secondary"),
            FormLayout.form()
                .field("Client jar of this game version", FormLayout.inline(client, chooseClient))
                .full(clientHint)
                .field(
                    "Folder of the server’s mods, if it has any",
                    FormLayout.inline(mods, chooseMods)),
            command,
            Ui.row(StudioTheme.px("space-8"), run, Box.createHorizontalGlue()));
    form.setVisible(false);
    panel =
        WizardStep.page(
            status,
            Ui.row(
                StudioTheme.px("space-8"),
                chooseExisting,
                buildNew,
                without,
                cancelCheck,
                Box.createHorizontalGlue()),
            problem,
            problemDetails,
            form);
    chooseClient.addActionListener(e ->
        journey
            .browser
            .file(panel, "Choose the client jar", "Use client jar", clientStart(), "jar")
            .ifPresent(path -> client.setText(path.toString())));
    chooseMods.addActionListener(e ->
        journey
            .browser
            .folder(panel, "Choose the server’s mods folder", "Use mods folder", parentOf(mods))
            .ifPresent(path -> mods.setText(path.toString())));
    buildNew.addActionListener(e -> openBuildForm());
  }

  private void openBuildForm() {
    if (!ready()) return;
    discardRecall();
    form.setVisible(true);
    var jar = localLauncherJar();
    clientHint.setText(
        jar == null
            ? ""
            : "The official launcher keeps it at " + jar + " once that version has been played.");
    refreshCommand();
    DialogScaffold.refit(form);
    client.requestFocusInWindow();
  }

  private @Nullable Path clientStart() {
    var chosen = parentOf(client);
    if (chosen != null) return chosen;
    var jar = localLauncherJar();
    var parent = jar == null ? null : jar.getParent();
    return parent != null && Files.isDirectory(parent) ? parent : null;
  }

  private @Nullable Path localLauncherJar() {
    return launcherJar(game, System.getProperty("os.name", ""), System.getenv("APPDATA"));
  }

  /// The client jar of `game` where the official launcher puts it on this system.
  ///
  /// @return the path, or null for a version the server reported that is not a plain version name,
  ///   such as one with `..` or a separator, which would name a path outside the versions folder
  static @Nullable Path launcherJar(@Nullable String game, String os, @Nullable String appData) {
    if (game == null || !game.matches("[A-Za-z0-9][A-Za-z0-9._+-]*") || game.contains(".."))
      return null;
    var home = Path.of(System.getProperty("user.home"));
    String name = os.toLowerCase(Locale.ROOT);
    Path root =
        name.startsWith("mac")
            ? home.resolve("Library/Application Support/minecraft")
            : name.startsWith("windows")
                ? (appData == null ? home.resolve("AppData/Roaming") : Path.of(appData))
                    .resolve(".minecraft")
                : home.resolve(".minecraft");
    return root.resolve("versions").resolve(game).resolve(game + ".jar");
  }

  private static @Nullable Path parentOf(JTextField field) {
    var path = pathIn(field);
    return path == null ? null : path.getParent();
  }

  private static @Nullable Path pathIn(JTextField field) {
    var text = field.getText().strip();
    if (text.isEmpty()) return null;
    try {
      return Path.of(text);
    } catch (InvalidPathException unreadable) {
      return null;
    }
  }

  @Override
  public String title() {
    return "Preview textures (optional)";
  }

  @Override
  public String explanation() {
    return "An asset archive adds textures to the 3D view. You can start with plain colors and add"
        + " textures later. Render needs a matching archive.";
  }

  @Override
  public JComponent panel() {
    return panel;
  }

  @Override
  public boolean showsRuns() {
    return true;
  }

  @Override
  public void enter() {
    // Results posted by the previous visit cannot settle the choice on this visit.
    var retired = recall;
    check = null;
    recall = null;
    clearProblem();
    // The wizard reaches this step only after the dimensions step has read the server.
    var version = Objects.requireNonNull(journey.info).game();
    if (!version.equals(game)) selectGame(version);
    else if (retired != null && choice == Choice.UNDECIDED) recallArchive(version);
    refreshCommand();
    showChoice();
  }

  private void selectGame(String version) {
    game = version;
    setChoice(Choice.UNDECIDED, null);
    archiveFolder = null;
    draftOutput = null;
    form.setVisible(false);
    var jar = localLauncherJar();
    client.setText(jar != null && Files.isRegularFile(jar) ? jar.toString() : "");
    mods.setText("");
    recallArchive(version);
  }

  private void recallArchive(String version) {
    var requested = new ArchiveRecall(version);
    recall = requested;
    var read = readRememberedArchive;
    journey.work(
        "studio-recall-assets",
        () -> {
          var found = read.apply(requested.game());
          journey.postIfOpen(() -> recalled(requested, found));
        });
  }

  private void recalled(ArchiveRecall requested, Optional<Path> found) {
    // Keep the request marked for replacement when its result arrives while the card is hidden.
    if (recall != requested || !panel.isVisible()) return;
    recall = null;
    found.ifPresent(this::selectArchive);
    showChoice();
  }

  private void discardRecall() {
    if (recall == null) return;
    recall = null;
    showChoice();
  }

  private String choiceStatus() {
    if (buildState == BuildState.SKIP_WHEN_FINISHED) {
      return "Waiting for the build to finish before continuing without textures.";
    }
    if (buildState == BuildState.BUILDING)
      return "Building the asset archive for game " + game + "…";
    if (check != null) return "Checking " + check.path().getFileName() + "…";
    if (recall != null) return "Looking for a saved asset archive for game version " + game + "…";
    return choice == Choice.SELECTED
        ? "Selected for game version " + game + ": " + journey.archive
        : "No asset archive is selected for game version " + game + ".";
  }

  private void showChoice() {
    status.setText(choiceStatus());
    boolean idle = ready();
    chooseExisting.setEnabled(idle);
    buildNew.setEnabled(idle);
    run.setEnabled(idle && form.isVisible() && shown != null);
    cancelCheck.setVisible(check != null);
    without.setVisible(buildState == BuildState.BUILDING || (idle && choice == Choice.SELECTED));
    journey.changed.run();
  }

  private void clearProblem() {
    problem.setText("");
    DetailSlot.show(problemDetails, "startAssetsDetails", null);
  }

  private void chooseArchive() {
    if (!ready()) return;
    // A chooser can keep dispatching events while it waits for a file.
    discardRecall();
    journey
        .browser
        .file(panel, "Choose the asset archive", "Check archive", archiveFolder, "zip")
        .ifPresent(path -> {
          archiveFolder = path.getParent();
          form.setVisible(false);
          validateArchive(path, null);
        });
  }

  private void validateArchive(Path path, @Nullable BuildOutput output) {
    if (journey.closed() || !panel.isVisible()) return;
    // Entering the step set the game, and only its own controls and builds ask for a check.
    var requested = new ArchiveCheck(path, Objects.requireNonNull(game));
    boolean moveFocus = chooseExisting.isFocusOwner();
    check = requested;
    clearProblem();
    showChoice();
    if (moveFocus) cancelCheck.requestFocusInWindow();
    journey.work(
        "studio-check-assets",
        () -> {
          var archiveGame = readArchiveGame(path, output);
          if (output != null && archiveGame.filter(requested.game()::equals).isEmpty())
            output.discard();
          journey.postIfOpen(() -> checked(requested, archiveGame));
        });
  }

  private static Optional<String> readArchiveGame(Path path, @Nullable BuildOutput output) {
    if (output != null && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
      return Optional.empty();
    return GameAssets.archiveGame(path);
  }

  private void checked(ArchiveCheck requested, Optional<String> archiveGame) {
    // An older read cannot speak for a newer check, even when both name the same file.
    if (check != requested || !panel.isVisible()) return;
    if (archiveGame.filter(requested.game()::equals).isPresent()) {
      selectArchive(requested.path());
    } else {
      if (requested.path().equals(journey.archive)) setChoice(Choice.UNDECIDED, null);
      problem.setText(
          archiveGame
              .map(version ->
                  "This archive is for game version " + version + ". Choose one for " + game + ".")
              .orElse(
                  "Studio couldn’t read the game version from this asset archive."
                      + " Choose a compatible archive or build one."));
    }
    endCheck();
  }

  private void selectArchive(Path path) {
    setChoice(Choice.SELECTED, path);
    archiveFolder = path.getParent();
    form.setVisible(false);
  }

  /// The path handed to Fetch is present only for a checked choice.
  private void setChoice(Choice next, @Nullable Path archive) {
    choice = next;
    journey.archive = archive;
  }

  private void endCheck() {
    boolean restoreFocus = cancelCheck.isFocusOwner();
    check = null;
    refreshCommand();
    showChoice();
    if (restoreFocus) chooseExisting.requestFocusInWindow();
  }

  private void refreshCommand() {
    if (buildState != BuildState.IDLE) return;
    shown = null;
    if (!form.isVisible()) return;
    var jar = pathIn(client);
    var folder = pathIn(mods);
    if (journey.engine == null) {
      command.show("Choose an engine first.", "");
    } else if (client.getText().isBlank()) {
      command.show("Choose the client jar first.", "");
    } else if (jar == null || !jar.isAbsolute()) {
      command.show("Enter the full path to the client jar or choose a file.", "");
    } else if (!mods.getText().isBlank() && (folder == null || !folder.isAbsolute())) {
      command.show(
          "Enter the full path to the mods folder, choose a folder, or leave it blank.", "");
    } else {
      showBuildCommand(jar, folder);
    }
    run.setEnabled(shown != null && ready());
  }

  private void showBuildCommand(Path jar, @Nullable Path folder) {
    try {
      if (draftOutput == null) draftOutput = journey.games.newBuildOutput();
      // The form shows only on this step, which follows making the site and reading its game.
      var invocation =
          AssetsBuild.invocation(
              Objects.requireNonNull(journey.engine),
              Objects.requireNonNull(journey.siteFolder),
              Objects.requireNonNull(game),
              jar,
              draftOutput.path(),
              folder);
      shown = new ReviewedBuild(invocation.inWorld(journey.infoWorld), draftOutput);
    } catch (IllegalArgumentException invalid) {
      command.show("Studio couldn’t prepare an asset build command for this world.", "");
      return;
    }
    var exact = CommandConfirmation.commands(List.of(shown.invocation()));
    command.show(exact + "\n\nRuns in " + shown.invocation().directory(), exact);
  }

  private void runBuild() {
    var reviewed = shown;
    if (reviewed == null || !form.isVisible() || !ready()) return;
    clearProblem();
    // Even a failed command may have written its output. A retry needs a new review and path.
    draftOutput = null;
    shown = null;
    var build = new AssetsBuild();
    buildState = BuildState.BUILDING;
    showChoice();
    journey.run(
        "Asset archive",
        reviewed.invocation(),
        build::cancel,
        listener -> buildArchive(reviewed, build, listener),
        completion -> buildFinished(completion, reviewed.output()),
        null);
  }

  private static EngineOutcome<AssetsBuild.Built> buildArchive(
      ReviewedBuild reviewed, AssetsBuild build, StreamingRunner.Listener listener) {
    var output = reviewed.output();
    try {
      output.reserve();
    } catch (IOException | SecurityException unwritable) {
      return new EngineOutcome.NotRun<>(
          "Studio couldn’t make the folder for the archive.", unwritable.toString());
    }
    var outcome = build.run(reviewed.invocation(), listener);
    // A NotRun outcome can include an unconfirmed stop, so leave its unpublished output alone.
    if (!(outcome instanceof EngineOutcome.Done<?> || outcome instanceof EngineOutcome.NotRun<?>))
      output.discard();
    return outcome;
  }

  private void buildFinished(
      Journey.CommandResult<AssetsBuild.Built> completion, BuildOutput output) {
    var finished = buildState;
    buildState = BuildState.IDLE;
    var outcome = completion.acceptedOutcome();
    if (finished != BuildState.SKIP_WHEN_FINISHED && outcome instanceof EngineOutcome.Done<?>) {
      validateArchive(output.path(), output);
      return;
    }
    if (completion.outcome() instanceof EngineOutcome.Done<?>)
      journey.work("studio-discard-assets", output::discard);
    if (finished == BuildState.SKIP_WHEN_FINISHED) {
      finishChoice();
    } else {
      problem.setText(StartProblems.describe(outcome));
      DetailSlot.show(problemDetails, "startAssetsDetails", StartProblems.details(outcome));
      refreshCommand();
      showChoice();
    }
  }

  private void continueWithoutTextures() {
    if (journey.closed() || check != null || buildState == BuildState.SKIP_WHEN_FINISHED) return;
    setChoice(Choice.SKIPPED, null);
    if (buildState == BuildState.BUILDING) {
      // The fetch review can open once Journey has delivered the build's final result.
      buildState = BuildState.SKIP_WHEN_FINISHED;
      form.setVisible(false);
      showChoice();
    } else {
      finishChoice();
    }
  }

  private void finishChoice() {
    recall = null;
    clearProblem();
    form.setVisible(false);
    journey.advance.run();
  }

  @Override
  public @Nullable String blocker() {
    if (check != null) return "Wait for the archive check to finish.";
    if (buildState != BuildState.IDLE) return "Wait for the archive build to finish.";
    return journey.running() ? StartFromServer.WAIT_FOR_COMMAND : null;
  }

  @Override
  public String nextLabel() {
    if (buildState != BuildState.IDLE) return "Building archive…";
    if (check != null) return "Checking archive…";
    return choice == Choice.SELECTED ? "Use asset archive" : WITHOUT_TEXTURES;
  }

  @Override
  public void next() {
    if (journey.closed() || !ready()) return;
    if (choice != Choice.SELECTED) continueWithoutTextures();
    else finishChoice();
  }

  void readRememberedArchiveWith(Function<String, Optional<Path>> read) {
    readRememberedArchive = read;
  }
}
