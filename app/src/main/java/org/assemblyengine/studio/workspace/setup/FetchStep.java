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
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.FetchRegistry;
import org.assemblyengine.studio.cli.FetchTiles;
import org.assemblyengine.studio.cli.StreamingRunner;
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

/// Fetch the region: show the commands, run them in the Run pane with their progress, and when they
/// have finished, put away what the site needs to open on its world.
///
/// Two commands run, one after the other: `ae fetch snapshot` for the region, which stores a tile
/// for each part of it and a manifest that lists them, and `ae fetch registry`, which stores the
/// server's registry dump that a design compiles against. Both read from the server and write only
/// into the site's `.ae` folder. A fetch that is cut short keeps the tiles it stored.
///
/// Once both are stored Studio does what only Studio can for a site it made: it sets the site
/// file's dimension and bounds to the region, remembers the server, region and saved names with the
/// site, and remembers the asset archive. Last, it records the site as trusted when the folder
/// holds only what the wizard made (see [Journey#trustMadeSite]), so the site opens without the
/// trust question. A fetch that fails or is cancelled records nothing, and the workspace window
/// asks when that site opens.
///
/// The workspace follows the newest stored context until the person pins a choice. Files already
/// fetched stay in the site when a retry changes the region or dimension.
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
              "They read from the server and write only into this site’s .ae folder. They change"
                  + " nothing in your world.",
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
    return "Studio fetches the region from the server into your site, then opens the site on it.";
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
    var argument =
        TileGrid.argument(region.chunkX(), region.chunkZ(), region.countX(), region.countZ());
    var snapshot =
        new ServerRead(
            FetchTiles.snapshot(
                engine, site, servers, server, region.dimension(), List.of(argument)),
            destination);
    var registry =
        new ServerRead(FetchRegistry.invocation(engine, site, servers, server), destination);
    var saved = journey.fetchedSnapshot;
    return new FetchReview(
        journey.siteIdentity,
        region,
        Objects.requireNonNull(journey.dimension),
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
        journey.destination == null || region == null
            ? ""
            : "Studio will read "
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
    if (done) return "Open the site";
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
    if (reviewed.reusable() == null) fetchSnapshot(reviewed);
    else fetchRegistry(reviewed, reviewed.reusable());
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
        "Nothing past the tiles already stored was fetched. The tiles stored stay in the site.");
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
            : "The world snapshot was saved, but the block list was not. Fetch again to finish setting up the preview.");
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

  private void stopped(EngineOutcome<String> outcome, String consequence) {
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
    // Trust and the starter design both require the site file Studio wrote for this region.
    boolean siteFinished = writeFetchedRegion(reviewed, report);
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

  private boolean writeFetchedRegion(FetchReview reviewed, SetupReport report) {
    try {
      var real = Objects.requireNonNull(reviewed.folder()).real();
      var dimension = reviewed.dimension();
      var region = reviewed.region();
      var file = real.resolve(SiteFile.NAME);
      var wanted =
          SiteFile.forRegion(
              SiteFile.blockName(real.getFileName().toString()),
              dimension.id(),
              dimension.minY(),
              dimension.height(),
              region.chunkX(),
              region.chunkZ(),
              region.countX(),
              region.countZ());
      if (!SiteFile.hasText(file, Objects.requireNonNull(journey.siteText))) {
        report.notes.add("site.ae was changed since Studio made it, so Studio left it as it is.");
        return false;
      }
      if (!reviewed.sameFolder()) return false;
      if (!wanted.equals(journey.siteText)) SiteFile.replace(file, wanted);
      journey.siteText = wanted;
      report.notes.add("site.ae now has the dimension and the bounds of the region.");
      return true;
    } catch (IOException | RuntimeException failure) {
      report.failed("Studio couldn’t update site.ae with the fetched region.", failure);
      return false;
    }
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
          AssetArchiveStore.forSite(journey.preferences, real, real.getFileName().toString());
      var archive = journey.archive;
      // Reaching fetch without a checked path means the builder chose to continue without textures.
      if (archive == null) {
        store.clear();
        return;
      }
      store.save(archive);
      journey.games.remember(Objects.requireNonNull(journey.info).game(), archive);
      report.notes.add("The asset archive is remembered for this site.");
    } catch (IOException | RuntimeException failure) {
      report.failed("Studio couldn’t save the fetch settings for this site.", failure);
    }
  }

  private void showSetupResult(Path site, SiteTrust trust, SetupReport report) {
    var summary =
        "Fetched the region into "
            + site
            + ". Open the site to see it in the 3D view."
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
      else exampleNote.setText("Open the site and check its settings before adding a design.");
    } catch (IOException unavailable) {
      exampleNote.setText(unavailable.getMessage() + " Open the site to start without an example.");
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
    return !done && !journey.running();
  }
}
