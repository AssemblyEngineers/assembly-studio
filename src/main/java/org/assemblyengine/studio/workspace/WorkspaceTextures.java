package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import javax.swing.JButton;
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
import org.assemblyengine.studio.workspace.command.ArchiveSelection.BlockListGame;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.preview.SceneAssets;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.setup.StartProblems;
import org.jspecify.annotations.Nullable;

/// Per-window texture setup. All archive reads and builds run away from the event thread.
final class WorkspaceTextures {
  static final String BUILD = "studio.build-textures";
  private final WorkspaceView owner;
  private final @Nullable LocalScene scene;
  private final Runnable stopArchiveListener;
  private boolean disposed;
  private long generation;
  private @Nullable JDialog dialog;
  private @Nullable AssetsBuild running;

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
    if (scene != null && owner.workspacePreferences() != null) {
      scene.chooseWith(this::choose);
      scene.checkArchiveGameWith(this::gameCheck, owner::status);
    }
  }

  private @Nullable String unavailable() {
    if (disposed) return "This site is closed.";
    if (scene == null || owner.workspacePreferences() == null) return "Open a local site first.";
    if (owner.engines().current().isEmpty()) return "Choose an engine before building textures.";
    if (owner.blockListFile() == null) return "Choose a block list before building textures.";
    if (running != null) return "A texture build is already running.";
    return null;
  }

  /// A block-list path is only accepted in the engine's stored registry layout.
  record Target(Path registry, Path site, String selector) {
    static @Nullable Target of(@Nullable Path file) {
      if (file == null) return null;
      var path = file.toAbsolutePath().normalize();
      var registry = path.getParent();
      var ae = registry == null ? null : registry.getParent();
      var site = ae == null ? null : ae.getParent();
      var name = path.getFileName().toString();
      if (registry == null
          || ae == null
          || site == null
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

  private record BuildRequest(
      Target target, Engine engine, Registry registry, long archiveRevision, long ticket) {}

  static @Nullable Registry registry(Target target) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      byte[] before;
      try (var input = Files.newInputStream(target.registry())) {
        input.transferTo(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
        before = digest.digest();
      }
      var game = target.game().orElse(null);
      digest.reset();
      byte[] after;
      try (var input = Files.newInputStream(target.registry())) {
        input.transferTo(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
        after = digest.digest();
      }
      if (game == null || !MessageDigest.isEqual(before, after)) return null;
      return new Registry(game, HexFormat.of().formatHex(after));
    } catch (IOException | NoSuchAlgorithmException | RuntimeException failure) {
      return null;
    }
  }

  static @Nullable String archiveProblem(Path archive, @Nullable String game) {
    if (game == null || game.isBlank())
      return "Choose a readable block list before choosing textures.";
    var found = GameAssets.archiveGame(archive);
    if (found.isEmpty())
      return "Studio couldn’t read the game version from this archive. Choose a compatible archive.";
    if (!game.equals(found.get()))
      return "This archive is for game version " + found.get() + ". Choose one for " + game + ".";
    return null;
  }

  private SceneAssets.GameCheck gameCheck() {
    var target = Target.of(owner.blockListFile());
    return new SceneAssets.GameCheck(
        () -> readGame(target),
        () -> !disposed && Objects.equals(target, Target.of(owner.blockListFile())));
  }

  static BlockListGame readGame(@Nullable Target target) {
    if (target == null) return new BlockListGame(null, false);
    var expected = registry(target);
    return new BlockListGame(
        expected == null ? null : expected.game(), !Objects.equals(expected, registry(target)));
  }

  private Optional<Path> choose() {
    if (disposed || scene == null) return Optional.empty();
    var target = Target.of(owner.blockListFile());
    if (target == null) {
      owner.status(
          "Choose a block list before choosing textures. The 3D view can use plain colors.");
      return Optional.empty();
    }
    var picked =
        FilePickers.file(owner, "Choose asset archive", "Use asset archive", target.site(), "zip");
    if (disposed || picked.isEmpty()) return Optional.empty();
    if (!target.equals(Target.of(owner.blockListFile()))) {
      owner.status("The block list changed. Choose the archive again.");
      return Optional.empty();
    }
    return picked;
  }

  private boolean current(long ticket, Target target) {
    return !disposed
        && generation == ticket
        && scene == owner.localScene()
        && target.equals(Target.of(owner.blockListFile()));
  }

  private boolean current(long ticket, Target target, Engine engine) {
    return current(ticket, target) && engine.equals(owner.engines().current().orElse(null));
  }

  /// The site's preview. A build starts only where there is one.
  private LocalScene preview() {
    return Objects.requireNonNull(scene);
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
    long archiveRevision = preview().archiveChoices().revision();
    long ticket = ++generation;
    owner.status("Reading the block list…");
    CompletableFuture.supplyAsync(() -> registry(target))
        .whenCompleteAsync(
            (state, failure) -> {
              if (!current(ticket, target, engine)) return;
              if (failure != null || state == null) {
                owner.status(
                    "Studio couldn’t read the game version from the block list. Choose a readable block list and try again.");
                return;
              }
              var review =
                  new BuildDialog(new BuildRequest(target, engine, state, archiveRevision, ticket));
              dialog = review.form.show(owner, "Build textures");
            },
            SwingUtilities::invokeLater);
  }

  /// A review freezes the site inputs and destination. Only the shown command can be confirmed. The
  /// build can outlive this dialog, so its completion rechecks those inputs on the EDT.
  private final class BuildDialog {
    private final BuildRequest request;
    private final DialogScaffold form =
        new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    private final JTextField client = new JTextField(32);
    private final JTextField mods = new JTextField(32);
    private final JButton pickClient = Buttons.secondary("Choose jar…");
    private final JButton pickMods = Buttons.secondary("Choose folder…");
    private final Prose info =
        Prose.small("Studio will create a new archive in its settings folder.", "text-secondary");
    private final CommandBlock block = new CommandBlock("textures").whole();
    private final JButton run;
    private final Path archiveRoot;
    private final Path output;
    private @Nullable Invocation shown;

    BuildDialog(BuildRequest request) {
      this.request = request;
      form.cancelByDefault();
      form.heading("Build textures for game version " + request.registry().game());
      form.intro(
          "Choose the client jar from your own game. The build reads local files and does not contact the server.");
      client.setName("texturesClient");
      mods.setName("texturesMods");
      pickClient.addActionListener(e ->
          FilePickers.file(owner, "Choose client jar", "Use client jar", null, "jar")
              .ifPresent(p -> client.setText(p.toString())));
      pickMods.addActionListener(e ->
          FilePickers.folder(owner, "Choose mods folder", "Use mods folder", null)
              .ifPresent(p -> mods.setText(p.toString())));
      info.setName("texturesStatus");
      form.body(
          FormLayout.form()
              .field("Client jar", FormLayout.inline(client, pickClient))
              .field("Mods folder (optional)", FormLayout.inline(mods, pickMods))
              .full(info));
      form.command(block);
      run = form.primary("Build textures");
      run.setName("texturesBuild");
      run.setEnabled(false);
      // Build textures is unavailable in a workspace without settings.
      var preferences = Objects.requireNonNull(owner.workspacePreferences());
      archiveRoot = preferences.directory().resolve("asset-archives").toAbsolutePath();
      output = archiveRoot.resolve("textures-" + UUID.randomUUID()).resolve("assets.zip");
      watchInputs();
      form.onDismiss(() -> {
        if (generation == request.ticket() && running == null) generation++;
      });
      run.addActionListener(e -> confirm());
      refreshCommand();
    }

    private void watchInputs() {
      var listener =
          new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
              refreshCommand();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
              refreshCommand();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
              refreshCommand();
            }
          };
      client.getDocument().addDocumentListener(listener);
      mods.getDocument().addDocumentListener(listener);
    }

    private void refreshCommand() {
      var site = request.target().site();
      shown =
          invocation(
              request.engine(),
              site,
              request.registry().game(),
              client.getText(),
              mods.getText(),
              output);
      if (shown == null) block.show("Choose the client jar first.", "");
      else {
        var exact = CommandConfirmation.commands(List.of(shown));
        block.show(exact + "\n\nRuns in " + site, exact);
      }
      run.setEnabled(shown != null && running == null);
    }

    private void confirm() {
      var invocation = shown;
      if (invocation == null
          || !current(request.ticket(), request.target(), request.engine())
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
          .start(() -> runBuild(build, invocation, entry));
    }

    private void runBuild(AssetsBuild build, Invocation invocation, RunLog.Run entry) {
      var result = buildArchive(build, invocation, entry);
      String problem =
          result instanceof EngineOutcome.Done<AssetsBuild.Built>
              ? builtArchiveProblem()
              : StartProblems.describe(result);
      SwingUtilities.invokeLater(() -> finishBuild(entry, problem));
    }

    private EngineOutcome<AssetsBuild.Built> buildArchive(
        AssetsBuild build, Invocation invocation, RunLog.Run entry) {
      try {
        if (!request.registry().equals(registry(request.target())))
          return new EngineOutcome.NotRun<>("The block list changed. Review the command again.");
        Files.createDirectories(archiveRoot);
        Files.createDirectory(output.getParent());
        return build.run(invocation, entry);
      } catch (IOException failure) {
        return new EngineOutcome.NotRun<>(
            "Studio couldn’t create a folder for the archive.", failure.toString());
      } catch (RuntimeException error) {
        return new EngineOutcome.NotRun<>("The command could not start.", error.toString());
      }
    }

    private @Nullable String builtArchiveProblem() {
      if (!request.registry().equals(registry(request.target())))
        return "The block list changed. Choose textures again.";
      return archiveProblem(output, request.registry().game());
    }

    private void finishBuild(RunLog.Run entry, @Nullable String problem) {
      entry.settle("The texture build did not start.");
      running = null;
      if (disposed) return;
      boolean unchanged =
          current(request.ticket(), request.target(), request.engine())
              && request.archiveRevision() == preview().archiveChoices().revision();
      String resultText;
      if (problem != null) resultText = problem;
      else if (unchanged) {
        preview().chooseArchive(output);
        resultText = "Textures are ready for the preview and renders.";
      } else
        resultText =
            "Saved textures to "
                + output
                + ". The site inputs changed, so your current textures were kept.";
      if (!form.dismissed()) {
        info.setText(resultText);
        info.getAccessibleContext().setAccessibleName(resultText);
      } else if (unchanged) owner.status(resultText);
    }
  }

  static @Nullable Invocation invocation(
      Engine engine, Path site, String game, String client, String mods, @Nullable Path output) {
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
