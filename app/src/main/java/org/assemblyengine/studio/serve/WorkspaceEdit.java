package org.assemblyengine.studio.serve;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.json.Json;

/// The edit `ae serve` offers: what to write to the site's files for a printed value, a committed
/// tool session or an accepted job. Studio shows it and applies it as a local document change; it
/// never reaches a world.
///
/// @param changes the changes in contract order; a solve contains no text edits
public record WorkspaceEdit(List<Change> changes) {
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
      var range = Json.object(json);
      return new Range(Position.of(range.get("start")), Position.of(range.get("end")));
    }
  }

  /// A replacement of one range of a file's text.
  public record TextEdit(Range range, String newText) {}

  /// One change of an edit.
  public sealed interface Change permits FileEdit, SolvedFile, SolverStore, LocalFile {}

  public record SolvedFile(
      String oldUri,
      String newUri,
      String designUri,
      Long version,
      String designFingerprint,
      String previousFingerprint,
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
  public record FileEdit(String uri, Long version, List<TextEdit> edits) implements Change {
    public FileEdit {
      edits = List.copyOf(edits);
    }
  }

  /// A host-local complete-document operation, never decoded from the Engine's wire format. Null
  /// original text means create; null replacement text means delete. For an open document,
  /// `version` and `expectedText` identify its buffer and `diskText` identifies the saved file.
  public record LocalFile(
      String uri, Long version, String expectedText, String diskText, String text)
      implements Change {}

  static WorkspaceEdit of(Object json) {
    var changes = new ArrayList<Change>();
    for (Object item : Wire.array(json, "documentChanges")) {
      var change = Json.object(item);
      if ("solvedFile".equals(change.get("kind"))) {
        changes.add(
            new SolvedFile(
                Wire.string(change, "oldUri"),
                Wire.string(change, "newUri"),
                Wire.string(change, "designUri"),
                (Long) change.get("version"),
                Wire.string(change, "designFingerprint"),
                (String) change.get("previousFingerprint"),
                Wire.string(change, "solutionFingerprint")));
        continue;
      }
      if ("solverStore".equals(change.get("kind"))) {
        changes.add(
            new SolverStore(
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
                    .toList()));
        continue;
      }
      if (change.containsKey("kind"))
        throw new IllegalArgumentException("Studio cannot apply this kind of file change.");
      var edits = new ArrayList<TextEdit>();
      for (Object edit : Wire.array(change, "edits"))
        edits.add(
            new TextEdit(Range.of(Json.object(edit).get("range")), Wire.string(edit, "newText")));
      var document = Wire.object(change, "textDocument");
      changes.add(
          new FileEdit(Wire.string(document, "uri"), (Long) document.get("version"), edits));
    }
    return new WorkspaceEdit(changes);
  }
}
