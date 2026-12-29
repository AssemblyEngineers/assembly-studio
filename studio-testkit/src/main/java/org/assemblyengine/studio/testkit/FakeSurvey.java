package org.assemblyengine.studio.testkit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.jspecify.annotations.Nullable;

/// A survey a module started in [FakeStudioContext]: what it asked for, and the test's side of what
/// the builder and the engine then do with it. Get it from [FakeStudioContext#startedSurveys()] and
/// call it on the event dispatch thread.
///
/// The fake has no engine, so it does not know which surveys a component offers or which settings
/// they declare, and it takes any survey. It shows no preview card and saves nothing. A survey of
/// the selection runs at once. A survey of a drawn box is `pending` until [#draw] gives the box.
///
/// As in Studio, cancelling or closing a running survey only asks it to stop, and no other job
/// starts until [#end] says how it ended. A cancelled one reads `cancelling` until then, and a
/// closed one goes on reading `running`.
public final class FakeSurvey {
  private static final Set<String> DECISIONS = Set.of("accepted", "rejected", "discarded");

  private final FakeStudioContext context;
  private final Jobs.SurveyRequest request;
  private final Registration registration;
  private final FakeStudioContext.Listeners<Jobs.Update> followers;
  private final FakeStudioContext.Listeners<String> decisions;
  private final Map<String, byte[]> files = new LinkedHashMap<>();
  private Jobs.@Nullable Box box;
  private Jobs.Update state;
  private @Nullable Proposal proposal;
  private Jobs.@Nullable Preview preview;
  private boolean reviewing;
  private boolean closed;

  FakeSurvey(FakeStudioContext context, Jobs.SurveyRequest request, Jobs.@Nullable Box box) {
    this.context = context;
    this.request = request;
    this.box = box;
    registration = context.register("job " + request.jobId(), () -> closed = true);
    followers = context.listeners();
    decisions = context.listeners();
    state =
        box == null
            ? new Jobs.Update("pending", "Draw the box for the test survey.", -1)
            : running();
  }

  /// {@return what the module asked for}
  public Jobs.SurveyRequest request() {
    return request;
  }

  /// {@return the box the survey reads, or empty while the module waits for it to be drawn}
  public Optional<Jobs.Box> box() {
    context.requireUi();
    return Optional.ofNullable(box);
  }

  /// {@return the latest state the module was told}
  public Jobs.Update current() {
    context.requireUi();
    return state;
  }

  /// The builder draws the box, and the survey starts.
  ///
  /// @param drawn the inclusive cell bounds, with no coordinate of `min` above that of `max`
  /// @throws IllegalStateException unless the survey waits for its box
  public void draw(Jobs.Box drawn) {
    context.requireUi();
    Objects.requireNonNull(drawn);
    if (box != null || over())
      throw new IllegalStateException("The survey does not wait for a box.");
    box = drawn;
    publish(running());
  }

  /// The survey ends with a proposal, which the module's followers hear of. A module supplies its
  /// preview from them, and [#preview()] shows it after [FakeStudioContext#runBackgroundTasks()].
  ///
  /// @param dataFiles the proposed data files by site path, in the order the module is to see them
  /// @param report what the engine says of the survey, or empty
  /// @throws IllegalStateException unless the survey is running
  public void propose(Map<String, byte[]> dataFiles, Optional<Jobs.Report> report) {
    context.requireUi();
    Objects.requireNonNull(report);
    requireRunning();
    dataFiles.forEach((path, bytes) -> files.put(path, bytes.clone()));
    proposal = new Proposal();
    publish(new Jobs.Update("done", "Survey complete.", 1, report));
  }

  /// The survey ends without a proposal, as when the engine refuses it, the survey stops or the
  /// builder closes the drawing. It also ends one that was cancelled or closed while it ran.
  ///
  /// @param outcome `failed`, `stopped` or `cancelled`
  /// @param message what the module is told
  /// @param report what the engine says of the survey, or empty
  /// @throws IllegalStateException if the survey has already ended
  public void end(String outcome, String message, Optional<Jobs.Report> report) {
    context.requireUi();
    Objects.requireNonNull(report);
    if (!Set.of("failed", "stopped", "cancelled").contains(outcome))
      throw new IllegalArgumentException("A survey ends failed, stopped or cancelled.");
    if (over()) throw new IllegalStateException("The survey has ended.");
    publish(new Jobs.Update(outcome, Objects.requireNonNull(message), 0, report));
  }

  /// Studio opens Review on the proposal, which it does once the followers have heard of it. From
  /// here the proposal takes no preview, so a module that supplies one late fails here as it would
  /// in Studio.
  ///
  /// @throws IllegalStateException unless a proposal waits for a decision
  public void openReview() {
    context.requireUi();
    requireUndecided();
    reviewing = true;
  }

  /// {@return the comparison the module supplied for its proposal, once
  /// [FakeStudioContext#runBackgroundTasks()] has prepared it}
  public Optional<Jobs.Preview> preview() {
    context.requireUi();
    return Optional.ofNullable(preview);
  }

  /// The builder decides the proposal, or it is taken away.
  ///
  /// @param decision `accepted`, `rejected` or `discarded`
  /// @throws IllegalStateException unless a proposal waits for a decision
  public void decide(String decision) {
    context.requireUi();
    if (!DECISIONS.contains(decision))
      throw new IllegalArgumentException("A decision is accepted, rejected or discarded.");
    requireUndecided().undecided = false;
    decisions.publish(decision);
    decisions.close();
  }

  boolean over() {
    return Set.of("done", "failed", "stopped", "cancelled").contains(state.state());
  }

  private Proposal requireUndecided() {
    if (proposal == null || !proposal.undecided)
      throw new IllegalStateException("No proposal waits for a decision.");
    return proposal;
  }

  /// Asks the survey to stop. One that has not started ends here, and one that runs ends when the
  /// test says how.
  private void stop() {
    switch (state.state()) {
      case "pending" -> publish(new Jobs.Update("cancelled", "Survey cancelled.", 0));
      case "running" -> publish(new Jobs.Update("cancelling", "Stopping the survey.", -1));
      default -> {}
    }
  }

  private static Jobs.Update running() {
    return new Jobs.Update("running", "Test survey running", -1);
  }

  private void requireRunning() {
    if (!state.state().equals("running") || closed)
      throw new IllegalStateException("The survey is not running.");
  }

  private void publish(Jobs.Update next) {
    state = next;
    followers.publish(next);
  }

  /// The module's handle, which closes as a solve's does in the fake.
  Jobs.OwnedJob handle() {
    return new Jobs.OwnedJob() {
      @Override
      public Jobs.Update current() {
        context.requireUi();
        return state;
      }

      @Override
      public Optional<Jobs.Box> surveyedBox() {
        context.requireUi();
        return Optional.ofNullable(box);
      }

      @Override
      public Optional<Jobs.ProposedData> proposedData() {
        context.requireUi();
        return proposal != null && proposal.undecided && !closed
            ? Optional.of(proposal)
            : Optional.empty();
      }

      @Override
      public Registration follow(Consumer<Jobs.Update> listener) {
        context.requireUi();
        if (closed) throw new IllegalStateException("Job is closed");
        return followers.add("job listener " + request.jobId(), listener);
      }

      @Override
      public void cancel() {
        context.requireUi();
        if (!closed) stop();
      }

      @Override
      public void close() {
        // The module hears nothing more. One that had not started ends here, as in Studio, where
        // closing a running one publishes nothing until the engine says how it ended.
        followers.close();
        if (state.state().equals("pending")) stop();
        // Closing releases decision listeners without telling them, as in Studio.
        decisions.close();
        if (proposal != null) proposal.undecided = false;
        registration.close();
      }
    };
  }

  private final class Proposal implements Jobs.ProposedData {
    // Read from the module's background work as well as the event thread.
    private volatile boolean undecided = true;
    private boolean prepared;

    @Override
    public byte[] read(int maxBytes) throws IOException {
      requireReadable();
      throw new IOException("This survey proposes no solved file.");
    }

    @Override
    public List<String> files() {
      requireReadable();
      return List.copyOf(new ArrayList<>(files.keySet()));
    }

    @Override
    public byte[] read(String file, int maxBytes) throws IOException {
      requireReadable();
      if (maxBytes < 0) throw new IllegalArgumentException("The byte limit is negative.");
      var bytes = files.get(file);
      if (bytes == null)
        throw new IllegalArgumentException("This result proposes no file at " + file + ".");
      if (bytes.length > maxBytes) throw new IOException(file + " exceeds its size limit.");
      return bytes.clone();
    }

    private void requireReadable() {
      if (javax.swing.SwingUtilities.isEventDispatchThread())
        throw new IllegalStateException("Read proposed data on a background thread.");
      requirePending();
    }

    private void requirePending() {
      if (!undecided)
        throw new IllegalStateException("The job no longer has an undecided proposal.");
    }

    @Override
    public boolean pending() {
      context.requireUi();
      return undecided;
    }

    @Override
    public Registration onDecision(Consumer<String> listener) {
      context.requireUi();
      requirePending();
      return decisions.add("job decision listener " + request.jobId(), listener);
    }

    @Override
    public void preparePreview(Callable<Jobs.Preview> prepare) {
      context.requireUi();
      requirePending();
      if (reviewing || prepared)
        throw new IllegalStateException("Supply one preview while the job result is offered.");
      prepared = true;
      Objects.requireNonNull(prepare);
      context
          .background()
          .submit(
              prepare,
              supplied -> preview = supplied,
              failure -> {
                if (failure instanceof Error error) throw error;
                throw new IllegalStateException("The module's preview failed.", failure);
              });
    }
  }
}
