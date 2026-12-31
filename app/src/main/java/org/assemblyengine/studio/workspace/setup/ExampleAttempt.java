package org.assemblyengine.studio.workspace.setup;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.contracts.SiteFile.FolderIdentity;
import org.assemblyengine.studio.serve.ColumnProbeClient.Query;
import org.assemblyengine.studio.serve.ColumnProbeClient.Result;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.workspace.setup.Journey.FetchReview;
import org.assemblyengine.studio.workspace.setup.Journey.MadeSite;
import org.jspecify.annotations.Nullable;

/// The example offered by one completed fetch. The EDT holds admission through result delivery. The
/// worker uses the captured folder and fetch inputs.
final class ExampleAttempt {
  private enum Choice {
    TERRAIN,
    FIXED_HEIGHT,
    NONE
  }

  private final Journey journey;
  private final FetchReview review;
  private final MadeSite site;
  private final StarterFit fit;
  private final Query query;
  private Choice choice = Choice.TERRAIN;
  private final String prefix;
  private String note;
  private boolean running;
  private volatile @Nullable Thread reader;
  private volatile boolean cancelled;
  private volatile boolean admittedProbe;

  ExampleAttempt(
      Journey journey,
      FetchReview review,
      MadeSite site,
      @Nullable String snapshot,
      @Nullable String registry,
      boolean admittedProbe)
      throws IOException {
    this.journey = journey;
    this.review = review;
    this.site = site;
    prefix = site.world().assembly().name() + "/";
    note =
        "Fit a stone post and glass canopy to the fetched terrain in "
            + StarterExample.files(prefix)
            + ". Or open the world without a design.";
    this.fit = StarterFit.in(review.region(), review.dimension());
    this.query = fit.query(snapshot, registry);
    this.admittedProbe = admittedProbe;
  }

  FolderIdentity folder() {
    // An example is made only for a review whose folder is the made site's.
    return Objects.requireNonNull(review.folder());
  }

  boolean admittedProbe() {
    return admittedProbe;
  }

  boolean running() {
    return running;
  }

  boolean offered() {
    return choice != Choice.NONE;
  }

  String label() {
    return choice == Choice.FIXED_HEIGHT ? "Add example at Y 70" : "Add example design";
  }

  String note() {
    return note;
  }

  boolean canStart() {
    return offered()
        && !cancelled
        && !journey.closed()
        && !journey.running()
        && review.registry().destination() == journey.destination;
  }

  void start(Runnable changed) {
    if (!canStart()) return;
    boolean terrain = choice == Choice.TERRAIN;
    var engine = journey.engine;
    var probe = journey.starterProbe;
    note = terrain ? "Checking the fetched terrain…" : "Adding the example design…";
    running = true;
    Thread.ofVirtual()
        .name("studio-create-starter-example")
        .start(() -> makeExample(engine, probe, terrain, changed));
    changed.run();
  }

  void cancel() {
    cancelled = true;
    var activeReader = reader;
    if (activeReader != null) activeReader.interrupt();
  }

  private void makeExample(
      @Nullable Engine engine, StarterProbe probe, boolean terrain, Runnable changed) {
    try {
      checkSite();
      // An attempt is made after a fetch, which had an engine.
      var fitted =
          terrain
              ? fitToTerrain(Objects.requireNonNull(engine), probe)
              : Optional.of(fit.fixedHeight());
      if (fitted.isEmpty()) {
        deliver(this::offerFixedHeight, changed);
        return;
      }
      var design = fitted.orElseThrow();
      // The final check admits the local write. Cancellation still discards its UI continuation.
      checkCancelled();
      design.write(site.world());
      deliver(() -> exampleAdded(design, terrain), changed);
    } catch (IOException | RuntimeException failure) {
      var message = failure instanceof IOException ? failure.getMessage() : null;
      var refusal =
          message == null || message.isBlank()
              ? "Studio couldn’t add the example. Open the world to continue."
              : message;
      deliver(() -> finish(refusal, Choice.NONE), changed);
    }
  }

  private Optional<StarterExample> fitToTerrain(Engine engine, StarterProbe probe)
      throws IOException {
    Optional<StarterExample> fitted;
    // Both reads share this interruptible session. An admitted file write runs to completion.
    reader = Thread.currentThread();
    try {
      checkCancelled();
      // A first probe must pass the strict check before its session can explain a jobs directory.
      admittedProbe = true;
      fitted = probe.withSession(engine, site.world(), this::readExample);
    } finally {
      reader = null;
    }
    checkSite();
    return fitted;
  }

  private void checkSite() throws IOException {
    checkCancelled();
    if (!site.trustedForExample(journey.preferences, admittedProbe))
      throw new IOException(
          "The world changed or is no longer trusted. Open it and review its files before adding a design.");
    checkCancelled();
  }

  private void checkCancelled() throws InterruptedIOException {
    if (cancelled) throw new InterruptedIOException("The example was cancelled.");
  }

  /// Only a method-not-found answer to the first request permits a fixed-height choice.
  private Optional<StarterExample> readExample(StarterProbe.Reader reader) throws IOException {
    Result answer;
    try {
      answer = reader.read(query);
    } catch (IOException failure) {
      if (failure instanceof ServeError refusal && refusal.code() == -32601)
        return Optional.empty();
      throw unreadableGround(failure);
    }
    return Optional.of(
        fit.fit(
            query,
            answer,
            retry -> {
              checkSite();
              try {
                return reader.read(retry);
              } catch (IOException failure) {
                throw unreadableGround(failure);
              }
            }));
  }

  private static IOException unreadableGround(IOException failure) {
    return new IOException(
        "Studio couldn’t check the fetched world snapshot and block list."
            + " Open the world to check the fetch before adding a design.",
        failure);
  }

  private void offerFixedHeight() {
    var limitation = "This engine cannot check support for the post or space for the canopy.";
    if (fit.hasRoomAtFixedHeight()) {
      finish(
          limitation
              + " Add the example in "
              + StarterExample.files(prefix)
              + " with the post starting at Y 70, or open the world without a design."
              + " Check the findings before creating a plan.",
          Choice.FIXED_HEIGHT);
    } else {
      finish(
          limitation
              + " The dimension has no room for a post at Y 70 and a canopy at Y 88."
              + " Open the world to start without an example.",
          Choice.NONE);
    }
  }

  private void exampleAdded(StarterExample design, boolean checked) {
    if (journey.memory != null) journey.memory.update(state -> design.firstView(state, prefix));
    var description = design.description(prefix);
    if (!checked) description += " The engine could not check the ground or clearance.";
    finish(
        description + " Open the world and check the findings before creating a plan.",
        Choice.NONE);
  }

  private void finish(String message, Choice next) {
    note = message;
    choice = next;
  }

  private void deliver(Runnable accept, Runnable changed) {
    journey.postIfOpen(() -> {
      if (cancelled) return;
      running = false;
      accept.run();
      changed.run();
    });
  }
}
