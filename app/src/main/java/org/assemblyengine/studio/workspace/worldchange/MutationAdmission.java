package org.assemblyengine.studio.workspace.worldchange;

import java.nio.file.Path;
import java.util.Objects;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.settings.SiteState.Region;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.jspecify.annotations.Nullable;

/// Admission to a command from a displayed review. A null refusal permits the action. A refusal for
/// the review itself bars both actions and acknowledgement. File checks and site ownership still
/// govern launch after admission.
record MutationAdmission(
    @Nullable Refusal review, @Nullable Refusal dryRun, @Nullable Refusal write) {
  enum Activity {
    IDLE,
    COMMAND,
    DRY_RUN;

    static Activity current(boolean busy, boolean drying) {
      if (drying) return DRY_RUN;
      return busy ? COMMAND : IDLE;
    }
  }

  enum Refusal {
    UNAVAILABLE(null),
    CHECKING("Studio is checking the reviewed files…"),
    ENGINE_CHANGED(
        "The servers file or the engine changed after the review. Review the command again."),
    REGION_CHANGED("The saved world region changed. Review the command and follow-up reads again."),
    SITE_INPUTS_CHANGED(
        "The site now uses another world snapshot or block list than the review showed. Review the"
            + " command again."),
    WAIT_FOR_COMMAND("Wait for the running command to finish."),
    WAIT_FOR_DRY_RUN("Wait for the dry run to finish."),
    EARLIER_COMMAND("Check the earlier command before trying again."),
    INCOMPLETE_SCOPE(
        "Studio can’t name every stage this would roll back. Roll back one applied change instead."),
    ACKNOWLEDGEMENT("Acknowledge the change before running.");

    private final @Nullable String reason;

    Refusal(@Nullable String reason) {
      this.reason = reason;
    }

    @Nullable String reason() {
      return reason;
    }
  }

  /// The Engine selection and region belong to both commands. The block list and snapshot describe
  /// the Apply review, so Roll back keeps them unknown on both sides.
  record ReviewInputs(
      // javac drops a qualified annotation from a compact constructor's parameter, and an
      // incremental compile then reads region as non-null. So Region is imported and written plain.
      @Nullable Path executable, @Nullable Region region, CommandFlow.Inputs siteUses) {
    ReviewInputs {
      Objects.requireNonNull(siteUses);
    }

    @Nullable Refusal changedTo(ReviewInputs current) {
      if (!Objects.equals(executable, current.executable)) return Refusal.ENGINE_CHANGED;
      if (!Objects.equals(region, current.region)) return Refusal.REGION_CHANGED;
      return siteUses.equals(current.siteUses) ? null : Refusal.SITE_INPUTS_CHANGED;
    }
  }

  static MutationAdmission unavailable() {
    return blocked(Refusal.UNAVAILABLE);
  }

  static MutationAdmission assess(
      MutationReview command,
      @Nullable Refusal changed,
      boolean checking,
      Activity activity,
      boolean acknowledged) {
    if (changed != null) return blocked(changed);
    if (checking) return blocked(Refusal.CHECKING);
    return new MutationAdmission(
        null, dryRunRefusal(command, activity), writeRefusal(command, activity, acknowledged));
  }

  /// A sandbox is there to be changed, so pressing the button under the review confirms it. Any
  /// other server asks for one more deliberate step.
  static boolean needsAcknowledgement(MutationReview command) {
    return !command.server().sandbox();
  }

  private static MutationAdmission blocked(Refusal refusal) {
    return new MutationAdmission(refusal, refusal, refusal);
  }

  private static @Nullable Refusal dryRunRefusal(MutationReview command, Activity activity) {
    if (command.mode() != MutationReview.Mode.APPLY) return Refusal.UNAVAILABLE;
    return activity == Activity.IDLE ? null : Refusal.WAIT_FOR_COMMAND;
  }

  private static @Nullable Refusal writeRefusal(
      MutationReview command, Activity activity, boolean acknowledged) {
    if (activity == Activity.DRY_RUN) return Refusal.WAIT_FOR_DRY_RUN;
    // A staged rollback may only be confirmed when the review names every stage it reverses.
    if (command.mode() == MutationReview.Mode.ROLLBACK_STAGED
        && command.rollbackScope().map(scope -> !scope.complete()).orElse(true))
      return Refusal.INCOMPLETE_SCOPE;
    if (activity == Activity.COMMAND) return Refusal.EARLIER_COMMAND;
    return acknowledged || !needsAcknowledgement(command) ? null : Refusal.ACKNOWLEDGEMENT;
  }

  boolean expired() {
    if (review == null) return false;
    return switch (review) {
      case ENGINE_CHANGED, REGION_CHANGED, SITE_INPUTS_CHANGED -> true;
      default -> false;
    };
  }
}
