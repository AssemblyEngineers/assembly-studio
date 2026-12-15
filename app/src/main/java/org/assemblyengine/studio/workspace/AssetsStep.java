package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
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

/// Get the asset archive the 3D view draws blocks with.
///
/// The archive is built from the game's own client jar, which Studio never ships, so a version with
/// no archive on this machine needs one of two things from the person: build it with `ae assets
/// build`, shown first and run in the Run pane, or choose one that is already built. An archive
/// that is known for the version is offered and used as it stands.
final class AssetsStep implements WizardStep {
  private final Journey journey;
  private final JPanel panel;
  private final JTextArea status = WizardStep.text("startAssetsStatus", "text-primary");
  private final JTextArea problem = WizardStep.text("startAssetsProblem", "danger-text");
  private final JPanel problemDetails = StartProblems.detailSlot();
  private final JButton chooseExisting = Buttons.secondary("Choose an existing archive…");
  private final JButton buildNew = Buttons.secondary("Build one…");
  private final JButton without = Buttons.secondary("Continue without one");
  private final JPanel form;
  private final JTextField client = WizardStep.field("startAssetsClient", 36, "Client jar");
  private final JTextField mods = WizardStep.field("startAssetsMods", 36, "Mods folder");
  // Where the official launcher keeps the jar. A new builder had no idea where to look.
  private final JTextArea clientHint = WizardStep.text("startAssetsClientHint", "text-secondary");
  private final CommandBlock command = new CommandBlock("startAssets");
  private final JButton run = Buttons.secondary("Run ae assets build");
  private long archiveChoice;
  private boolean checkingArchive;
  private Invocation shown;

  AssetsStep(Journey journey) {
    this.journey = journey;
    chooseExisting.setName("startAssetsChoose");
    buildNew.setName("startAssetsBuild");
    without.setName("startAssetsWithout");
    run.setName("startRunAssets");
    chooseExisting.addActionListener(e -> chooseArchive());
    without.addActionListener(e -> {
      archiveChoice++;
      checkingArchive = false;
      journey.archive = null;
      journey.withoutArchive = true;
      problem.setText("");
      StartProblems.showDetails(problemDetails, "startAssetsDetails", null);
      hideBuildForm();
      showStatus();
    });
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
    buildNew.addActionListener(e -> {
      form.setVisible(true);
      suggestClient();
      refreshCommand();
      DialogScaffold.refit(form);
    });
  }

  private void hideBuildForm() {
    form.setVisible(false);
  }

  /// Names where the official launcher keeps this version's client jar. Nothing is filled in: the
  /// person chooses the jar, and the chooser opens in that folder when it is there.
  private void suggestClient() {
    var jar = launcherJar();
    clientHint.setText(
        jar == null
            ? ""
            : "The official launcher keeps it at " + jar + " once that version has been played.");
    clientHint.setVisible(jar != null);
  }

  private Path launcherJar() {
    var game = journey.info == null ? null : journey.info.game();
    if (game == null || game.isBlank()) return null;
    return launcherJar(game, System.getProperty("os.name", ""), System.getenv("APPDATA"));
  }

  private Path clientStart() {
    var chosen = parentOf(client);
    if (chosen != null) return chosen;
    var jar = launcherJar();
    return jar != null && Files.isDirectory(jar.getParent()) ? jar.getParent() : null;
  }

  /// The client jar of `game` where the official launcher puts it on this system.
  ///
  /// @return the path, or null for a version the server reported that is not a plain version name,
  ///   such as one with `..` or a separator, which would name a path outside the versions folder
  static Path launcherJar(String game, String os, String appData) {
    if (game == null || !game.matches("[A-Za-z0-9][A-Za-z0-9._+-]*") || game.contains(".."))
      return null;
    var home = Path.of(System.getProperty("user.home"));
    String name = os.toLowerCase(java.util.Locale.ROOT);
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
    try {
      var text = field.getText().strip();
      var path = text.isEmpty() ? null : Path.of(text);
      return path == null ? null : path.getParent();
    } catch (InvalidPathException unreadable) {
      return null;
    }
  }

  @Override
  public String title() {
    return "Get the asset archive";
  }

  @Override
  public String explanation() {
    return "Textures are optional for the 3D view. Without them, blocks appear in plain colors."
        + " Render needs an asset archive for the game version your server runs.";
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
    var game = journey.info.game();
    if (journey.archive == null && !journey.withoutArchive) {
      journey.games.known(game).ifPresent(known -> journey.archive = known);
    }
    if (client.getText().isEmpty()) guessClient(game);
    showStatus();
  }

  /// The client jar the game's launcher keeps, when it is where the launcher puts it.
  private void guessClient(String game) {
    var home = Path.of(System.getProperty("user.home", "/"));
    for (var folder :
        new Path[] {
          home.resolve("Library/Application Support/minecraft"),
          home.resolve(".minecraft"),
          home.resolve("AppData/Roaming/.minecraft")
        }) {
      var jar = folder.resolve("versions").resolve(game).resolve(game + ".jar");
      if (Files.isRegularFile(jar)) {
        client.setText(jar.toString());
        return;
      }
    }
  }

  private void showStatus() {
    var game = journey.info.game();
    if (journey.archive != null) {
      status.setText(
          "Studio will draw game version "
              + game
              + " with the asset archive "
              + journey.archive
              + ".");
    } else if (journey.withoutArchive) {
      status.setText(
          "You are going on without an asset archive. The 3D view draws blocks in plain colors"
              + " until you choose one, and Render asks for one because it draws textures.");
    } else {
      status.setText(
          "No asset archive is known for game version "
              + game
              + " on this machine. Build one, or"
              + " choose one you already have.");
    }
    run.setEnabled(shown != null && !journey.running());
    journey.changed.run();
  }

  private void chooseArchive() {
    if (journey.closed()) return;
    var start = journey.archive == null ? null : journey.archive.getParent();
    journey
        .browser
        .file(panel, "Choose the asset archive", "Use asset archive", start, "zip")
        .ifPresent(this::validateArchive);
  }

  private void validateArchive(Path path) {
    if (journey.closed()) return;
    long sequence = ++archiveChoice;
    var game = journey.info.game();
    checkingArchive = true;
    problem.setText("");
    status.setText("Checking the selected asset archive…");
    journey.changed.run();
    journey.work(
        "studio-check-picked-assets",
        () -> {
          var archiveGame = GameAssets.archiveGame(path);
          journey.postIfOpen(() -> {
            if (sequence != archiveChoice) return;
            checkingArchive = false;
            if (journey.info == null || !game.equals(journey.info.game())) {
              journey.changed.run();
              return;
            }
            if (archiveGame.filter(game::equals).isPresent()) {
              journey.archive = path;
              journey.withoutArchive = false;
            } else if (archiveGame.isPresent()) {
              problem.setText(
                  "This archive is for game version "
                      + archiveGame.get()
                      + ". Choose one for "
                      + game
                      + ".");
            } else {
              problem.setText(
                  "Studio could not read the game version from this asset archive."
                      + " Choose a compatible archive or build one.");
            }
            showStatus();
          });
        });
  }

  /// The build command for what the form holds, or null with the reason in `problem`.
  private Invocation invocation() {
    var engine = journey.engine;
    if (engine == null) return null;
    try {
      var jar = Path.of(client.getText().strip());
      if (client.getText().isBlank() || !jar.isAbsolute()) return null;
      var folder = mods.getText().isBlank() ? null : Path.of(mods.getText().strip());
      if (folder != null && !folder.isAbsolute()) return null;
      var out = journey.games.built(journey.info.game());
      return AssetsBuild.invocation(
          engine, journey.siteFolder, journey.info.game(), jar, out, folder);
    } catch (IllegalArgumentException unusable) {
      // A path that is not one, or an archive path the command refuses.
      return null;
    }
  }

  private void refreshCommand() {
    shown = invocation();
    if (shown == null) {
      command.show("Choose the client jar to see the command.", "");
    } else {
      var exact = CommandConfirmation.commands(java.util.List.of(shown));
      command.show(exact + "\n\nRuns in " + shown.directory(), exact);
    }
    run.setEnabled(shown != null && !journey.running());
  }

  /// Runs `ae assets build`, as the button does.
  void runBuild() {
    var invocation = shown;
    if (invocation == null || journey.closed() || journey.running()) return;
    long sequence = ++archiveChoice;
    checkingArchive = false;
    problem.setText("");
    StartProblems.showDetails(problemDetails, "startAssetsDetails", null);
    var out = journey.games.built(journey.info.game());
    try {
      Files.createDirectories(out.getParent());
    } catch (IOException unwritable) {
      problem.setText("Studio cannot make the folder " + out.getParent() + " for the archive.");
      return;
    }
    if (out.equals(journey.archive)) journey.archive = null;
    var build = new AssetsBuild();
    journey.run(
        "Asset archive",
        invocation,
        build::cancel,
        listener -> build.run(invocation, listener),
        completion -> {
          if (sequence == archiveChoice) finished(completion.acceptedOutcome(), out);
          else refreshCommand();
        },
        null);
    run.setEnabled(false);
  }

  private void finished(EngineOutcome<AssetsBuild.Built> outcome, Path out) {
    if (outcome instanceof EngineOutcome.Done<AssetsBuild.Built>) {
      problem.setText("");
      validateArchive(out);
    } else {
      problem.setText(StartProblems.describe(outcome));
      StartProblems.showDetails(
          problemDetails, "startAssetsDetails", StartProblems.details(outcome));
      showStatus();
    }
    refreshCommand();
  }

  @Override
  public boolean ready() {
    return !journey.running()
        && !checkingArchive
        && (journey.withoutArchive || journey.archive != null);
  }

  @Override
  public String nextLabel() {
    return journey.withoutArchive ? "Continue without textures" : "Use asset archive";
  }

  @Override
  public void next() {
    journey.advance.run();
  }
}
