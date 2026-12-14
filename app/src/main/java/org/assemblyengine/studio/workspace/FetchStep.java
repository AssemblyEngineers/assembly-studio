package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JTextArea;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.FetchRegistry;
import org.assemblyengine.studio.cli.FetchTiles;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.settings.SiteState;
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
  private boolean siteFinished;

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
    if (done) {
      journey.close.run();
      journey.open();
      return;
    }
    if (!ready()) return;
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

  private void snapshotFinished(EngineOutcome<String> outcome, Invocation registry) {
    if (outcome instanceof EngineOutcome.Done<String> stored) {
      journey.manifest = FetchTiles.digest(stored.value());
      // A retry now fetches only the block list, but the box goes on showing both commands of
      // this fetch: they are what ran. It shows the retry's one command if the block list fails.
      shownSnapshot = null;
      shownRegistry = registry;
      progressText.setText("Tiles stored");
      fetchRegistry(registry);
      return;
    }
    stopped(
        outcome,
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
        this::registryFinished,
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
      putAway();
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
  private void putAway() {
    var notes = new ArrayList<String>();
    var failures = new ArrayList<String>();
    var details = new ArrayList<String>();
    // Whether site.ae is the file Studio wrote for this region, so the site is finished.
    siteFinished = true;
    var region = journey.region;
    var site = journey.siteFolder;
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
      if (Files.readString(file).equals(journey.siteText)) {
        SiteFile.replace(file, wanted);
        journey.siteText = wanted;
        notes.add("site.ae now has the dimension and the bounds of the region.");
      } else {
        notes.add("site.ae was changed since Studio made it, so Studio left it as it is.");
        siteFinished = false;
      }
    } catch (IOException | RuntimeException failure) {
      failures.add("Studio could not update site.ae with the fetched region.");
      details.add(failure.toString());
      siteFinished = false;
    }
    if (journey.memory != null) {
      var memory = journey.memory;
      var name = journey.serverName;
      var saved = new java.util.LinkedHashMap<>(journey.saved);
      var servers = journey.serversPath;
      var entry = journey.server();
      // What the file says of the server now, so a later change to it is noticed. Not the key.
      var facts = entry == null ? null : new SiteState.ServerFacts(entry.sandbox(), entry.port());
      // The site step refuses a site that would hold the servers file. Checked again here, where
      // the file is remembered, so nothing that got past it leaves the site pointing at its own.
      boolean outside = !CommandDefaults.inSite(site, servers);
      memory.update(state ->
          (outside ? state.withServers(servers, name, facts) : state)
              .withRegion(region)
              .withRegions(saved));
      // The optional example can still add the initial tabs and camera before the wizard closes.
      memory.save();
    }
    try {
      var real = site.toRealPath();
      if (journey.archive != null) {
        AssetArchiveStore.forSite(journey.preferences, real, real.getFileName().toString())
            .save(journey.archive);
        journey.games.remember(journey.info.game(), journey.archive);
        notes.add("The asset archive is remembered for this site.");
      }
    } catch (IOException | RuntimeException failure) {
      failures.add("Studio could not save the fetch settings for this site.");
      details.add(failure.toString());
    }
    boolean trusted = siteFinished && journey.trustMadeSite();
    var done =
        "Fetched the region into "
            + site
            + ". Open the site to see it in the 3D view."
            + (trusted ? "" : " Studio asks whether to run the engine first.");
    result.setText(done + (notes.isEmpty() ? "" : "\n" + String.join("\n", notes)));
    var exampleProblem = StarterExample.problem(journey.region, journey.dimension);
    if (siteFinished && exampleProblem == null) {
      exampleNote.setText(
          "Start with a stone post and glass canopy in plots/post.ae and plots/east.ae,"
              + " or open the blank site. Check the design's findings against the world snapshot.");
      example.setVisible(true);
    } else {
      exampleNote.setText(
          siteFinished
              ? exampleProblem
              : "Open the site and check site.ae before adding a design.");
    }
    problem.setText(String.join("\n", failures));
    StartProblems.showDetails(problemDetails, "startFetchDetails", String.join("\n", details));
  }

  private void addExample() {
    if (!done || makingExample || !siteFinished) return;
    makingExample = true;
    example.setEnabled(false);
    exampleNote.setText("Adding the example design…");
    journey.changed.run();
    var site = journey.siteFolder;
    var region = journey.region;
    var dimension = journey.dimension;
    var identity = journey.siteIdentity;
    var siteText = journey.siteText;
    Thread.ofVirtual()
        .name("studio-create-starter-example")
        .start(() -> {
          String failure = null;
          StarterExample created = null;
          try {
            if ((identity != null && !identity.equals(SiteFile.FolderIdentity.of(site)))
                || !Files.readString(site.resolve(SiteFile.NAME)).equals(siteText))
              throw new IOException(
                  "The site changed. Open it and check site.ae before adding a design.");
            created = StarterExample.create(site, region, dimension);
          } catch (IOException | RuntimeException error) {
            failure = error.getMessage();
            if (failure == null || failure.isBlank()) failure = "Studio couldn't add the example.";
          }
          var message = failure;
          var starter = created;
          javax.swing.SwingUtilities.invokeLater(() -> {
            makingExample = false;
            if (starter != null) {
              if (journey.memory != null) journey.memory.update(starter::firstView);
              example.setVisible(false);
              exampleNote.setText(
                  "Added plots/post.ae and plots/east.ae. Open the site and check"
                      + " the findings before creating a plan.");
            } else {
              exampleNote.setText(message);
              example.setEnabled(true);
            }
            journey.changed.run();
          });
        });
  }

  @Override
  public boolean mayGoBack() {
    return !done && !journey.running();
  }
}
