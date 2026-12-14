package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.assemblyengine.studio.ui.Dates;

final class SnapshotAge {
  private SnapshotAge() {}

  /// The 64 hexadecimal digits of a plan's recorded snapshot (`info.snapshot`), which is the name
  /// the site's stored file has, or null when the plan records none Studio can read.
  static String digest(String fingerprint) {
    return org.assemblyengine.studio.artifacts.SiteArtifacts.digest(fingerprint);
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
      StoredInputs.Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.Stored usedFile) {
    return planLine(made, madeFile, used, usedFile, null);
  }

  /// @param newest the short id of the site's newest plan when this is an older one and the newest
  ///   was made from what the site uses now, so that there is nothing to create; otherwise null
  static String planLine(
      CommandFlow.Inputs made,
      StoredInputs.Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.Stored usedFile,
      String newest) {
    return planLine(madeFile, "", made, madeFile, used, usedFile, newest);
  }

  /// As above, for a plan Create plan has given again since its manifest was written. The line
  /// names the snapshot the manifest records, as the Apply review does, and says the confirmation
  /// as a fact of its own. Only whether the site has moved on is judged by what was confirmed.
  ///
  /// @param recordedFile the snapshot the plan's manifest records, among the site's stored files,
  ///   or null when it is gone
  /// @param confirmation the sentence of [#confirmation], or an empty text
  /// @param made what Create plan last gave the plan for ([CommandFlowFacts#lastMadeFrom])
  static String planLine(
      StoredInputs.Stored recordedFile,
      String confirmation,
      CommandFlow.Inputs made,
      StoredInputs.Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.Stored usedFile,
      String newest) {
    String line =
        recordedFile != null && known(recordedFile.modified())
            ? "World snapshot file modified " + describe(recordedFile.modified()) + "."
            : "";
    if (!confirmation.isEmpty()) line += (line.isEmpty() ? "" : " ") + confirmation;
    boolean snapshot = made.otherSnapshot(used);
    boolean registry = made.otherRegistry(used);
    if (!snapshot && !registry) return line;
    if (!line.isEmpty()) line += " ";
    String covered =
        newest == null
            ? null
            : " The newest plan, "
                + newest
                + ", was made from "
                + (snapshot && registry ? "them." : "it.");
    if (!snapshot)
      return line
          + "The site now uses another block list."
          + (covered == null ? " Create a new plan to use it." : covered);
    String again =
        covered == null
            ? " Create a new plan to compare the design with " + (registry ? "them." : "it.")
            : covered;
    if (sameTime(madeFile, usedFile))
      return line
          + "This plan was made from a snapshot of "
          + which(madeFile)
          + ". The site now uses one of "
          + which(usedFile)
          + ", with the same file time"
          + (registry ? ", and another block list" : "")
          + "."
          + again;
    boolean dated = usedFile != null && known(usedFile.modified());
    boolean newer =
        dated
            && madeFile != null
            && known(madeFile.modified())
            && usedFile.modified().isAfter(madeFile.modified());
    return line
        + "The site now uses "
        + (newer ? "a newer" : "another")
        + " world snapshot"
        + (dated ? ", file modified " + Dates.format(usedFile.modified()) : "")
        + (registry ? ", and another block list" : "")
        + "."
        + again;
  }

  /// Whether two snapshot files show the same time where Studio writes it, to the minute, so their
  /// dates can't tell them apart. A fetch writes the whole site and its tiles in the same moment.
  private static boolean sameTime(StoredInputs.Stored one, StoredInputs.Stored other) {
    return one != null
        && other != null
        && known(one.modified())
        && known(other.modified())
        && Dates.format(one.modified()).equals(Dates.format(other.modified()));
  }

  /// What a snapshot file is, for telling apart two with the same time: the whole site or one tile
  /// of it, and the start of its name, as the snapshot chooser shows it.
  private static String which(StoredInputs.Stored file) {
    return (file.kind().equals("manifest") ? "the whole site" : "a tile")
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
  /// @param confirmed the last plan Studio's Create plan returned, or null
  /// @param used what the site uses now
  static String confirmation(
      org.assemblyengine.studio.artifacts.SiteArtifacts.Plan plan,
      org.assemblyengine.studio.settings.SiteState.Planned confirmed,
      CommandFlow.Inputs used) {
    return confirmation(plan, confirmed, used, "the site uses now");
  }

  /// The same fact as a frozen review says it. A review stays on show as it was made, and the site
  /// can come to use another snapshot under it, so "now" could go untrue where a world is about to
  /// be written. The review says what was so when it was made, which stays true.
  static String reviewConfirmation(
      org.assemblyengine.studio.artifacts.SiteArtifacts.Plan plan,
      org.assemblyengine.studio.settings.SiteState.Planned confirmed,
      CommandFlow.Inputs used) {
    return confirmation(plan, confirmed, used, "the site used when this review was made");
  }

  private static String confirmation(
      org.assemblyengine.studio.artifacts.SiteArtifacts.Plan plan,
      org.assemblyengine.studio.settings.SiteState.Planned confirmed,
      CommandFlow.Inputs used,
      String when) {
    var counted = CommandFlowFacts.confirmation(plan, confirmed);
    if (counted == null
        || counted.snapshot() == null
        || !counted.snapshot().equals(used.snapshot())
        || counted.snapshot().equals(plan.snapshot())) return "";
    return "Confirmed "
        + Dates.format(Instant.ofEpochMilli(counted.createdAt()))
        + ": Create plan gave this same plan for the world snapshot "
        + when
        + ".";
  }

  /// What a plan picker adds to a plan made from another snapshot or block list than the site uses,
  /// or an empty text. Apply still takes such a plan: the engine checks the server itself.
  static String pickerNote(
      CommandFlow.Inputs made,
      StoredInputs.Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.Stored usedFile) {
    if (made.otherSnapshot(used))
      // Two files with the same time are not older and newer to the builder, whose dates show
      // the same minute for both.
      return madeFile != null
              && usedFile != null
              && !sameTime(madeFile, usedFile)
              && known(madeFile.modified())
              && known(usedFile.modified())
              && usedFile.modified().isAfter(madeFile.modified())
          ? "Older world snapshot"
          : "Another world snapshot";
    return made.otherRegistry(used) ? "Another block list" : "";
  }

  /// The sentence that says what a plan was made from that the site no longer uses: an older or a
  /// different world snapshot, a different block list, or both. Empty when neither differs.
  static String outOfDate(
      CommandFlow.Inputs made,
      StoredInputs.Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.Stored usedFile) {
    boolean registry = made.otherRegistry(used);
    if (!made.otherSnapshot(used))
      return registry
          ? "This plan was made from a different block list than the site uses now."
          : "";
    boolean older = pickerNote(made, madeFile, used, usedFile).startsWith("Older");
    return "This plan was made from "
        + (older ? "an older" : "a different")
        + " world snapshot"
        + (registry ? " and a different block list" : "")
        + " than the site uses now.";
  }

  /// The short form of [#pickerNote] for a plan's row in the Plan pane, which is as narrow as 215
  /// px. The row's tooltip gives the whole sentence.
  static String rowNote(
      CommandFlow.Inputs made,
      StoredInputs.Stored madeFile,
      CommandFlow.Inputs used,
      StoredInputs.Stored usedFile) {
    return switch (pickerNote(made, madeFile, used, usedFile)) {
      case "Older world snapshot" -> "Older snapshot";
      case "Another world snapshot" -> "Other snapshot";
      case "Another block list" -> "Other block list";
      default -> "";
    };
  }

  /// A file's date, with its age in days once it is a day old.
  static String describe(Instant time) {
    long days = Duration.between(time, Instant.now()).toDays();
    return Dates.format(time)
        + (days < 1 ? "" : ", " + days + (days == 1 ? " day ago" : " days ago"));
  }

  private static boolean known(Instant time) {
    return time != null && !time.equals(Instant.EPOCH);
  }

  /** Only the recorded snapshot matters, not the most recently fetched one. */
  static String describe(Path site, String fingerprint) {
    String digest = digest(fingerprint);
    if (digest == null) return "";
    for (String store : java.util.List.of("manifests", "snapshots")) {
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
