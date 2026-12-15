package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JTextArea;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.FetchRegistry;
import org.assemblyengine.studio.cli.FetchTiles;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.serve.ColumnProbeClient.Query;
import org.assemblyengine.studio.serve.ColumnProbeClient.Result;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences.SiteTrust;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;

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
/// It does not remember the manifest and the dump as the site's context. Only a choice the user
/// makes is remembered, so the site keeps following later fetches. The folder was empty, so they
/// are the only manifest and dump it holds and the window opens on them as the newest stored.
final class FetchStep implements WizardStep {
  private final Journey journey;
  private final JPanel panel;
  private final CommandBlock commands = new CommandBlock("startFetch").whole();
  private final JProgressBar progress = new JProgressBar(0, 1);
  private final JLabel progressText = Ui.small("", "text-secondary");
  private final JButton stop = Buttons.secondary("Cancel fetch");
  private final JTextArea result = WizardStep.text("startFetchResult", "text-primary");
  private final JTextArea problem = WizardStep.text("startFetchProblem", "danger-text");
  private final JTextArea tooOld = WizardStep.text("startFetchTooOld", "warning-text");
  private final JPanel problemDetails = StartProblems.detailSlot();
  private final JButton example = Buttons.secondary("Add example design");
  private final JTextArea exampleNote = WizardStep.text("startExampleNote", "text-secondary");
  private boolean done;
  private boolean makingExample;
  private StarterFit starterFit;
  private Query starterQuery;
  private boolean fixedHeightOffered;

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
    example.addActionListener(e -> addExample());
    panel =
        WizardStep.page(
            Prose.small("The commands Studio runs, in this order", "text-secondary"),
            commands,
            Prose.small(
                "They read from the server and write only into this site's .ae folder. They change"
                    + " nothing in your world.",
                "text-secondary"),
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

  private Invocation shownSnapshot;
  private Invocation shownRegistry;

  private Invocation snapshot() {
    var engine = journey.engine;
    if (engine == null) return null;
    var region = journey.region;
    var regions = List.of(argument(region));
    return FetchTiles.snapshot(
        engine,
        journey.siteFolder,
        journey.serversPath,
        journey.serverName,
        region.dimension(),
        regions);
  }

  private Invocation registry() {
    var engine = journey.engine;
    if (engine == null) return null;
    return FetchRegistry.invocation(
        engine, journey.siteFolder, journey.serversPath, journey.serverName);
  }

  private static String argument(SiteState.Region region) {
    return org.assemblyengine.studio.contracts.TileGrid.argument(
        region.chunkX(), region.chunkZ(), region.countX(), region.countZ());
  }

  @Override
  public void enter() {
    shownSnapshot = journey.manifest == null ? snapshot() : null;
    shownRegistry = registry();
    showCommands();
    journey.changed.run();
  }

  private void showCommands() {
    if (shownRegistry == null) {
      commands.show("Choose an engine to see the commands.", "");
    } else {
      var invocations =
          shownSnapshot == null ? List.of(shownRegistry) : List.of(shownSnapshot, shownRegistry);
      var exact = CommandConfirmation.commands(invocations);
      commands.show(exact + "\n\nRuns in " + shownRegistry.directory(), exact);
    }
  }

  @Override
  public boolean ready() {
    return !journey.running() && !makingExample && shownRegistry != null;
  }

  @Override
  public String nextLabel() {
    if (done) return "Open the site";
    return journey.manifest != null || !problem.getText().isEmpty() ? "Retry fetch" : "Fetch world";
  }

  @Override
  public void next() {
    if (journey.closed() || !ready()) return;
    if (done) {
      journey.open();
      return;
    }
    problem.setText("");
    tooOld.setText("");
    StartProblems.showDetails(problemDetails, "startFetchDetails", null);
    result.setText("");
    if (shownSnapshot == null) fetchRegistry(shownRegistry);
    else fetchSnapshot(shownSnapshot, shownRegistry);
  }

  private void fetchSnapshot(Invocation invocation, Invocation registry) {
    progress.setVisible(true);
    progress.setIndeterminate(true);
    progressText.setText("Waiting for the first tile");
    stop.setVisible(true);
    var tiles = new FetchTiles();
    journey.run(
        "Fetch world snapshot",
        invocation,
        tiles::cancel,
        listener -> tiles.runSnapshot(invocation, listener),
        outcome -> snapshotFinished(outcome, registry),
        this::tileProgress);
  }

  private void tileProgress(StreamingRunner.Event event) {
    if (!"progress".equals(event.name())
        || !(event.fields().get("done") instanceof Number finished)
        || !(event.fields().get("total") instanceof Number total)
        || total.longValue() < 1) return;
    progress.setIndeterminate(false);
    progress.setMaximum((int) Math.min(total.longValue(), Integer.MAX_VALUE));
    progress.setValue((int) Math.min(finished.longValue(), Integer.MAX_VALUE));
    progressText.setText("Tile " + finished + " of " + total);
  }

  private void snapshotFinished(Journey.CommandResult<String> completion, Invocation registry) {
    if (completion.outcome() instanceof EngineOutcome.Done<String> stored) {
      journey.manifest = FetchTiles.digest(stored.value());
      // A retry now fetches only the block list, but the box goes on showing both commands of
      // this fetch: they are what ran. It shows the retry's one command if the block list fails.
      shownSnapshot = null;
      shownRegistry = registry;
      if (!completion.cancelled()) {
        progressText.setText("Tiles stored");
        fetchRegistry(registry);
        return;
      }
    }
    stopped(
        completion.acceptedOutcome(),
        "Nothing past the tiles already stored was fetched. The tiles stored stay in the site.");
  }

  private void fetchRegistry(Invocation invocation) {
    stop.setVisible(true);
    progress.setVisible(true);
    progress.setIndeterminate(true);
    progressText.setText("Fetching the block list");
    var tiles = new FetchTiles();
    journey.run(
        "Fetch block list",
        invocation,
        tiles::cancel,
        listener -> tiles.runRegistry(invocation, listener),
        completion -> registryFinished(completion.acceptedOutcome()),
        null);
  }

  private void registryFinished(EngineOutcome<String> outcome) {
    if (outcome instanceof EngineOutcome.Done<String> stored) {
      journey.registry = FetchTiles.digest(stored.value());
      progress.setIndeterminate(false);
      progress.setMaximum(1);
      progress.setValue(1);
      progressText.setText("Done");
      stop.setVisible(false);
      finishFetchSetup();
      done = true;
      journey.changed.run();
      return;
    }
    stopped(
        outcome,
        "The world snapshot was saved, but the block list was not. Fetch again to finish setting up the preview.");
  }

  private void stopped(EngineOutcome<String> outcome, String consequence) {
    showCommands();
    progress.setVisible(false);
    progressText.setText("");
    stop.setVisible(false);
    if (StartProblems.tooOld(outcome)) tooOld.setText(StartProblems.tooOldText());
    else problem.setText(StartProblems.describe(outcome) + "\n" + consequence);
    StartProblems.showDetails(problemDetails, "startFetchDetails", StartProblems.details(outcome));
    journey.changed.run();
  }

  /// Does what the finished fetch lets Studio do for the site it made, and says what it did.
  private void finishFetchSetup() {
    var report = new SetupReport();
    var region = journey.region;
    var site = journey.siteFolder;
    // Trust and the starter design both require the site file Studio wrote for this region.
    boolean siteFinished = writeFetchedRegion(site, region, report);
    rememberRegion(site, region);
    rememberArchive(site, report);
    boolean trusted = siteFinished && journey.trustMadeSite();
    showSetupResult(site, trusted, report);
  }

  private boolean writeFetchedRegion(Path site, SiteState.Region region, SetupReport report) {
    try {
      var real = site.toRealPath();
      var dimension = journey.dimension;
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
      if (!Files.readString(file).equals(journey.siteText)) {
        report.notes.add("site.ae was changed since Studio made it, so Studio left it as it is.");
        return false;
      }
      SiteFile.replace(file, wanted);
      journey.siteText = wanted;
      report.notes.add("site.ae now has the dimension and the bounds of the region.");
      return true;
    } catch (IOException | RuntimeException failure) {
      report.failed("Studio could not update site.ae with the fetched region.", failure);
      return false;
    }
  }

  private void rememberRegion(Path site, SiteState.Region region) {
    if (journey.memory == null) return;
    var memory = journey.memory;
    var name = journey.serverName;
    var saved = new LinkedHashMap<>(journey.saved);
    var servers = journey.serversPath;
    var entry = journey.server();
    // Save only the sandbox and port so a later change to the server is noticed.
    var facts = entry == null ? null : new SiteState.ServerFacts(entry.sandbox(), entry.port());
    // Recheck containment before remembering the server, even after the site step checked it.
    boolean outside = !ServerFileLocation.inSite(site, servers);
    memory.update(state ->
        (outside ? state.withServers(servers, name, facts) : state)
            .withRegion(region)
            .withRegions(saved));
    // The optional example can still add the initial tabs and camera before the wizard closes.
    memory.save();
  }

  private void rememberArchive(Path site, SetupReport report) {
    try {
      var real = site.toRealPath();
      if (journey.archive != null) {
        AssetArchiveStore.forSite(journey.preferences, real, real.getFileName().toString())
            .save(journey.archive);
        journey.games.remember(journey.info.game(), journey.archive);
        report.notes.add("The asset archive is remembered for this site.");
      }
    } catch (IOException | RuntimeException failure) {
      report.failed("Studio could not save the fetch settings for this site.", failure);
    }
  }

  private void showSetupResult(Path site, boolean trusted, SetupReport report) {
    var summary =
        "Fetched the region into "
            + site
            + ". Open the site to see it in the 3D view."
            + (trusted ? "" : " Studio asks whether to run the engine first.");
    result.setText(
        summary + (report.notes.isEmpty() ? "" : "\n" + String.join("\n", report.notes)));
    offerExample(trusted);
    problem.setText(report.failureSummary());
    StartProblems.showDetails(problemDetails, "startFetchDetails", report.failureDetails());
  }

  private void offerExample(boolean trusted) {
    if (!trusted) {
      exampleNote.setText("Open the site and check its settings before adding a design.");
      return;
    }
    try {
      var fit = StarterFit.in(journey.region, journey.dimension);
      starterQuery = fit.query(journey.manifest, journey.registry);
      starterFit = fit;
      exampleNote.setText(
          "Fit a stone post and glass canopy to the fetched terrain in "
              + StarterExample.FILES
              + ". Or open the site without a design.");
      example.setVisible(true);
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
    if (journey.closed() || !done || makingExample || starterFit == null || !example.isVisible())
      return;
    var fit = starterFit;
    var query = fixedHeightOffered ? null : starterQuery;
    var site = journey.madeSite();
    var engine = journey.engine;
    var probe = journey.starterProbe;
    makingExample = true;
    example.setEnabled(false);
    exampleNote.setText(
        query == null ? "Adding the example design…" : "Checking the fetched terrain…");
    journey.changed.run();
    journey.work(
        "studio-create-starter-example", () -> makeExample(fit, query, site, engine, probe));
  }

  private void makeExample(
      StarterFit fit, Query query, Journey.MadeSite site, Engine engine, StarterProbe probe) {
    try {
      // A fixed-height choice can only follow an earlier probe.
      if (!canContinueExample(site, query == null)) return;
      var starter =
          query == null
              ? Optional.of(fit.fixedHeight())
              : readExample(fit, query, engine, site.real(), probe);
      // The site may have changed or the wizard may have closed while the Engine was reading.
      if (query != null && !canContinueExample(site, true)) return;
      if (starter.isEmpty()) {
        journey.postIfOpen(() -> offerFixedHeight(fit));
      } else {
        var design = starter.orElseThrow();
        design.write(site.real());
        journey.postIfOpen(() -> exampleAdded(design, query != null));
      }
    } catch (IOException | RuntimeException failure) {
      var message = failure instanceof IOException ? failure.getMessage() : null;
      var note =
          message == null || message.isBlank()
              ? "Studio could not add the example. Open the site to continue."
              : message;
      journey.postIfOpen(() -> finishExample(note, false));
    }
  }

  /// The closing check admits the next operation only while the wizard still owns it. The
  /// filesystem checks run off the event thread and may take time on their own.
  private boolean canContinueExample(Journey.MadeSite site, boolean afterProbe) throws IOException {
    if (journey.closed()) return false;
    if (site == null
        || !(afterProbe ? site.unchangedAfterProbe() : site.unchanged())
        || journey.preferences.siteTrust(site.real()) != SiteTrust.TRUSTED)
      throw new IOException(
          "The site changed or is no longer trusted. Open it and review its files before adding a design.");
    return !journey.closed();
  }

  /// An empty result means this Engine explicitly reported that the check is unavailable.
  private Optional<StarterExample> readExample(
      StarterFit fit, Query query, Engine engine, Path site, StarterProbe probe)
      throws IOException {
    Result answer;
    try {
      answer = journey.readStarter(probe, engine, site, query);
    } catch (IOException failure) {
      if (failure instanceof ServeError refusal && refusal.code() == -32601)
        return Optional.empty();
      throw new IOException(
          "Studio could not check the fetched world snapshot and block list."
              + " Open the site to check the fetch before adding a design.",
          failure);
    }
    return Optional.of(fit.fit(answer));
  }

  private void offerFixedHeight(StarterFit fit) {
    var limitation = "This engine cannot check support for the post or space for the canopy.";
    if (fit.hasRoomAtFixedHeight()) {
      finishExample(
          limitation
              + " Add the example in "
              + StarterExample.FILES
              + " with the post starting at Y 70, or open the site without a design."
              + " Check the findings before creating a plan.",
          true);
    } else {
      finishExample(
          limitation
              + " The dimension has no room for a post starting at Y 70."
              + " Open the site to start without a design.",
          false);
    }
  }

  private void exampleAdded(StarterExample design, boolean checked) {
    if (journey.memory != null) journey.memory.update(design::firstView);
    var note = design.description();
    if (!checked) note += " The engine could not check the ground or clearance.";
    finishExample(note + " Open the site and check the findings before creating a plan.", false);
  }

  private void finishExample(String note, boolean offerFixed) {
    makingExample = false;
    fixedHeightOffered = offerFixed;
    if (offerFixed) example.setText("Add example at Y 70");
    example.setVisible(offerFixed);
    example.setEnabled(offerFixed);
    exampleNote.setText(note);
    journey.changed.run();
  }

  @Override
  public boolean mayGoBack() {
    return !done && !journey.running();
  }
}
