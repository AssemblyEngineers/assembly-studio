package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.serve.DesignCellsFile;

/// Studio's copy of a site's design from one moment: its design files, the data files they name,
/// the component stores declared for that checkpoint, and the Engine's design cells. It never
/// changes once taken. Paths are relative to the site, joined with `/`.
///
/// @param id the number the store gave it, which grows with each checkpoint taken
/// @param created when it was taken
/// @param designFiles every design file, sorted, with `site.ae` among them
/// @param dataFiles the data files a design file named, that existed then, sorted
/// @param knownData every file under `data/` then, named or not, sorted: a file that is not in this
///   list was created later, which is what a restore deletes
/// @param storePaths the declared component store directories, sorted
/// @param storeFiles every regular file under those directories at the time, sorted
/// @param digests the SHA-256 of each stored file as lowercase hex, by path
/// @param hasDesignCells whether the Engine's design cells for that moment were kept
/// @param directory where the copy lives in the store
public record Checkpoint(
    long id,
    Instant created,
    List<String> designFiles,
    List<String> dataFiles,
    List<String> knownData,
    List<String> storePaths,
    List<String> storeFiles,
    Optional<List<String>> solveDirectories,
    Map<String, String> digests,
    boolean hasDesignCells,
    Path directory) {
  /// The name of the design cells copy in a checkpoint's folder.
  static final String CELLS = "design-cells.json";

  public Checkpoint {
    designFiles = List.copyOf(designFiles);
    dataFiles = List.copyOf(dataFiles);
    knownData = List.copyOf(knownData);
    storePaths = List.copyOf(storePaths);
    storeFiles = List.copyOf(storeFiles);
    solveDirectories = solveDirectories.map(List::copyOf);
    digests = Map.copyOf(digests);
  }

  /// Whether this checkpoint holds a copy of the file at `path`.
  public boolean contains(String path) {
    return digests.containsKey(path);
  }

  /// The copy of the file at `path`, for a reader that wants the bytes as they were.
  ///
  /// @throws IllegalArgumentException if this checkpoint holds no such file
  public Path stored(String path) {
    if (!contains(path)) throw new IllegalArgumentException("Not in the checkpoint: " + path);
    return directory.resolve("files").resolve(path);
  }

  /// The text of the file at `path` as it was, in UTF-8.
  ///
  /// @throws IOException if the copy cannot be read
  /// @throws IllegalArgumentException if this checkpoint holds no such file
  public String text(String path) throws IOException {
    var bytes = observeStored(path).readBytes(Integer.MAX_VALUE);
    if (!SiteFiles.digest(new java.io.ByteArrayInputStream(bytes)).equals(digests.get(path)))
      throw new IOException("The checkpoint copy of " + path + " changed.");
    return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
  }

  SitePath.Observation observeStored(String path) throws IOException {
    var copy = stored(path);
    // Guard the checkpoint's own files directory and compare its identity around the read.
    return SiteFiles.required(directory, directory.relativize(copy));
  }

  /// The design cells of that moment, or empty when none were kept. Blocking file input: call it
  /// off the event dispatch thread.
  ///
  /// @throws IOException if the copy cannot be read
  /// @throws org.assemblyengine.studio.serve.MalformedReply if the copy is not a design cells file
  public Optional<DesignCellsFile> designCells() throws IOException {
    if (!hasDesignCells) return Optional.empty();
    return Optional.of(DesignCellsFile.readAt(directory.resolve(CELLS)));
  }
}
