package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;

/// The design files and new data files of an offer, held to the engine's contract before anything
/// reads the site for them. The limits are those of the survey contract.
final class ProposedFiles {
  private static final int MAX_DATA_FILES = 1024;
  private static final int MAX_PATH_BYTES = 500;
  private static final int MAX_NAME_BYTES = 200;

  /// The form a data file member writes a path in, below `data/`.
  private static final Pattern DATA_MEMBER =
      Pattern.compile("[a-z][a-z0-9_]*(?:\\.[a-z0-9_]+)?(?:/[a-z][a-z0-9_]*(?:\\.[a-z0-9_]+)?)*");

  private ProposedFiles() {}

  /// An offer that breaks the engine's contract is refused without asking for another run, which
  /// would offer the same.
  private static void keeps(boolean ok, String why) throws IOException {
    if (!ok) throw new SolverOffer.Unsupported(why + " No files changed.");
  }

  static List<SolverOffer.DesignEdit> designEdits(
      SolverOffer.JobPaths paths, List<WorkspaceEdit.DesignFile> files) throws IOException {
    var edits = new ArrayList<SolverOffer.DesignEdit>();
    String last = "";
    for (var file : files) {
      var path = paths.relative(file.uri());
      var name = SitePath.slashed(path);
      keeps(
          paths.design(path)
              && name.compareTo(last) > 0
              && (file.fingerprint() != null || shortNames(path)),
          "The result edits a design file it may not edit, or lists them out of order.");
      keeps(
          file.fingerprint() == null
              ? createsWhole(file)
              : SolverOffer.HASH.matcher(file.fingerprint()).matches() && !file.edits().isEmpty(),
          "The result has an invalid design file change.");
      edits.add(new SolverOffer.DesignEdit(path, file.version(), file.fingerprint(), file.edits()));
      last = name;
    }
    return List.copyOf(edits);
  }

  private static boolean createsWhole(WorkspaceEdit.DesignFile file) {
    var start = new WorkspaceEdit.Position(0, 0);
    return file.version() == null
        && file.edits().size() == 1
        && file.edits().getFirst().range().equals(new WorkspaceEdit.Range(start, start));
  }

  static List<SolverOffer.Artifact> data(
      SolverOffer.JobPaths paths, List<WorkspaceEdit.DataFile> files) throws IOException {
    keeps(files.size() <= MAX_DATA_FILES, "The result proposes too many data files.");
    var data = new ArrayList<SolverOffer.Artifact>();
    String last = "";
    for (var file : files) {
      var from = paths.relative(file.oldUri());
      var to = paths.relative(file.newUri());
      var name = SitePath.slashed(paths.local(to));
      keeps(
          dataPath(name) && name.compareTo(last) > 0,
          "The result proposes a data file outside data, or lists them out of order.");
      keeps(
          paths.directory().equals(from.getParent())
              && SolverOffer.HASH.matcher(file.fingerprint()).matches(),
          "The result has an invalid data file change.");
      data.add(new SolverOffer.Artifact(from, to, file.fingerprint()));
      last = name;
    }
    return List.copyOf(data);
  }

  /// A new data file is one a data file member can name, and never a solved file or a store file.
  static boolean dataPath(String path) {
    if (!path.startsWith("data/")) return false;
    var below = path.substring("data/".length());
    return below.getBytes(StandardCharsets.UTF_8).length <= MAX_PATH_BYTES
        && DATA_MEMBER.matcher(below).matches()
        && !below.equals("solved")
        && !below.equals("stores")
        && !below.startsWith("solved/")
        && !below.startsWith("stores/")
        && shortNames(Path.of(path));
  }

  private static boolean shortNames(Path path) {
    for (var name : path)
      if (name.toString().getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) return false;
    return true;
  }

  /// The job's directory holds exactly the staged files the offer names.
  static void requireStaged(JobClient.Result result, SolverOffer offer, Path directory)
      throws IOException {
    var sources = new TreeSet<String>();
    int count = 0;
    if (result.guard().isPresent()) {
      sources.add(directory.resolve("evidence.json").toString());
      count++;
    }
    if (result.surveyGuard().isPresent()) {
      sources.add(directory.resolve("survey.json").toString());
      count++;
    }
    if (offer.bindings() != null) {
      sources.add(offer.bindings().file().from().toString());
      count++;
    }
    for (var file : offer.solved()) {
      sources.add(file.file().from().toString());
      count++;
    }
    for (var file : offer.companions()) {
      sources.add(file.from().toString());
      count++;
    }
    for (var file : offer.data()) {
      sources.add(file.from().toString());
      count++;
    }
    SolverOffer.require(
        offer.companions().size() <= 1024
            && sources.size() == count
            && result.files().equals(List.copyOf(sources)),
        "The staged files do not match the "
            + (offer.solved().isEmpty() ? "survey" : "solve")
            + " result.");
  }

  /// Check the bytes of each job's own table, even if another job already named the same digest.
  static void verifyBindings(StoreDisk disk, SolverOffer.Solved table) throws IOException {
    var file = table.file();
    SolverOffer.require(
        disk.copy(file.from(), null, Long.MAX_VALUE).digest().equals(file.fingerprint()),
        "The staged solution bindings changed. Solve again.");
    var previous =
        disk.size(file.to()) == null ? null : disk.copy(file.to(), null, Long.MAX_VALUE).digest();
    SolverOffer.require(
        Objects.equals(previous, table.previousFingerprint()),
        "The solution bindings at " + file.to() + " changed. Solve again.");
  }
}
