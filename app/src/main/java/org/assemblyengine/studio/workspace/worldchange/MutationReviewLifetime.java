package org.assemblyengine.studio.workspace.worldchange;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.worldchange.MutationAdmission.Activity;
import org.assemblyengine.studio.workspace.worldchange.MutationAdmission.ReviewInputs;
import org.jspecify.annotations.Nullable;

/// Event-thread ownership of a capture and the review it can publish. Worker results carry the
/// identity of their own preparation or check, so they cannot update a replacement review.
final class MutationReviewLifetime {
  private @Nullable Preparation preparation;
  private @Nullable Reviewed current;

  static final class Preparation {
    private final Path executable;
    private final SiteState.@Nullable Region region;
    private final Set<Path> announced = new HashSet<>();
    private boolean unknownChange;
    private boolean discarded;

    private Preparation(Path executable, SiteState.@Nullable Region region) {
      this.executable = executable;
      this.region = region;
    }

    ReviewInputs inputs(MutationReview command, ReviewInputs workspace) {
      // The region was chosen before capture. The snapshot and block list describe the site
      // when the review is shown.
      return new ReviewInputs(command.executable(), region, workspace.siteUses());
    }

    private void notice(@Nullable List<Path> paths) {
      if (discarded || unknownChange) return;
      if (paths == null || paths.isEmpty()) {
        unknownChange = true;
        announced.clear();
      } else announced.addAll(paths);
    }

    private boolean needsCheck(MutationReview command) {
      return unknownChange || announced.stream().anyMatch(path -> !command.leavesOut(path));
    }
  }

  static final class Reviewed {
    private final MutationReview command;
    private final ReviewInputs inputs;
    private final List<Invocation> followReads;
    private boolean acknowledged;
    private @Nullable Check check;

    private Reviewed(MutationReview command, ReviewInputs inputs, List<Invocation> followReads) {
      this.command = command;
      this.inputs = inputs;
      this.followReads = List.copyOf(followReads);
    }

    MutationReview command() {
      return command;
    }

    ReviewInputs inputs() {
      return inputs;
    }

    List<Invocation> followReads() {
      return followReads;
    }

    @Nullable Check check() {
      return check;
    }

    boolean acknowledged() {
      return acknowledged;
    }

    void acknowledge(boolean selected) {
      acknowledged = selected;
    }

    MutationAdmission admission(ReviewInputs workspace, Activity activity) {
      return MutationAdmission.assess(
          command, inputs.changedTo(workspace), check != null, activity, acknowledged);
    }

    private @Nullable Check requestCheck() {
      // A read can have passed the changed path, even if its result is still on the event queue.
      if (check != null) {
        check.repeat = true;
        return null;
      }
      check = new Check(command);
      return check;
    }
  }

  static final class Check {
    private final MutationReview command;
    private boolean repeat;

    private Check(MutationReview command) {
      this.command = command;
    }

    MutationReview command() {
      return command;
    }
  }

  boolean preparing() {
    return preparation != null;
  }

  boolean preparationUsesAnotherEngine(@Nullable Path executable) {
    return preparation != null
        && !preparation.discarded
        && !Objects.equals(preparation.executable, executable);
  }

  @Nullable Reviewed current() {
    return current;
  }

  boolean idle() {
    return current == null && preparation == null;
  }

  Preparation begin(Path executable, SiteState.@Nullable Region region) {
    if (!idle()) throw new IllegalStateException("A review is already open");
    preparation = new Preparation(executable, region);
    return preparation;
  }

  boolean accepts(Preparation attempt) {
    return preparation == attempt && !attempt.discarded;
  }

  void finishPreparation(Preparation attempt) {
    if (preparation == attempt) preparation = null;
  }

  @Nullable Reviewed publish(
      Preparation attempt, MutationReview command, ReviewInputs inputs, List<Invocation> reads) {
    if (!accepts(attempt)) return null;
    var reviewed = new Reviewed(command, inputs, reads);
    if (attempt.needsCheck(command)) reviewed.requestCheck();
    finishPreparation(attempt);
    current = reviewed;
    return reviewed;
  }

  void discard() {
    current = null;
    // Keep the capture slot until its worker reports back. Defaults that arrived during capture
    // still wait, so they cannot replace edits made before the discarded capture finishes.
    if (preparation != null) {
      preparation.discarded = true;
      preparation.announced.clear();
    }
  }

  boolean knownWrite(List<Path> paths) {
    if (paths.isEmpty()) return false;
    if (preparation != null) preparation.notice(paths);
    return current != null && paths.stream().anyMatch(path -> !current.command.leavesOut(path));
  }

  @Nullable Check possibleChange(@Nullable List<Path> paths) {
    if (preparation != null) preparation.notice(paths);
    if (current == null) return null;
    if (paths != null && !paths.isEmpty() && paths.stream().allMatch(current.command::leavesOut))
      return null;
    return current.requestCheck();
  }

  boolean checking(Check completed) {
    return current != null && current.check == completed;
  }

  @Nullable Check checkPassed(Check completed) {
    if (!checking(completed)) return null;
    var current = Objects.requireNonNull(this.current); // checking() found its check here.
    current.check = completed.repeat ? new Check(completed.command) : null;
    return current.check;
  }
}
