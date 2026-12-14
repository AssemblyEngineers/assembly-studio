package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import javax.swing.JDialog;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.cli.AssetsBuild;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;

/// Per-window texture setup. All archive reads and builds run away from the event thread.
final class WorkspaceTextures {
  static final String BUILD = "studio.build-textures";
  private final WorkspaceView owner;
  private final LocalScene scene;
  private final Runnable stopArchiveListener;
  private final Supplier<Optional<Path>> chooser = this::choose;
  private boolean disposed;
  private long generation;
  private JDialog dialog;
  private AssetsBuild running;

  WorkspaceTextures(WorkspaceView owner) {
    this.owner = Objects.requireNonNull(owner);
    scene = owner.localScene();
    stopArchiveListener = scene == null ? () -> {} : scene.onArchiveChange(() -> generation++);
    owner
        .siteActions()
        .register(
            SiteAction.of(BUILD, "Build textures…", this::build)
                .inMenu("View")
                .availableWhen(this::unavailable));
    if (scene != null && owner.workspacePreferences() != null) scene.chooseWith(chooser);
  }

  private String unavailable() {
    if (disposed) return "This site is closed.";
    if (scene == null || owner.workspacePreferences() == null) return "Open a local site first.";
    if (owner.engines().current().isEmpty()) return "Choose an engine before building textures.";
    if (owner.blockListFile() == null) return "Choose a block list before building textures.";
    if (running != null) return "A texture build is already running.";
    return null;
  }

  /// A block-list path is only accepted in the engine's stored registry layout.
  record Target(Path registry, Path site, String selector) {
    static Target of(Path file) {
      if (file == null) return null;
      var path = file.toAbsolutePath().normalize();
      var registry = path.getParent();
      var ae = registry == null ? null : registry.getParent();
      var site = ae == null ? null : ae.getParent();
      var name = path.getFileName().toString();
      if (site == null
          || !registry.getFileName().toString().equals("registry")
          || !ae.getFileName().toString().equals(".ae")
          || !name.matches("[0-9a-f]{64}\\.json")) return null;
      return new Target(path, site, name.substring(0, 64));
    }

    Optional<String> game() {
      return GameAssets.registryGame(site, selector);
    }
  }

  record Registry(String game, String digest) {}

  static Registry registry(Target target) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      byte[] before;
      try (var input = Files.newInputStream(target.registry())) {
        input.transferTo(
            new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), digest));
        before = digest.digest();
      }
      var game = target.game().orElse(null);
      digest.reset();
      byte[] after;
      try (var input = Files.newInputStream(target.registry())) {
        input.transferTo(
            new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), digest));
        after = digest.digest();
      }
      if (game == null || !MessageDigest.isEqual(before, after)) return null;
      return new Registry(game, java.util.HexFormat.of().formatHex(after));
    } catch (IOException | java.security.NoSuchAlgorithmException | RuntimeException failure) {
      return null;
    }
  }

  static String archiveProblem(Path archive, String game) {
    if (game == null || game.isBlank())
      return "Choose a readable block list before choosing textures.";
    var found = GameAssets.archiveGame(archive);
    if (found.isEmpty())
      return "Studio couldn't read the game version from this archive. Choose a compatible archive.";
    if (!game.equals(found.get()))
      return "This archive is for game version " + found.get() + ". Choose one for " + game + ".";
    return null;
  }

  private Optional<Path> choose() {
    if (disposed || scene == null) return Optional.empty();
    var target = Target.of(owner.blockListFile());
    if (target == null) {
      owner.status(
          "Choose a block list before choosing textures. The 3D view can use plain colors.");
      return Optional.empty();
    }
    var before = scene.selectedArchive();
    var picked =
        FilePickers.file(owner, "Choose asset archive", "Use asset archive", target.site(), "zip");
    picked.ifPresent(path -> validateAndSelect(target, before, path));
    return Optional.empty();
  }

  private void validateAndSelect(Target target, Optional<Path> before, Path path) {
    long ticket = ++generation;
    owner.status("Checking the asset archive…");
    CompletableFuture.supplyAsync(
            () -> {
              var expected = registry(target);
              var problem = archiveProblem(path, expected == null ? null : expected.game());
              if (!Objects.equals(expected, registry(target)))
                return "The block list changed. Choose the archive again.";
              return problem;
            })
        .whenCompleteAsync(
            (problem, failure) -> {
              if (!current(ticket, target) || !before.equals(scene.selectedArchive())) return;
              if (failure != null || problem != null) {
                owner.status(
                    failure == null ? problem : "Studio couldn't check the asset archive.");
                return;
              }
              select(path);
            },
            SwingUtilities::invokeLater);
  }

  private boolean current(long ticket, Target target) {
    return !disposed
        && generation == ticket
        && scene == owner.localScene()
        && target.equals(Target.of(owner.blockListFile()));
  }

  private void select(Path path) {
    scene.chooseWith(() -> Optional.of(path));
    try {
      scene.chooseArchive();
    } finally {
      if (!disposed) scene.chooseWith(chooser);
    }
  }

  private void build() {
    if (unavailable() != null) {
      owner.status(unavailable());
      return;
    }
    if (dialog != null && dialog.isDisplayable()) {
      dialog.toFront();
      return;
    }
    var target = Target.of(owner.blockListFile());
    if (target == null) {
      owner.status("Choose a readable block list before building textures.");
      return;
    }
    var engine = owner.engines().current().orElseThrow();
    var before = scene.selectedArchive();
    long ticket = ++generation;
    owner.status("Reading the block list…");
    CompletableFuture.supplyAsync(() -> registry(target))
        .whenCompleteAsync(
            (state, failure) -> {
              if (!current(ticket, target)
                  || !engine.equals(owner.engines().current().orElse(null))) return;
              if (failure != null || state == null) {
                owner.status(
                    "Studio couldn't read the game version from the block list. Choose a readable block list and try again.");
                return;
              }
              showBuild(target, engine, state, before, ticket);
            },
            SwingUtilities::invokeLater);
  }

  private void showBuild(
      Target target, Engine engine, Registry state, Optional<Path> before, long ticket) {
    var game = state.game();
    var form = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    form.cancelByDefault();
    form.heading("Build textures for game version " + game);
    form.intro(
        "Choose the client jar from your own game. The build reads local files and does not contact the server.");
    var client = new JTextField(32);
    client.setName("texturesClient");
    var mods = new JTextField(32);
    mods.setName("texturesMods");
    var pickClient = Buttons.secondary("Choose jar…");
    var pickMods = Buttons.secondary("Choose folder…");
    pickClient.addActionListener(e ->
        FilePickers.file(owner, "Choose client jar", "Use client jar", null, "jar")
            .ifPresent(p -> client.setText(p.toString())));
    pickMods.addActionListener(e ->
        FilePickers.folder(owner, "Choose mods folder", "Use mods folder", null)
            .ifPresent(p -> mods.setText(p.toString())));
    var info =
        Prose.small("Studio will create a new archive in its settings folder.", "text-secondary");
    info.setName("texturesStatus");
    var block = new CommandBlock("textures").whole();
    form.body(
        FormLayout.form()
            .field("Client jar", FormLayout.inline(client, pickClient))
            .field("Mods folder (optional)", FormLayout.inline(mods, pickMods))
            .full(info));
    form.command(block);
    var run = form.primary("Build textures");
    run.setName("texturesBuild");
    run.setEnabled(false);
    final Invocation[] shown = {null};
    var root = owner.workspacePreferences().directory().resolve("asset-archives").toAbsolutePath();
    var output = root.resolve("textures-" + java.util.UUID.randomUUID()).resolve("assets.zip");
    Runnable refresh =
        () -> {
          shown[0] =
              invocation(engine, target.site(), game, client.getText(), mods.getText(), output);
          if (shown[0] == null) block.show("Choose the client jar to see the command.", "");
          else {
            var exact = CommandConfirmation.commands(java.util.List.of(shown[0]));
            block.show(exact + "\n\nRuns in " + target.site(), exact);
          }
          run.setEnabled(shown[0] != null && running == null);
        };
    var listener =
        new DocumentListener() {
          public void insertUpdate(DocumentEvent e) {
            refresh.run();
          }

          public void removeUpdate(DocumentEvent e) {
            refresh.run();
          }

          public void changedUpdate(DocumentEvent e) {
            refresh.run();
          }
        };
    client.getDocument().addDocumentListener(listener);
    mods.getDocument().addDocumentListener(listener);
    form.onDismiss(() -> {
      if (generation == ticket && running == null) generation++;
    });
    run.addActionListener(e -> {
      var invocation = shown[0];
      if (invocation == null
          || !current(ticket, target)
          || !engine.equals(owner.engines().current().orElse(null))
          || running != null) {
        info.setText("The site inputs or engine changed. Close and review the command again.");
        return;
      }
      run.setEnabled(false);
      client.setEnabled(false);
      mods.setEnabled(false);
      pickClient.setEnabled(false);
      pickMods.setEnabled(false);
      var build = new AssetsBuild();
      running = build;
      var entry = owner.runLog().start("Asset archive", invocation.preview(), build::cancel);
      info.setText("Building textures. You can close this window and follow progress in Run.");
      Thread.ofVirtual()
          .name("studio-workspace-textures")
          .start(() -> {
            EngineOutcome<AssetsBuild.Built> outcome;
            try {
              if (!state.equals(registry(target)))
                outcome =
                    new EngineOutcome.NotRun<>("The block list changed. Review the command again.");
              else {
                Files.createDirectories(root);
                Files.createDirectory(output.getParent());
                outcome = build.run(invocation, entry);
              }
            } catch (IOException failure) {
              outcome =
                  new EngineOutcome.NotRun<>(
                      "Studio couldn't create a folder for the archive.", failure.toString());
            } catch (RuntimeException error) {
              outcome =
                  new EngineOutcome.NotRun<>("The command could not start.", error.toString());
            }
            var result = outcome;
            String problem =
                result instanceof EngineOutcome.Done<AssetsBuild.Built>
                    ? (!state.equals(registry(target))
                        ? "The block list changed. Choose textures again."
                        : archiveProblem(output, game))
                    : StartProblems.describe(result);
            SwingUtilities.invokeLater(() -> {
              entry.settle("The texture build did not start.");
              running = null;
              if (disposed) return;
              boolean unchanged =
                  current(ticket, target)
                      && engine.equals(owner.engines().current().orElse(null))
                      && before.equals(scene.selectedArchive());
              String resultText = problem;
              if (problem == null) {
                if (unchanged) {
                  select(output);
                  resultText = "Textures are ready for the preview and renders.";
                } else
                  resultText =
                      "Saved textures to "
                          + output
                          + ". The site inputs changed, so your current textures were kept.";
              }
              if (!form.dismissed()) {
                info.setText(resultText);
                info.getAccessibleContext().setAccessibleName(resultText);
              } else if (unchanged) owner.status(resultText);
            });
          });
    });
    refresh.run();
    dialog = form.show(owner, "Build textures");
  }

  static Invocation invocation(
      Engine engine, Path site, String game, String client, String mods, Path output) {
    try {
      if (output == null || client.isBlank()) return null;
      var jar = Path.of(client.strip());
      var folder = mods.isBlank() ? null : Path.of(mods.strip());
      if (!jar.isAbsolute() || (folder != null && !folder.isAbsolute())) return null;
      return AssetsBuild.invocation(engine, site, game, jar, output, folder);
    } catch (IllegalArgumentException error) {
      return null;
    }
  }

  void dispose() {
    if (disposed) return;
    disposed = true;
    generation++;
    stopArchiveListener.run();
    if (running != null) running.cancel();
    if (dialog != null) dialog.dispose();
    owner.siteActions().remove(BUILD);
  }
}
