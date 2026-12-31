package org.assemblyengine.studio.serve;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The edit `ae serve` offers: what to write to the site's files for a printed value, a committed
/// tool session or an accepted job. Studio shows it and applies it as a local document change; it
/// never reaches a world.
///
/// @param changes the changes in contract order; a solve or a survey has no [FileEdit]
public record WorkspaceEdit(List<Change> changes) {
  /// How many files of one kind a refusal names before it counts the rest, since a survey can offer
  /// hundreds.
  private static final int NAMED_FILES = 3;

  public WorkspaceEdit {
    changes = List.copyOf(changes);
  }

  /// A line and character of a file, 0-based, in the encoding the connection negotiated.
  public record Position(long line, long character) {
    static Position of(Object json) {
      return new Position(Wire.integer(json, "line"), Wire.integer(json, "character"));
    }
  }

  /// The text from `start` up to, not including, `end`.
  public record Range(Position start, Position end) {
    static Range of(Object json) {
      return new Range(
          Position.of(Wire.value(json, "start")), Position.of(Wire.value(json, "end")));
    }
  }

  /// A replacement of one range of a file's text.
  public record TextEdit(Range range, String newText) {}

  /// One change of an edit.
  public sealed interface Change
      permits FileEdit,
          SolvedFile,
          SolverStore,
          DesignFile,
          DataFile,
          SolutionBindings,
          SolveGuard,
          SurveyGuard,
          LocalFile,
          Unsupported {}

  /// The last operation of every guarded solve binds the whole review, in solve order.
  public record SolveGuard(String job, String fingerprint) implements Change {}

  /// A world survey binds one job and its retained survey.json.
  public record SurveyGuard(String job, String fingerprint) implements Change {}

  /// The complete staged table for the open assembly. Only an absent table has a null prior hash.
  public record SolutionBindings(
      String oldUri, String newUri, @Nullable String previousFingerprint, String fingerprint)
      implements Change {}

  public record SolvedFile(
      String oldUri,
      String newUri,
      String designUri,
      @Nullable Long version,
      String designFingerprint,
      @Nullable String previousFingerprint,
      String solutionFingerprint)
      implements Change {}

  public record StoreFile(String path, String oldUri, String newUri, String fingerprint) {}

  public record SolverStore(
      String directory,
      String fingerprint,
      String solutionFingerprint,
      String designFingerprint,
      List<StoreFile> files)
      implements Change {
    public SolverStore {
      files = List.copyOf(files);
    }
  }

  /// The text edits of one file.
  ///
  /// @param uri the file's `file:` URI
  /// @param version the version of the open buffer the edit was made for, or null when the file is
  ///   not open, so the edit is for the text on disk
  public record FileEdit(String uri, @Nullable Long version, List<TextEdit> edits)
      implements Change {
    public FileEdit {
      edits = List.copyOf(edits);
    }
  }

  /// The text edits of one design file, which a solve or a survey proposes.
  ///
  /// @param uri the file's `file:` URI
  /// @param version the version of the open buffer, or null when the file was not open
  /// @param fingerprint the digest of the text the edits apply to, or null for a file to create,
  ///   whose one edit then inserts the whole text
  public record DesignFile(
      String uri, @Nullable Long version, @Nullable String fingerprint, List<TextEdit> edits)
      implements Change {
    public DesignFile {
      edits = List.copyOf(edits);
    }
  }

  /// A new data file of a survey, staged in the job's directory until it is accepted.
  public record DataFile(String oldUri, String newUri, String fingerprint) implements Change {}

  /// A change that whoever holds the edit cannot apply, so that all of it is refused by name. The
  /// wire reader makes none: a kind it does not know makes the whole reply unreadable.
  ///
  /// @param uri the file the change would write
  public record Unsupported(String kind, String uri) implements Change {
    private String file() {
      var path = URI.create(uri).getPath();
      return path.substring(path.lastIndexOf('/') + 1);
    }
  }

  /// Why nothing of this edit may be applied, the changes Studio knows included, or empty when it
  /// holds no change Studio cannot apply.
  public Optional<String> unsupported() {
    var entries =
        changes.stream()
            .filter(Unsupported.class::isInstance)
            .map(Unsupported.class::cast)
            .toList();
    return entries.isEmpty() ? Optional.empty() : Optional.of(refusal(entries));
  }

  /// The sentence that refuses these changes, naming each kind and its files.
  public static String refusal(List<Unsupported> entries) {
    var files = new LinkedHashMap<String, List<String>>();
    for (var entry : entries)
      files.computeIfAbsent(entry.kind(), kind -> new ArrayList<>()).add(entry.file());
    var named = files.entrySet().stream().map(WorkspaceEdit::named).toList();
    return "Studio can’t accept "
        + String.join(" or ", named)
        + " yet, so it refused the whole result. No files changed.";
  }

  private static String named(Map.Entry<String, List<String>> kind) {
    var files = kind.getValue();
    var listed = String.join(", ", files.subList(0, Math.min(NAMED_FILES, files.size())));
    if (files.size() > NAMED_FILES) listed += " and " + (files.size() - NAMED_FILES) + " more";
    var what = kind.getKey().equals("dataFile") ? "new data files" : "design file changes";
    return what + " (" + kind.getKey() + ": " + listed + ")";
  }

  /// A host-local complete-document operation, never decoded from the Engine's wire format. Null
  /// original text means create; null replacement text means delete. For an open document,
  /// `version` and `expectedText` identify its buffer and `diskText` identifies the saved file.
  public record LocalFile(
      String uri,
      @Nullable Long version,
      @Nullable String expectedText,
      @Nullable String diskText,
      @Nullable String text)
      implements Change {}

  static WorkspaceEdit of(Object json) {
    return new WorkspaceEdit(
        Wire.array(json, "documentChanges").stream().map(WorkspaceEdit::change).toList());
  }

  private static Change change(Object item) {
    var change = Json.object(item);
    if (!change.containsKey("kind")) {
      if (!change.containsKey("textDocument"))
        throw new IllegalArgumentException("The result is missing a file change kind.");
      return fileEdit(change);
    }
    return switch (Wire.string(change, "kind")) {
      case "solvedFile" -> solvedFile(change);
      case "solverStore" -> solverStore(change);
      case "designFile" -> designFile(change);
      case "solutionBindings" -> solutionBindings(change);
      case "solveGuard" -> guard(change);
      case "surveyGuard" -> {
        ContractSchema.named("guarded/serve-job").validate(change, "surveyGuard");
        var condition = guard(change);
        yield new SurveyGuard(condition.job(), condition.fingerprint());
      }
      case "dataFile" ->
          new DataFile(
              Wire.string(change, "oldUri"),
              Wire.string(change, "newUri"),
              Wire.string(change, "fingerprint"));
      default -> throw new IllegalArgumentException("Studio can’t apply this kind of file change.");
    };
  }

  private static SolutionBindings solutionBindings(Map<String, @Nullable Object> change) {
    // Standalone results can also be decoded without the enclosing event schema.
    ContractSchema.named("guarded/serve-job").validate(change, "solutionBindings");
    return new SolutionBindings(
        Wire.string(change, "oldUri"),
        Wire.string(change, "newUri"),
        Wire.optionalString(change, "previousFingerprint").orElse(null),
        Wire.string(change, "fingerprint"));
  }

  private static SolveGuard guard(Map<String, @Nullable Object> change) {
    var job = Wire.string(change, "job");
    var fingerprint = Wire.string(change, "fingerprint");
    if (change.size() != 4
        || !Long.valueOf(1).equals(change.get("version"))
        || !job.matches("[0-9a-f]{64}")
        || !fingerprint.matches("sha256:[0-9a-f]{64}"))
      throw new IllegalArgumentException(
          "Studio can’t read this solve condition. Update Studio and solve again.");
    return new SolveGuard(job, fingerprint);
  }

  private static DesignFile designFile(Map<String, @Nullable Object> change) {
    return new DesignFile(
        Wire.string(change, "uri"),
        (@Nullable Long) change.get("version"),
        (@Nullable String) change.get("fingerprint"),
        textEdits(change));
  }

  private static List<TextEdit> textEdits(Map<String, @Nullable Object> change) {
    var edits = new ArrayList<TextEdit>();
    for (Object edit : Wire.array(change, "edits"))
      edits.add(new TextEdit(Range.of(Wire.value(edit, "range")), Wire.string(edit, "newText")));
    return edits;
  }

  private static SolvedFile solvedFile(Map<String, @Nullable Object> change) {
    return new SolvedFile(
        Wire.string(change, "oldUri"),
        Wire.string(change, "newUri"),
        Wire.string(change, "designUri"),
        (@Nullable Long) change.get("version"),
        Wire.string(change, "designFingerprint"),
        (@Nullable String) change.get("previousFingerprint"),
        Wire.string(change, "solutionFingerprint"));
  }

  private static SolverStore solverStore(Map<String, @Nullable Object> change) {
    return new SolverStore(
        Wire.string(change, "directory"),
        Wire.string(change, "fingerprint"),
        Wire.string(change, "solutionFingerprint"),
        Wire.string(change, "designFingerprint"),
        Wire.array(change, "files").stream()
            .map(f ->
                new StoreFile(
                    Wire.string(f, "path"),
                    Wire.string(f, "oldUri"),
                    Wire.string(f, "newUri"),
                    Wire.string(f, "fingerprint")))
            .toList());
  }

  private static FileEdit fileEdit(Map<String, @Nullable Object> change) {
    var document = Wire.object(change, "textDocument");
    return new FileEdit(
        Wire.string(document, "uri"), (@Nullable Long) document.get("version"), textEdits(change));
  }
}
