package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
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
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;

/// Lets the person choose whether to use textures in the 3D view before the fetch review.
final class AssetsStep implements WizardStep {
  private static final String WITHOUT_TEXTURES = "Continue without textures";

  private enum BuildState {
    IDLE,
    BUILDING,
    SKIP_WHEN_FINISHED
  }

  /// The pending check is separate from the selected archive. A failed or abandoned replacement
  /// leaves the previous checked choice in place.
  private record ArchiveCheck(Path path, String game) {}

  private record ArchiveRecall(String game) {}

  private final Journey journey;
  private final JPanel panel;
  private final JTextArea status = WizardStep.text("startAssetsStatus", "text-primary");
  private final JTextArea problem = WizardStep.text("startAssetsProblem", "danger-text");
  private final JPanel problemDetails = StartProblems.detailSlot();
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
  private String game;
  private Path archiveFolder;
  private ArchiveCheck check;
  private ArchiveRecall recall;
  private Function<String, Optional<Path>> readRememberedArchive;
  private BuildState buildState = BuildState.IDLE;
  private Invocation shown;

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
                    "Folder of the server's mods, if it has any",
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
            .folder(panel, "Choose the server's mods folder", "Use mods folder", parentOf(mods))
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

  private Path clientStart() {
    var chosen = parentOf(client);
    if (chosen != null) return chosen;
    var jar = localLauncherJar();
    return jar != null && Files.isDirectory(jar.getParent()) ? jar.getParent() : null;
  }

  private Path localLauncherJar() {
    return launcherJar(game, System.getProperty("os.name", ""), System.getenv("APPDATA"));
  }

  /// The client jar of `game` where the official launcher puts it on this system.
  ///
  /// @return the path, or null for a version the server reported that is not a plain version name,
  ///   such as one with `..` or a separator, which would name a path outside the versions folder
  static Path launcherJar(String game, String os, String appData) {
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

  private static Path parentOf(JTextField field) {
    var path = pathIn(field);
    return path == null ? null : path.getParent();
  }

  private static Path pathIn(JTextField field) {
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
    // Returning to the same game keeps the last checked choice. Reads from the previous visit
    // can already have posted their results, so retire them before the card accepts results again.
    check = null;
    recall = null;
    clearProblem();
    if (!journey.info.game().equals(game)) selectGame(journey.info.game());
    refreshCommand();
    showChoice();
  }

  private void selectGame(String version) {
    game = version;
    journey.archive = null;
    archiveFolder = null;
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
    if (recall != requested) return;
    recall = null;
    if (!panel.isVisible()) return;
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
    return journey.archive == null
        ? "No asset archive is selected for game version " + game + "."
        : "Selected for game version " + game + ": " + journey.archive;
  }

  private void showChoice() {
    status.setText(choiceStatus());
    boolean idle = ready();
    chooseExisting.setEnabled(idle);
    buildNew.setEnabled(idle);
    run.setEnabled(idle && form.isVisible() && shown != null);
    cancelCheck.setVisible(check != null);
    without.setVisible(buildState == BuildState.BUILDING || (idle && journey.archive != null));
    journey.changed.run();
  }

  private void clearProblem() {
    problem.setText("");
    StartProblems.showDetails(problemDetails, "startAssetsDetails", null);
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
          validateArchive(path);
        });
  }

  private void validateArchive(Path path) {
    if (journey.closed() || !panel.isVisible()) return;
    var requested = new ArchiveCheck(path, game);
    boolean moveFocus = chooseExisting.isFocusOwner();
    check = requested;
    clearProblem();
    showChoice();
    if (moveFocus) cancelCheck.requestFocusInWindow();
    journey.work(
        "studio-check-picked-assets",
        () -> {
          var archiveGame = GameAssets.archiveGame(path);
          journey.postIfOpen(() -> checked(requested, archiveGame));
        });
  }

  private void checked(ArchiveCheck requested, Optional<String> archiveGame) {
    // An older read cannot speak for a newer check, even when both name the same file.
    if (check != requested || !panel.isVisible()) return;
    if (archiveGame.filter(requested.game()::equals).isPresent()) {
      selectArchive(requested.path());
    } else {
      if (requested.path().equals(journey.archive)) journey.archive = null;
      problem.setText(
          archiveGame
              .map(version ->
                  "This archive is for game version " + version + ". Choose one for " + game + ".")
              .orElse(
                  "Studio could not read the game version from this asset archive."
                      + " Choose a compatible archive or build one."));
    }
    endCheck();
  }

  private void selectArchive(Path path) {
    journey.archive = path;
    archiveFolder = path.getParent();
    form.setVisible(false);
  }

  private void endCheck() {
    boolean restoreFocus = cancelCheck.isFocusOwner();
    check = null;
    showChoice();
    if (restoreFocus) chooseExisting.requestFocusInWindow();
  }

  private void refreshCommand() {
    shown = null;
    if (!form.isVisible()) return;
    var jar = pathIn(client);
    var folder = pathIn(mods);
    if (journey.engine == null) {
      command.show("Choose an engine to see the command.", "");
    } else if (client.getText().isBlank()) {
      command.show("Choose the client jar to see the command.", "");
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

  private void showBuildCommand(Path jar, Path folder) {
    try {
      shown =
          AssetsBuild.invocation(
              journey.engine, journey.siteFolder, game, jar, journey.games.built(game), folder);
    } catch (IllegalArgumentException invalid) {
      command.show("Studio could not prepare an asset build command for this site.", "");
      return;
    }
    var exact = CommandConfirmation.commands(List.of(shown));
    command.show(exact + "\n\nRuns in " + shown.directory(), exact);
  }

  private void runBuild() {
    var invocation = shown;
    if (invocation == null || !form.isVisible() || !ready()) return;
    clearProblem();
    var out = journey.games.built(game);
    try {
      Files.createDirectories(out.getParent());
    } catch (IOException unwritable) {
      problem.setText("Studio cannot make the folder " + out.getParent() + " for the archive.");
      return;
    }
    // The command can replace this file even if its result is later rejected.
    if (out.toAbsolutePath().normalize().equals(journey.archive)) journey.archive = null;
    var build = new AssetsBuild();
    buildState = BuildState.BUILDING;
    showChoice();
    journey.run(
        "Asset archive",
        invocation,
        build::cancel,
        listener -> build.run(invocation, listener),
        completion -> buildFinished(completion.acceptedOutcome(), out),
        null);
  }

  private void buildFinished(EngineOutcome<AssetsBuild.Built> outcome, Path out) {
    var finished = buildState;
    buildState = BuildState.IDLE;
    if (finished == BuildState.SKIP_WHEN_FINISHED) {
      finishChoice();
    } else if (outcome instanceof EngineOutcome.Done<AssetsBuild.Built>) {
      validateArchive(out);
    } else {
      problem.setText(StartProblems.describe(outcome));
      StartProblems.showDetails(
          problemDetails, "startAssetsDetails", StartProblems.details(outcome));
      showChoice();
    }
  }

  private void continueWithoutTextures() {
    if (journey.closed() || check != null || buildState == BuildState.SKIP_WHEN_FINISHED) return;
    journey.archive = null;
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
  public boolean ready() {
    return !journey.closed()
        && !journey.running()
        && check == null
        && buildState == BuildState.IDLE;
  }

  @Override
  public String nextLabel() {
    if (buildState != BuildState.IDLE) return "Building archive…";
    if (check != null) return "Checking archive…";
    return journey.archive == null ? WITHOUT_TEXTURES : "Use asset archive";
  }

  @Override
  public void next() {
    if (!ready()) return;
    if (journey.archive == null) continueWithoutTextures();
    else finishChoice();
  }

  void readRememberedArchiveWith(Function<String, Optional<Path>> read) {
    readRememberedArchive = read;
  }
}
