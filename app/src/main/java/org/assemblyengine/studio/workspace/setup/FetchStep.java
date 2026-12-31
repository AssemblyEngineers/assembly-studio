package org.assemblyengine.studio.workspace.setup;

import static org.assemblyengine.studio.workspace.setup.StartProblems.SITE_FOLDER_CHANGED;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JTextArea;
import org.assemblyengine.studio.artifacts.WorldInspection.Assembly;
import org.assemblyengine.studio.artifacts.WorldInspection.Point;
import org.assemblyengine.studio.artifacts.WorldInspection.World;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.FetchRegistry;
import org.assemblyengine.studio.cli.FetchTiles;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.cli.WorldCreate;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.contracts.TileGrid;
import org.assemblyengine.studio.settings.StudioPreferences.SiteTrust;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.DetailSlot;
import org.assemblyengine.studio.workspace.command.ServerFileLocation;
import org.assemblyengine.studio.workspace.setup.Journey.FetchReview;
import org.assemblyengine.studio.workspace.setup.Journey.FetchedSnapshot;
import org.assemblyengine.studio.workspace.setup.Journey.ServerRead;
import org.assemblyengine.studio.workspace.setup.ReviewedDestination.Inspection;
import org.jspecify.annotations.Nullable;

/// Confirm the destination, region and exact commands together. Publish the world before fetching
/// into its store, then keep it available for retry even if the fetch is interrupted.
final class FetchStep implements WizardStep {
  private final Journey journey;
  private final JPanel panel;
  private final CommandBlock commands = new CommandBlock("startFetch").whole();
  // Says which server, dimension and region, since the folded command is where they would
  // otherwise be read.
  private final Prose effect = Prose.small("", "text-secondary");
  private final JPanel commandReview =
      WizardStep.page(
          effect,
          commands,
          Prose.small(
              "The fetch reads the server and saves files in your world’s .ae-world folder."
                  + " If you stop the fetch, the world and saved tiles stay on disk.",
              "text-secondary"));
  private final JProgressBar progress = new JProgressBar(0, 1);
  private final JLabel progressText = Ui.small("", "text-secondary");
  private final JButton stop = Buttons.secondary("Cancel fetch");
  private final JTextArea result = WizardStep.text("startFetchResult", "text-primary");
  private final JTextArea problem = WizardStep.text("startFetchProblem", "danger-text");
  private final JTextArea tooOld = WizardStep.text("startFetchTooOld", "warning-text");
  private final JPanel problemDetails = DetailSlot.create();
  private final JButton example = Buttons.secondary("Add example design");
  private final JTextArea exampleNote = WizardStep.text("startExampleNote", "text-secondary");
  private boolean done;

  FetchStep(Journey journey) {
    this.journey = journey;
    progress.setName("startFetchProgress");
    progress.setStringPainted(false);
    progress.setVisible(false);
    stop.setName("startFetchCancel");
    stop.setVisible(false);
    stop.addActionListener(e -> journey.cancelRunning());
    example.setName("startAddExample");
    example.putClientProperty("studio.actionId", "file.add-example-design");
    example.setVisible(false);
    example.setEnabled(false);
    example.addActionListener(e -> addExample());
    panel =
        WizardStep.page(
            commandReview,
            Ui.row(StudioTheme.px("space-8"), progress, progressText, stop),
            result,
            exampleNote,
            example,
            problem,
            tooOld,
            problemDetails);
  }

  @Override
  public String title() {
    return "Fetch your world";
  }

  @Override
  public String explanation() {
    return "Studio creates your world with the selected bounds, then fetches the region and block list.";
  }

  @Override
  public JComponent panel() {
    return panel;
  }

  @Override
  public boolean showsRuns() {
    return true;
  }

  private @Nullable FetchReview shown;

  private @Nullable FetchReview review() {
    var engine = journey.engine;
    var destination = journey.destination;
    if (engine == null || destination == null) return null;
    // A destination exists only for a made site, and the steps before this one go on only with a
    // region of a dimension.
    var site = Objects.requireNonNull(journey.siteFolder);
    var servers = destination.file();
    var server = destination.name();
    var region = Objects.requireNonNull(journey.region);
    var dimension = Objects.requireNonNull(journey.dimension);
    long x = (long) region.chunkX() * 16;
    long z = (long) region.chunkZ() * 16;
    var min = new Point(x, dimension.minY(), z);
    var max =
        new Point(
            x + (long) region.countX() * 16 - 1,
            (long) dimension.minY() + dimension.height() - 1,
            z + (long) region.countZ() * 16 - 1);
    var assembly = new Assembly("main", dimension.id(), min, max);
    var request = new NewWorld(site, SiteFile.blockName(site.getFileName().toString()), assembly);
    Invocation create = null;
    if (journey.world == null) {
      var args =
          journey.existingWorld
              ? List.of("world", "inspect", "--json")
              : WorldCreate.arguments(request.world(), assembly);
      create = new Invocation(engine.executable(), site, args, engine);
    }
    var argument =
        TileGrid.argument(region.chunkX(), region.chunkZ(), region.countX(), region.countZ());
    var snapshot =
        new ServerRead(
            FetchTiles.snapshot(
                    engine, site, servers, server, region.dimension(), List.of(argument))
                .inWorld(journey.world),
            destination);
    var registry =
        new ServerRead(
            FetchRegistry.invocation(engine, site, servers, server).inWorld(journey.world),
            destination);
    var saved = journey.fetchedSnapshot;
    return new FetchReview(
        journey.siteIdentity,
        request,
        create,
        region,
        dimension,
        snapshot,
        registry,
        saved != null && saved.read().equals(snapshot) ? saved : null);
  }

  @Override
  public void enter() {
    if (shown == null && journey.destination != null) problem.setText("");
    showCommands();
    journey.changed.run();
  }

  private void showCommands() {
    shown = review();
    commandReview.setVisible(journey.destination != null);
    effect.setName("startFetchEffect");
    var region = journey.region;
    effect.setText(
        journey.destination == null || region == null || shown == null
            ? ""
            : (journey.existingWorld || journey.world != null
                    ? "Studio will check the existing world and assembly, then read "
                    : "Studio will create world "
                        + Objects.requireNonNull(shown).request().world()
                        + " with assembly main, then read ")
                + region.countX()
                + " by "
                + region.countZ()
                + " chunks of "
                + region.dimension()
                + " from "
                + journey.destination.name()
                + ", starting at chunk "
                + region.chunkX()
                + ", "
                + region.chunkZ()
                + ", then the server’s block list.");
    if (journey.destination == null) {
      commands.show("", "");
    } else if (shown == null) {
      commands.show("Choose an engine first.", "");
    } else {
      var exact = CommandConfirmation.commands(shown.commands());
      commands.show(exact + "\n\nRuns in " + shown.registry().invocation().directory(), exact);
    }
  }

  @Override
  public @Nullable String blocker() {
    if (journey.running()) return StartFromServer.WAIT_FOR_COMMAND;
    return shown == null && journey.destination != null ? "Choose an engine first." : null;
  }

  @Override
  public String nextLabel() {
    if (journey.destination == null) return "Review server again";
    if (done) return "Open the world";
    return journey.fetchedSnapshot != null || !problem.getText().isEmpty()
        ? "Retry fetch"
        : "Fetch world";
  }

  @Override
  public void next() {
    if (journey.closed() || !ready()) return;
    if (journey.destination == null) {
      journey.returnToDimension.run();
      return;
    }
    // With a destination, the step is ready only once its commands are shown.
    var reviewed = Objects.requireNonNull(shown);
    if (!checkFolder(reviewed)) return;
    journey.confirmServer(reviewed.registry(), () -> proceed(reviewed), this::serverChanged);
    var attempt = journey.example();
    if (attempt != null) example.setEnabled(attempt.canStart());
  }

  private void proceed(FetchReview reviewed) {
    if (!checkFolder(reviewed)) return;
    if (done) {
      journey.open();
      return;
    }
    problem.setText("");
    tooOld.setText("");
    DetailSlot.show(problemDetails, "startFetchDetails", null);
    result.setText("");
    if (journey.world == null) {
      prepareWorld(reviewed);
      return;
    }
    if (!matches(reviewed.request(), journey.world)) {
      stopped(
          new EngineOutcome.NotRun<>("Choose the original region and dimension for this world."),
          "");
      return;
    }
    if (reviewed.reusable() == null) fetchSnapshot(reviewed);
    else fetchRegistry(reviewed, reviewed.reusable());
  }

  private void prepareWorld(FetchReview reviewed) {
    var engine = Objects.requireNonNull(journey.engine);
    var request = reviewed.request();
    var folder = Objects.requireNonNull(reviewed.folder());
    var inspect = new WorldInspect();
    var creation = request.inReservedFolder(engine, folder, journey.creationRunner);
    var invocation = reviewed.creation();
    var command = Objects.requireNonNull(invocation);
    boolean resume = journey.existingWorld;
    progressText.setText(resume ? "Checking the world" : "Creating the world");
    stop.setVisible(true);
    journey.runServer(
        progressText.getText(),
        new ServerRead(command, reviewed.registry().destination()),
        resume ? inspect::cancel : creation::cancel,
        listener -> {
          try {
            if (!reviewed.sameFolder()) return new EngineOutcome.NotRun<>(SITE_FOLDER_CHANGED);
            var result = resume ? inspect.read(engine, request.root()) : creation.create(listener);
            if (result instanceof World world && matches(request, world))
              return new EngineOutcome.Done<>(world);
            return new EngineOutcome.NotRun<>(
                "This world or assembly differs from the reviewed region.");
          } catch (IOException | RuntimeException failure) {
            var details = new StringBuilder(failure.toString());
            for (var retained : failure.getSuppressed())
              details.append("\n").append(retained.getMessage());
            return new EngineOutcome.NotRun<>(
                "Studio couldn’t prepare the world.", details.toString());
          }
        },
        completion -> worldPrepared(reviewed, completion),
        null);
  }

  private static boolean matches(NewWorld request, World world) {
    return world.format().root().equals(request.root())
        && world.format().world().equals(request.world())
        && world.assembly().equals(request.assembly())
        && world.pending() == null;
  }

  private void worldPrepared(FetchReview reviewed, Journey.CommandResult<World> completion) {
    if (completion.outcome() instanceof EngineOutcome.Done<World> opened) {
      journey.world = opened.value();
      if (!journey.existingWorld) journey.createdWorld = reviewed.request();
      if (!completion.cancelled()) {
        var scoped = Objects.requireNonNull(review());
        if (!scoped.request().equals(reviewed.request())) {
          stopped(new EngineOutcome.NotRun<>("The reviewed region changed."), "");
          return;
        }
        proceed(scoped);
        return;
      }
    }
    if (java.nio.file.Files.isRegularFile(
        reviewed.request().root().resolve("world.ae"), java.nio.file.LinkOption.NOFOLLOW_LINKS))
      journey.existingWorld = true;
    if (completion.serverProblem() != null) {
      serverChanged(completion.serverProblem());
      return;
    }
    stopped(completion.acceptedOutcome(), "Check the world folder before trying again.");
  }

  private void fetchSnapshot(FetchReview reviewed) {
    progress.setVisible(true);
    progress.setIndeterminate(true);
    progressText.setText("Waiting for the first tile");
    stop.setVisible(true);
    var tiles = journey.tileFetch.get();
    var read = reviewed.snapshot();
    journey.runServer(
        "Fetch world snapshot",
        read,
        tiles::cancel,
        listener ->
            reviewed.sameFolder()
                ? tiles.runSnapshot(read.invocation(), listener)
                : new EngineOutcome.NotRun<>(SITE_FOLDER_CHANGED),
        outcome -> snapshotFinished(reviewed, outcome),
        this::tileProgress);
  }

  private void tileProgress(StreamingRunner.Event event) {
    if (!"progress".equals(event.name())
        || event.fields() == null
        || !(event.fields().get("done") instanceof Number finished)
        || !(event.fields().get("total") instanceof Number total)
        || total.longValue() < 1) return;
    progress.setIndeterminate(false);
    progress.setMaximum((int) Math.min(total.longValue(), Integer.MAX_VALUE));
    progress.setValue((int) Math.min(finished.longValue(), Integer.MAX_VALUE));
    progressText.setText("Tile " + finished + " of " + total);
  }

  private void snapshotFinished(FetchReview reviewed, Journey.CommandResult<String> completion) {
    if (!acceptResult(reviewed, completion)) return;
    if (completion.outcome() instanceof EngineOutcome.Done<String> stored) {
      var fetched = new FetchedSnapshot(reviewed.snapshot(), FetchTiles.digest(stored.value()));
      journey.fetchedSnapshot = fetched;
      if (!completion.cancelled()) {
        progressText.setText("Tiles stored");
        fetchRegistry(reviewed, fetched);
        return;
      }
    }
    stopped(
        completion.acceptedOutcome(),
        "The world and saved tiles stay on disk. To change its bounds, start again in a new folder.");
  }

  private void fetchRegistry(FetchReview reviewed, FetchedSnapshot snapshot) {
    stop.setVisible(true);
    progress.setVisible(true);
    progress.setIndeterminate(true);
    progressText.setText("Fetching the block list");
    var tiles = journey.tileFetch.get();
    var read = reviewed.registry();
    journey.runServer(
        "Fetch block list",
        read,
        tiles::cancel,
        listener ->
            reviewed.sameFolder()
                ? tiles.runRegistry(read.invocation(), listener)
                : new EngineOutcome.NotRun<>(SITE_FOLDER_CHANGED),
        completion -> registryFinished(reviewed, snapshot, completion),
        null);
  }

  private void registryFinished(
      FetchReview reviewed, FetchedSnapshot snapshot, Journey.CommandResult<String> completion) {
    if (!acceptResult(reviewed, completion)) return;
    var outcome = completion.acceptedOutcome();
    if (outcome instanceof EngineOutcome.Done<String> stored) {
      var registry = FetchTiles.digest(stored.value());
      if (!finishFetchSetup(reviewed, snapshot.digest(), registry)) return;
      journey.registry = registry;
      progress.setIndeterminate(false);
      progress.setMaximum(1);
      progress.setValue(1);
      progressText.setText("Done");
      stop.setVisible(false);
      done = true;
      journey.changed.run();
      return;
    }
    stopped(
        outcome,
        completion.terminationWasUnconfirmed()
            ? "Fetch the block list again to continue."
            : "The snapshot was saved. Retry the block list for this world, or start again in a new folder to change its bounds.");
  }

  private boolean acceptResult(FetchReview reviewed, Journey.CommandResult<String> completion) {
    if (completion.serverProblem() != null) {
      serverChanged(completion.serverProblem());
      return false;
    }
    return checkFolder(reviewed);
  }

  private void serverChanged(Inspection.Problem reason) {
    done = false;
    result.setText("");
    showExample();
    tooOld.setText("");
    stopped(
        new EngineOutcome.NotRun<>(reason.message()),
        "Review the server again, then choose a dimension.");
  }

  private boolean checkFolder(FetchReview reviewed) {
    if (reviewed.sameFolder()) return true;
    result.setText("");
    journey.clearExample();
    showExample();
    stopped(new EngineOutcome.NotRun<>(SITE_FOLDER_CHANGED), "");
    return false;
  }

  private void stopped(EngineOutcome<?> outcome, String consequence) {
    if (!done) showCommands();
    progress.setVisible(false);
    progressText.setText("");
    stop.setVisible(false);
    if (StartProblems.tooOld(outcome)) tooOld.setText(StartProblems.tooOldText());
    else
      problem.setText(
          StartProblems.describe(outcome) + (consequence.isEmpty() ? "" : "\n" + consequence));
    DetailSlot.show(problemDetails, "startFetchDetails", StartProblems.details(outcome));
    journey.changed.run();
  }

  /// Does what the finished fetch lets Studio do for the site it made, and says what it did.
  private boolean finishFetchSetup(
      FetchReview reviewed, @Nullable String snapshot, @Nullable String registry) {
    var report = new SetupReport();
    var site = reviewed.registry().invocation().directory();
    boolean siteFinished = journey.createdWorld != null;
    if (!checkFolder(reviewed)) return false;
    rememberRegion(site, reviewed);
    rememberArchive(site, report);
    boolean passedStrictTrustCheck = siteFinished && journey.trustMadeSite();
    if (!checkFolder(reviewed)) return false;
    // A review without a folder fails the check above.
    var real = Objects.requireNonNull(reviewed.folder()).real();
    showSetupResult(site, journey.preferences.siteTrust(real), report);
    offerExample(siteFinished, reviewed, snapshot, registry, passedStrictTrustCheck);
    return true;
  }

  private void rememberRegion(Path site, FetchReview reviewed) {
    if (journey.memory == null) return;
    var memory = journey.memory;
    var destination = reviewed.registry().destination();
    var saved = new LinkedHashMap<>(journey.saved);
    var servers = destination.file();
    // Recheck containment before remembering the server, even after the site step checked it.
    boolean outside = !ServerFileLocation.inSite(site, servers);
    memory.update(state ->
        (outside ? state.withServers(servers, destination.name(), destination.facts()) : state)
            .withRegion(reviewed.region())
            .withRegions(saved));
    // The optional example can still add the initial tabs and camera before the wizard closes.
    memory.save();
  }

  private void rememberArchive(Path site, SetupReport report) {
    try {
      var real = site.toRealPath();
      var store =
          AssetArchiveStore.forSite(
              journey.preferences, real, SiteFile.blockName(real.getFileName().toString()));
      var archive = journey.archive;
      // Reaching fetch without a checked path means the builder chose to continue without textures.
      if (archive == null) {
        store.clear();
        return;
      }
      store.save(archive);
      journey.games.remember(Objects.requireNonNull(journey.info).game(), archive);
      report.notes.add("The asset archive is remembered for this world.");
    } catch (IOException | RuntimeException failure) {
      report.failed("Studio couldn’t save the fetch settings for this world.", failure);
    }
  }

  private void showSetupResult(Path site, SiteTrust trust, SetupReport report) {
    var summary =
        "Fetched the region into\n"
            + site
            + "\nOpen the world to see it in the 3D view."
            + (trust == SiteTrust.UNASKED ? " Studio asks whether to run the engine first." : "");
    result.setText(
        summary + (report.notes.isEmpty() ? "" : "\n" + String.join("\n", report.notes)));
    problem.setText(report.failureSummary());
    DetailSlot.show(problemDetails, "startFetchDetails", report.failureDetails());
  }

  private void offerExample(
      boolean siteFinished,
      FetchReview reviewed,
      @Nullable String snapshot,
      @Nullable String registry,
      boolean passedStrictTrustCheck) {
    try {
      if (siteFinished
          && journey.prepareExample(reviewed, snapshot, registry, passedStrictTrustCheck))
        showExample();
      else exampleNote.setText("Open the world and check its settings before adding a design.");
    } catch (IOException unavailable) {
      exampleNote.setText(
          unavailable.getMessage() + " Open the world to start without an example.");
    }
  }

  private record SetupFailure(String message, String detail) {}

  private static final class SetupReport {
    private final List<String> notes = new ArrayList<>();
    private final List<SetupFailure> failures = new ArrayList<>();

    void failed(String message, Exception cause) {
      failures.add(new SetupFailure(message, cause.toString()));
    }

    String failureSummary() {
      return failures.stream().map(SetupFailure::message).collect(Collectors.joining("\n"));
    }

    String failureDetails() {
      return failures.stream().map(SetupFailure::detail).collect(Collectors.joining("\n"));
    }
  }

  private void addExample() {
    var attempt = journey.example();
    if (attempt != null) {
      attempt.start(() -> {
        showExample();
        journey.changed.run();
      });
    }
  }

  private void showExample() {
    var attempt = journey.example();
    example.setText(attempt == null ? "Add example design" : attempt.label());
    example.setVisible(attempt != null && attempt.offered());
    example.setEnabled(attempt != null && attempt.canStart());
    exampleNote.setText(attempt == null ? "" : attempt.note());
  }

  @Override
  public boolean mayGoBack() {
    return !done && !journey.running() && (journey.world == null || journey.destination == null);
  }
}
