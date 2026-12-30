package org.assemblyengine.studio.workspace.worldchange;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Objects;
import java.util.function.BiConsumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.workspace.command.ReceiptEligibility;
import org.assemblyengine.studio.workspace.worldchange.MutationAdmission.Refusal;
import org.assemblyengine.studio.workspace.worldchange.MutationReviewLifetime.Check;
import org.jspecify.annotations.Nullable;

/// Compares a frozen review with the disk, off the event thread, and says why it no longer holds.
///
/// A check reads every file the review froze, so it runs on its own virtual thread and answers on
/// the event thread. The answer can come after the form has closed; [#close()] makes sure such an
/// answer reaches nobody, rather than relying on the review lifetime having been discarded first.
final class ReviewInputCheck {
  // Said once a review has been ended. The form is back on its inputs, and Review is the button.
  static final String SITE_CHANGED =
      "A file in this site changed after the review. Review the command again.";
  static final String OUTSIDE_CHANGED =
      Objects.requireNonNull(Refusal.ENGINE_CHANGED.reason()); // Only a waiting refusal is silent.

  static final String ENGINE_UNREADABLE =
      "Studio can no longer read the engine this review used. Review the command again.";
  static final String SERVERS_UNREADABLE =
      "Studio can no longer read the servers file this review used. Review the command again.";
  static final String SITE_UNREADABLE =
      "Studio can no longer read the site folder this review used. Review the command again.";
  static final String REVIEWED_UNREADABLE =
      "Studio can no longer read everything this review used. Review the command again.";

  /// How a frozen review is compared with the disk, which a test replaces to count the checks.
  interface InputCheck {
    MutationReview.@Nullable Part changed(MutationReview frozen)
        throws MutationReview.ReviewException;
  }

  private final BiConsumer<Check, @Nullable String> finished;
  private InputCheck reader = MutationReview::changed;
  private boolean closed;

  /// @param finished takes each check with the reason its review no longer holds, or null when
  ///   nothing differs; called on the event thread, and never after [#close()]
  ReviewInputCheck(BiConsumer<Check, @Nullable String> finished) {
    this.finished = Objects.requireNonNull(finished);
  }

  /// Replaces the comparison for checks started from now on.
  void use(InputCheck check) {
    reader = Objects.requireNonNull(check);
  }

  /// Reads on a virtual thread and answers on the event thread.
  void start(Check check) {
    var current = reader;
    Thread.ofVirtual()
        .name("studio-review-inputs")
        .start(() -> {
          String reason = checkInputs(current, check.command());
          SwingUtilities.invokeLater(() -> {
            if (!closed) finished.accept(check, reason);
          });
        });
  }

  /// Drops every answer that arrives from now on.
  void close() {
    closed = true;
  }

  /// What to say when the check of a frozen review could not read what the review read. Nothing is
  /// known to have changed, so it does not say a file changed: it names what is gone when that is
  /// plain to see, and otherwise says only that the review can no longer be checked. Reads the
  /// disk, so not for the event thread.
  static String unreadable(MutationReview frozen) {
    try {
      var links = LinkOption.NOFOLLOW_LINKS;
      if (!Files.isExecutable(frozen.executable())) return ENGINE_UNREADABLE;
      if (!Files.isReadable(frozen.config()) || !Files.isRegularFile(frozen.config(), links))
        return SERVERS_UNREADABLE;
      if (!Files.isDirectory(frozen.site(), links)) return SITE_UNREADABLE;
    } catch (RuntimeException ignored) {
      // The paths cannot be looked at either, which leaves the general sentence.
    }
    return REVIEWED_UNREADABLE;
  }

  private static @Nullable String checkInputs(InputCheck check, MutationReview frozen) {
    try {
      var part = check.changed(frozen);
      if (part == null) return null;
      return part == MutationReview.Part.SITE ? siteChangeReason(frozen) : OUTSIDE_CHANGED;
    } catch (MutationReview.ReviewException ex) {
      return ex.reason() == MutationReview.Failure.LINK
              || ex.reason() == MutationReview.Failure.LIMIT
          // A review failure is always made with its words.
          ? Objects.requireNonNull(ex.getMessage())
          : unreadable(frozen);
    } catch (RuntimeException ex) {
      return unreadable(frozen);
    }
  }

  private static String siteChangeReason(MutationReview frozen) {
    if (frozen.mode() == MutationReview.Mode.APPLY) return SITE_CHANGED;
    var world = frozen.format();
    var selected =
        world == null
            ? ReceiptInspection.inspect(frozen.site(), frozen.artifact())
            : ReceiptInspection.inspect(world, frozen.artifact());
    // A result without its record is never unverified, so it has a reason.
    if (selected.receipt() == null)
      return Objects.requireNonNull(ReceiptEligibility.readReason(selected));
    var problem =
        (world == null
                ? ReceiptStoreInspection.inspect(frozen.site())
                : ReceiptStoreInspection.inspect(world))
            .rollbackStoreProblem();
    return problem == null ? SITE_CHANGED : problem;
  }
}
