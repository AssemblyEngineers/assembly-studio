package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.ui.Dates;
import org.jspecify.annotations.Nullable;

public final class SnapshotAge {
  private SnapshotAge() {}

  /// The 64 hexadecimal digits of a plan's recorded snapshot (`info.snapshot`), which is the name
  /// the site's stored file has, or null when the plan records none Studio can read.
  static @Nullable String digest(@Nullable String fingerprint) {
    return SiteArtifacts.digest(fingerprint);
  }

  /// What the plan summary says of the world snapshot a plan was made from.
  ///
  /// A plan is compiled against one snapshot and one block list. After a later fetch the site
  /// checks the design against others, so the summary says the plan's are no longer the ones in use
  /// and what to do about it. It says "newer" only when the files' dates show it, since a site can
  /// also be set back to an earlier snapshot.
  ///
  /// @param made what the plan was made from
  /// @param madeFile the plan's snapshot among the site's stored files, or null when it is gone
  /// @param used what the engine checks the site against now
  /// @param usedFile that snapshot among the site's stored files, or null
  static String planLine(
      CommandFlow.Inputs made,
      StoredInputs.@Nullable Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.@Nullable Stored usedFile) {
    return planLine(made, madeFile, used, usedFile, null);
  }

  /// @param current the short id of the plan offered in place of Create plan, or null
  static String planLine(
      CommandFlow.Inputs made,
      StoredInputs.@Nullable Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.@Nullable Stored usedFile,
      @Nullable String current) {
    return planLine(madeFile, "", made, madeFile, used, usedFile, current);
  }

  /// As above, for a plan Create plan has given again since its manifest was written. The line
  /// names the snapshot the manifest records, as the Apply review does, and says the confirmation
  /// as a fact of its own. Only whether the site has moved on is judged by what was confirmed.
  ///
  /// @param recordedFile the snapshot the plan's manifest records, among the site's stored files,
  ///   or null when it is gone
  /// @param confirmation the sentence of [#confirmation], or an empty text
  /// @param made what Create plan last gave the plan for ([CommandFlowFacts#lastMadeFrom])
  public static String planLine(
      StoredInputs.@Nullable Stored recordedFile,
      String confirmation,
      CommandFlow.Inputs made,
      StoredInputs.@Nullable Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.@Nullable Stored usedFile,
      @Nullable String current) {
    String recorded =
        hasFileTime(recordedFile)
            ? "World snapshot file modified "
                + describe(Objects.requireNonNull(recordedFile).modified())
                + "."
            : "";
    return join(
        join(recorded, confirmation), inputChangeLine(made, madeFile, used, usedFile, current));
  }

  private static String inputChangeLine(
      CommandFlow.Inputs made,
      StoredInputs.@Nullable Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.@Nullable Stored usedFile,
      @Nullable String current) {
    boolean snapshot = made.otherSnapshot(used);
    boolean registry = made.otherRegistry(used);
    if (!snapshot && !registry) return "";
    String target = snapshot && registry ? "them." : "it.";
    String nextStep =
        current != null
            ? "Review plan " + current + "."
            : snapshot
                ? "Create a new plan to compare the design with " + target
                : "Create a new plan to use it.";
    String change =
        snapshot
            ? snapshotChangeLine(madeFile, usedFile, registry)
            : "The site now uses another block list.";
    return join(change, nextStep);
  }

  private static String snapshotChangeLine(
      StoredInputs.@Nullable Stored madeFile,
      StoredInputs.@Nullable Stored usedFile,
      boolean registry) {
    String blockList = registry ? ", and another block list" : "";
    if (sameTime(madeFile, usedFile)) {
      return "This plan was made from a snapshot of "
          + which(Objects.requireNonNull(madeFile)) // sameTime has found both files.
          + ". The site now uses one of "
          + which(Objects.requireNonNull(usedFile))
          + ", with the same file time"
          + blockList
          + ".";
    }
    return "The site now uses "
        + (isLater(madeFile, usedFile) ? "a newer" : "another")
        + " world snapshot"
        + (hasFileTime(usedFile)
            ? ", file modified " + Dates.format(Objects.requireNonNull(usedFile).modified())
            : "")
        + blockList
        + ".";
  }

  private static String join(String first, String second) {
    if (first.isEmpty()) return second;
    return second.isEmpty() ? first : first + " " + second;
  }

  /// Whether two snapshot files show the same time where Studio writes it, to the minute, so their
  /// dates can't tell them apart. A fetch writes the whole site and its tiles in the same moment.
  private static boolean sameTime(
      StoredInputs.@Nullable Stored one, StoredInputs.@Nullable Stored other) {
    return one != null
        && other != null
        && hasFileTime(one)
        && hasFileTime(other)
        && Dates.format(one.modified()).equals(Dates.format(other.modified()));
  }

  private static boolean isLater(
      StoredInputs.@Nullable Stored made, StoredInputs.@Nullable Stored used) {
    if (made == null || used == null) return false;
    return hasFileTime(made) && hasFileTime(used) && used.modified().isAfter(made.modified());
  }

  /// What a snapshot file is, for telling apart two with the same time: the whole site or one tile
  /// of it, and the start of its name, as the snapshot chooser shows it.
  private static String which(StoredInputs.Stored file) {
    return (file.kind().equals("manifest") ? "the full fetch" : "a tile")
        + ", "
        + CommandDefaults.shortId(file.digest());
  }

  /// What is said beside a plan's recorded snapshot when Create plan has since given the same plan
  /// for the snapshot the site uses now, or an empty text.
  ///
  /// The manifest keeps naming the snapshot of the run that first made the plan, and that is the
  /// one shown. Without this the plan would be shown with an old snapshot and no remark that it is
  /// out of date, with nothing to say why. "Confirmed" is the word for Studio having run Create
  /// plan and received this plan's id. It is left out when the manifest already records the
  /// snapshot in use, where it would explain nothing.
  ///
  /// @param plan the plan as its manifest gives it
  /// @param confirmed Studio's saved confirmation, including any earlier choices, or null
  /// @param used what the site uses now
  static String confirmation(
      SiteArtifacts.Plan plan, SiteState.@Nullable Planned confirmed, CommandFlow.Inputs used) {
    return confirmation(PlanProvenance.fromCatalog(plan), confirmed, used);
  }

  public static String confirmation(
      PlanProvenance plan, SiteState.@Nullable Planned confirmed, CommandFlow.Inputs used) {
    return confirmation(plan, confirmed, used, "the site uses now");
  }

  /// The same fact as a frozen review says it. A review stays on show as it was made, and the site
  /// can come to use another snapshot under it, so "now" could go untrue where a world is about to
  /// be written. The review says what was so when it was made, which stays true.
  public static String reviewConfirmation(
      SiteArtifacts.Plan plan, SiteState.@Nullable Planned confirmed, CommandFlow.Inputs used) {
    return confirmation(
        PlanProvenance.fromCatalog(plan),
        confirmed,
        used,
        "the site used when this review was made");
  }

  private static String confirmation(
      PlanProvenance plan,
      SiteState.@Nullable Planned confirmed,
      CommandFlow.Inputs used,
      String when) {
    var counted = plan.confirmation(confirmed);
    if (counted == null
        || counted.snapshot() == null
        || !counted.snapshot().equals(used.snapshot())
        || counted.snapshot().equals(plan.recorded().snapshot())) return "";
    return "Confirmed "
        + Dates.format(Instant.ofEpochMilli(counted.createdAt()))
        + ": Create plan gave this same plan for the world snapshot "
        + when
        + ".";
  }

  /// What a plan picker adds to a plan made from another snapshot or block list than the site uses,
  /// or an empty text. Apply still takes such a plan: the engine checks the server itself.
  public static String pickerNote(
      CommandFlow.Inputs made,
      StoredInputs.@Nullable Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.@Nullable Stored usedFile) {
    boolean otherBlockList = made.otherRegistry(used);
    if (!made.otherSnapshot(used)) return otherBlockList ? "Another block list" : "";
    var snapshot =
        isOlderSnapshot(madeFile, usedFile) ? "Older world snapshot" : "Another world snapshot";
    return otherBlockList ? snapshot + " and another block list" : snapshot;
  }

  /// The sentence that says what a plan was made from that the site no longer uses: an older or a
  /// different world snapshot, a different block list, or both. Empty when neither differs.
  public static String outOfDate(
      CommandFlow.Inputs made,
      StoredInputs.@Nullable Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.@Nullable Stored usedFile) {
    boolean registry = made.otherRegistry(used);
    if (!made.otherSnapshot(used))
      return registry
          ? "This plan was made from a different block list than the site uses now."
          : "";
    boolean older = isOlderSnapshot(madeFile, usedFile);
    return "This plan was made from "
        + (older ? "an older" : "a different")
        + " world snapshot"
        + (registry ? " and a different block list" : "")
        + " than the site uses now.";
  }

  /// The short form of [#pickerNote] for a plan in a picker, where the date and state come first.
  public static String rowNote(
      CommandFlow.Inputs made,
      StoredInputs.@Nullable Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.@Nullable Stored usedFile) {
    boolean otherBlockList = made.otherRegistry(used);
    if (!made.otherSnapshot(used)) return otherBlockList ? "Other block list" : "";
    if (otherBlockList) return "Other world inputs";
    return isOlderSnapshot(madeFile, usedFile) ? "Older snapshot" : "Other snapshot";
  }

  /// A file's date, with its age in days once it is a day old.
  static String describe(Instant time) {
    long days = Duration.between(time, Instant.now()).toDays();
    return Dates.format(time)
        + (days < 1 ? "" : ", " + days + (days == 1 ? " day ago" : " days ago"));
  }

  private static boolean isOlderSnapshot(
      StoredInputs.@Nullable Stored made, StoredInputs.@Nullable Stored used) {
    // The displayed minute governs whether the two times can establish an order in the UI.
    return !sameTime(made, used) && isLater(made, used);
  }

  private static boolean hasFileTime(StoredInputs.@Nullable Stored file) {
    return file != null && file.modified() != null && !file.modified().equals(Instant.EPOCH);
  }

  /** Only the recorded snapshot matters, not the most recently fetched one. */
  public static String describe(Path site, String fingerprint) {
    String digest = digest(fingerprint);
    if (digest == null) return "";
    for (String store : List.of("manifests", "snapshots")) {
      Path file = site.resolve(".ae").resolve(store).resolve(digest + ".json");
      try {
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
          return describe(Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toInstant());
        }
      } catch (IOException ignored) {
        /* Try the other snapshot store. */
      }
    }
    return "";
  }
}
