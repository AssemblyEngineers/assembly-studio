package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.jspecify.annotations.Nullable;

/// Studio's copy of a site's design from one moment: its design files, the data files they name,
/// every kit file under `data/`, the component stores declared for that checkpoint, and the
/// Engine's design cells. It never changes once taken. Paths are relative to the site, joined with
/// `/`.
///
/// @param id the number the store gave it, which grows with each checkpoint taken
/// @param created when it was taken
/// @param designFiles every design file, sorted, with `site.ae` among them
/// @param dataFiles the data files a design file named, that existed then, and every kit file under
///   `data/`, sorted. A checkpoint from before Studio kept every kit holds only the named ones
/// @param knownData every file under `data/` then, named or not, sorted: a file that is not in this
///   list was created later, which is what a restore deletes. It lists the links under `data/`
///   whose names say they are kits too, and the links to folders there, each ending in `/`
/// @param storePaths the declared component store directories, sorted
/// @param storeFiles every regular file under those directories at the time, sorted
/// @param digests the SHA-256 of each stored file as lowercase hex, by path
/// @param hasDesignCells whether the Engine's design cells for that moment were kept
/// @param directory where the copy lives in the store
/// @param everyKit whether it was taken to hold every kit it could. An earlier one knows only the
///   kits a design named, so a restore from it deletes no other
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
    Path directory,
    boolean everyKit) {
  /// The name of the design cells copy in a checkpoint's folder.
  static final String CELLS = "design-cells.json";

  private static final String MANIFEST = "manifest.json";
  private static final int LEGACY_FORMAT = 1;
  // Data files were only those a design named.
  private static final int NAMED_DATA_FORMAT = 2;
  private static final int FORMAT = 3;
  static final int WORLD_FORMAT = 4;

  public Checkpoint {
    designFiles = List.copyOf(designFiles);
    dataFiles = List.copyOf(dataFiles);
    knownData = List.copyOf(knownData);
    storePaths = List.copyOf(storePaths);
    storeFiles = List.copyOf(storeFiles);
    solveDirectories = solveDirectories.map(List::copyOf);
    digests = Map.copyOf(digests);
  }

  /// A fresh draft can capture a new design preview without changing the files it covers.
  boolean sameFiles(Checkpoint other) {
    return designFiles.equals(other.designFiles)
        && dataFiles.equals(other.dataFiles)
        && knownData.equals(other.knownData)
        && storePaths.equals(other.storePaths)
        && storeFiles.equals(other.storeFiles)
        && solveDirectories.equals(other.solveDirectories)
        && everyKit == other.everyKit
        && digests.equals(other.digests);
  }

  /// Whether this checkpoint holds a copy of the file at `path`.
  public boolean contains(String path) {
    return digests.containsKey(path);
  }

  /// Whether `path` was behind a link when this checkpoint was taken, so that it did not look
  /// there.
  boolean behindLink(String path) {
    return knownData.stream().anyMatch(known -> known.endsWith("/") && path.startsWith(known));
  }

  /// The copy of the file at `path`, for a reader that wants the bytes as they were.
  ///
  /// @throws IllegalArgumentException if this checkpoint holds no such file
  public Path stored(String path) {
    if (!contains(path)) throw new IllegalArgumentException("Not in the checkpoint: " + path);
    return directory.resolve("files").resolve(path);
  }

  /// Whether the stored copy of the file at `path` still has the bytes the manifest lists.
  boolean readable(String path) {
    try (var in = Files.newInputStream(stored(path))) {
      return SiteFiles.digest(in).equals(digests.get(path));
    } catch (IOException gone) {
      return false;
    }
  }

  /// Whether nothing is left to put the file at `path` back from: its stored copy is gone or holds
  /// other bytes. A copy that only cannot be read now is not lost.
  boolean lost(String path) {
    try (var in = Files.newInputStream(stored(path))) {
      return !SiteFiles.digest(in).equals(digests.get(path));
    } catch (NoSuchFileException gone) {
      return true;
    } catch (IOException later) {
      return false;
    }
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

  /// Reads the manifest of the checkpoint in `directory`. Format 1 manifests have no component
  /// stores, and formats 1 and 2 list only the kits a design named; any other unknown format is
  /// refused. Every entry must be a plain path inside `site`, covered by its category, and named
  /// once.
  ///
  /// @throws IOException if the manifest is missing, unreadable or breaks one of those rules
  static Checkpoint read(Path site, long id, Path directory, @Nullable WorldCheckpoint world)
      throws IOException {
    var manifest = directory.resolve(MANIFEST);
    try {
      var json = Json.object(Objects.requireNonNull(Json.read(manifest)));
      var format = json.get("format");
      boolean legacy = Long.valueOf(LEGACY_FORMAT).equals(format);
      if (world != null) world.checkManifest(json);
      else if (!legacy
          && !Long.valueOf(NAMED_DATA_FORMAT).equals(format)
          && !Long.valueOf(FORMAT).equals(format))
        throw new IOException("Unknown checkpoint format in " + manifest);
      var digests = new LinkedHashMap<String, String>();
      var design =
          readEntries(
              site,
              json.get("design"),
              digests,
              world == null ? SiteFiles::designPath : world::design);
      var data =
          readEntries(
              site,
              json.get("data"),
              digests,
              world == null ? SiteFiles::namedDataPath : world::data);
      var directories =
          legacy ? List.<String>of() : readStores(strings(json.get("store_paths")), world);
      var stored =
          legacy
              ? List.<String>of()
              : readEntries(
                  site,
                  json.get("store"),
                  digests,
                  path -> SiteFiles.coveringStore(directories, path) != null);
      return new Checkpoint(
          id,
          Instant.parse((String) Objects.requireNonNull(json.get("created"))),
          design,
          data,
          strings(json.get("known_data")),
          directories,
          stored,
          json.containsKey("solve_directories")
              ? Optional.of(readSolveDirectories(json.get("solve_directories"), world))
              : Optional.empty(),
          digests,
          (Boolean) Objects.requireNonNull(json.get("design_cells")),
          directory,
          world != null || Long.valueOf(FORMAT).equals(format));
    } catch (RuntimeException unreadable) {
      throw new IOException("The checkpoint " + id + " is unreadable: " + manifest, unreadable);
    }
  }

  private static List<String> readStores(
      List<String> directories, @Nullable WorldCheckpoint world) {
    if (world == null) return SiteFiles.storePaths(directories);
    return directories.stream().map(world::privateDirectory).distinct().sorted().toList();
  }

  private static List<String> strings(@Nullable Object json) {
    var all = new ArrayList<String>();
    for (var item : Json.array(Objects.requireNonNull(json)))
      all.add((String) Objects.requireNonNull(item));
    return all;
  }

  private static List<String> readSolveDirectories(
      @Nullable Object values, @Nullable WorldCheckpoint world) throws IOException {
    var directories = strings(values);
    for (var path : directories)
      if (!(world == null ? SiteFiles.solveDirectory(path) : world.directory(path)))
        throw new IOException("Invalid checkpoint folder: " + path);
    return directories;
  }

  private static List<String> readEntries(
      Path site,
      @Nullable Object json,
      LinkedHashMap<String, String> digests,
      Predicate<String> covered)
      throws IOException {
    var paths = new ArrayList<String>();
    for (var item : Json.array(Objects.requireNonNull(json))) {
      var entry = Json.object(Objects.requireNonNull(item));
      var path = (String) Objects.requireNonNull(entry.get("path"));
      SiteFiles.inside(site, path);
      if (!covered.test(path) || digests.containsKey(path))
        throw new IOException("Invalid checkpoint file: " + path);
      paths.add(path);
      digests.put(path, (String) Objects.requireNonNull(entry.get("sha256")));
    }
    paths.sort(Comparator.naturalOrder());
    return paths;
  }

  /// Writes this checkpoint's manifest into its folder. The store writes it last, so a folder
  /// without one is not a checkpoint.
  void writeManifest(@Nullable WorldCheckpoint world) throws IOException {
    StoreFiles.replace(directory.resolve(MANIFEST), manifestText(world));
  }

  /// The manifest's exact text.
  String manifestText() {
    return manifestText(null);
  }

  private String manifestText(@Nullable WorldCheckpoint world) {
    var out = new StringBuilder("{\"format\":").append(world == null ? FORMAT : WORLD_FORMAT);
    if (world != null) {
      out.append(",\"world\":").append(StoreFiles.quote(world.world().world()));
      out.append(",\"bindings\":").append(StoreFiles.quote(world.table()));
    }
    out.append(",\"id\":").append(id);
    out.append(",\"created\":").append(StoreFiles.quote(created.toString()));
    out.append(",\"design\":").append(entries(designFiles));
    out.append(",\"data\":").append(entries(dataFiles));
    out.append(",\"known_data\":").append(StoreFiles.list(knownData));
    out.append(",\"store_paths\":").append(StoreFiles.list(storePaths));
    out.append(",\"store\":").append(entries(storeFiles));
    solveDirectories.ifPresent(
        dirs -> out.append(",\"solve_directories\":").append(StoreFiles.list(dirs)));
    out.append(",\"design_cells\":").append(hasDesignCells);
    return out.append("}\n").toString();
  }

  private String entries(List<String> paths) {
    var out = new StringBuilder("[");
    for (var path : paths) {
      if (out.length() > 1) out.append(',');
      out.append("{\"path\":")
          .append(StoreFiles.quote(path))
          .append(",\"sha256\":")
          .append(StoreFiles.quote(Objects.requireNonNull(digests.get(path))))
          .append('}');
    }
    return out.append(']').toString();
  }
}
