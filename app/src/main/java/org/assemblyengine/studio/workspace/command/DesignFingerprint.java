package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.WorldPlanInputs;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Content identity of the local files used by a plan. The design listing supplies the source
/// files, the lock pins components and libraries, and the validated manifest supplies the exact
/// data paths. A store or asset that the manifest did not name is outside this identity.
final class DesignFingerprint {
  private static final Path LOCK = Path.of("ae.lock");

  private DesignFingerprint() {}

  record Source(String designs, @Nullable String lock, Set<Path> libraries) {}

  @FunctionalInterface
  interface ChangeTime {
    @Nullable FileTime read(Path path) throws IOException;
  }

  record Prepared(
      SiteScope scope,
      Source source,
      Instant beforeCommand,
      Map<String, FileDigest> knownData,
      @Nullable ChangeTime changeTime) {
    @Nullable String settle(Path site, PlanDesignInputs manifest) throws IOException {
      if (!scope.root().equals(site)) return null;
      var inputs = new Inputs(scope, changeTime);
      var after = inputs.source(designFiles(scope), beforeCommand);
      if (!source.equals(after)) return null;
      return inputs.fingerprint(after, manifest, this);
    }
  }

  static Prepared prepare(Path site, SiteState.@Nullable Planned previous) throws IOException {
    return prepare(SiteScope.legacy(site), previous);
  }

  static Prepared prepare(SiteScope scope, SiteState.@Nullable Planned previous)
      throws IOException {
    return prepare(scope, previous, changeTime(scope.root()));
  }

  static Prepared prepare(
      Path site, SiteState.@Nullable Planned previous, @Nullable ChangeTime changeTime)
      throws IOException {
    return prepare(SiteScope.legacy(site), previous, changeTime);
  }

  private static Prepared prepare(
      SiteScope scope, SiteState.@Nullable Planned previous, @Nullable ChangeTime changeTime)
      throws IOException {
    var before = Instant.now();
    var inputs = new Inputs(scope, changeTime);
    var source = inputs.source(designFiles(scope));
    boolean needsPrevious =
        changeTime == null || previous != null && previous.designFingerprint() == null;
    var known = needsPrevious ? inputs.previouslyNamed(previous) : Map.<String, FileDigest>of();
    return new Prepared(scope, source, before, known, changeTime);
  }

  static Source source(Path site, List<Path> designs) throws IOException {
    return new Inputs(site, changeTime(site)).source(designs);
  }

  /// Older preferences recorded only this portion of the identity.
  static String read(Path site, List<Path> designs) throws IOException {
    return new Inputs(site, changeTime(site)).designs(designs);
  }

  static String read(Path site) throws IOException {
    return read(site, designFiles(site));
  }

  static String read(Path site, Source source, PlanDesignInputs manifest) throws IOException {
    var fingerprint = new Inputs(site, changeTime(site)).fingerprint(source, manifest, null);
    // Only a prepared run leaves a result unsettled.
    return Objects.requireNonNull(fingerprint);
  }

  static String read(SiteScope scope, PlanDesignInputs manifest) throws IOException {
    var inputs = new Inputs(scope, changeTime(scope.root()));
    var source = inputs.source(designFiles(scope));
    return Objects.requireNonNull(inputs.fingerprint(source, manifest, null));
  }

  private static List<Path> designFiles(Path site) throws IOException {
    return designFiles(SiteScope.legacy(site));
  }

  private static List<Path> designFiles(SiteScope scope) throws IOException {
    try {
      var inspection = scope.inspection();
      if (inspection == null) return DemoSite.scanFiles(scope.root());
      var files = new ArrayList<>(DemoSite.scanFiles(inspection));
      files.add(Path.of("world.ae"));
      files.add(Path.of(inspection.assembly().name(), "assembly.ae"));
      return files;
    } catch (UncheckedIOException failure) {
      throw failure.getCause();
    }
  }

  static Instant sourceTime(Path site, List<Path> designs) throws IOException {
    if (designs.isEmpty()) throw new IOException("The site has no design files.");
    Instant latest = lockTime(site);
    for (var design : designs) {
      var time = modified(site, relative(site, design));
      if (time.isAfter(latest)) latest = time;
    }
    return latest;
  }

  static Instant lockTime(Path site) throws IOException {
    var lock = observe(site, LOCK);
    return lock == null ? Instant.MIN : modified(site, LOCK, lock);
  }

  static Instant modified(Path site, Path relative) throws IOException {
    return modified(site, relative, required(site, relative));
  }

  static Path dataPath(Path site, String name) throws IOException {
    try {
      return site.getFileSystem().getPath(name);
    } catch (InvalidPathException invalid) {
      throw new IOException("The plan names a data file this filesystem cannot read.", invalid);
    }
  }

  private static Instant modified(Path site, Path relative, SitePath.Observation file)
      throws IOException {
    if (!file.attributes().isRegularFile() || !Files.isReadable(site.resolve(relative)))
      throw new IOException("Cannot read " + relative + ".");
    return file.attributes().lastModifiedTime().toInstant();
  }

  private static Path relative(Path site, Path path) {
    return path.isAbsolute() ? site.toAbsolutePath().relativize(path) : path;
  }

  private static SitePath.Observation required(Path site, Path path) throws IOException {
    var file = observe(site, path);
    if (file == null) throw new NoSuchFileException(path.toString());
    return file;
  }

  private static SitePath.@Nullable Observation observe(Path site, Path path) throws IOException {
    try {
      return SitePath.observe(site, path);
    } catch (DirectoryIteratorException unreadable) {
      throw unreadable.getCause();
    }
  }

  private static final class Inputs {
    private final SiteScope scope;
    private final Path site;
    private final @Nullable ChangeTime changeTime;
    private final byte[] buffer = new byte[8192];

    Inputs(Path site, @Nullable ChangeTime changeTime) {
      this(SiteScope.legacy(site), changeTime);
    }

    Inputs(SiteScope scope, @Nullable ChangeTime changeTime) {
      this.scope = scope;
      this.site = scope.root();
      this.changeTime = changeTime;
    }

    Source source(List<Path> designs) throws IOException {
      return source(designs, null);
    }

    Source source(List<Path> designs, @Nullable Instant beforeCommand) throws IOException {
      String fingerprint = designs(designs, beforeCommand);
      var world = scope.world();
      var path = world == null ? LOCK : Path.of("world.lock");
      var lock = observe(site, path);
      var libraries =
          world != null && lock != null ? WorldPlanInputs.verifyLock(world, lock) : Set.<Path>of();
      return new Source(
          fingerprint,
          lock == null ? null : hex(sourceDigest(path, lock, beforeCommand)),
          libraries);
    }

    String designs(List<Path> designs) throws IOException {
      return designs(designs, null);
    }

    private String designs(List<Path> designs, @Nullable Instant beforeCommand) throws IOException {
      if (designs.isEmpty()) throw new IOException("The site has no design files.");
      var aggregate = sha256();
      for (var design : designs.stream().map(path -> relative(site, path)).sorted().toList()) {
        include(
            aggregate,
            SitePath.slashed(design),
            sourceDigest(design, required(site, design), beforeCommand));
      }
      return hex(aggregate.digest());
    }

    private byte[] sourceDigest(
        Path path, SitePath.Observation file, @Nullable Instant beforeCommand) throws IOException {
      var check = digest(path, file);
      if (beforeCommand != null
          && check.changed() != null
          && check.changed().toInstant().isAfter(beforeCommand))
        throw new IOException(path + " changed during Create plan.");
      return check.bytes();
    }

    @Nullable String fingerprint(
        Source source, PlanDesignInputs manifest, @Nullable Prepared prepared) throws IOException {
      var aggregate = sha256();
      // These bytes establish continuity with the run, not the Engine's canonical model hash.
      var world = scope.world();
      if (world != null) {
        include(aggregate, "world format 2", world.world().getBytes(StandardCharsets.UTF_8));
        include(aggregate, "assembly", world.assembly().getBytes(StandardCharsets.UTF_8));
      }
      // Separate this format from the legacy digest and distinguish an absent lock from any file.
      include(aggregate, "design files", HexFormat.of().parseHex(source.designs()));
      if (source.lock() != null)
        include(
            aggregate,
            world == null ? "ae.lock" : "world.lock",
            HexFormat.of().parseHex(source.lock()));
      var dataHashes = new HashMap<String, String>();
      for (var path : manifest.dataFiles()) {
        var relative = dataPath(site, path);
        boolean local = assemblyData(relative, source);
        var data = digest(relative, required(site, relative));
        if (prepared != null && !settled(path, data, prepared)) return null;
        include(aggregate, path, data.bytes());
        if (local) dataHashes.put(path, "sha256:" + hex(data.bytes()));
      }
      if (world != null) {
        var path = Path.of(".ae-world", "bindings", world.assembly() + ".json");
        var table = observe(site, path);
        if (prepared != null
            && table != null
            && !settled(SitePath.slashed(path), digest(path, table), prepared)) return null;
        var projection = WorldPlanInputs.bindings(world, table, dataHashes);
        if (projection != null) include(aggregate, SitePath.slashed(path), projection);
        scope.checkCurrent();
      }
      return hex(aggregate.digest());
    }

    /// Only assembly data has solution bindings. Library data still contributes its bytes to the
    /// plan, but must come from a folder verified against the world lock.
    private boolean assemblyData(Path relative, Source source) throws IOException {
      var world = scope.world();
      if (world == null) return false;
      if (relative.startsWith(Path.of(world.assembly(), "data"))) return true;
      if (source.libraries().stream()
          .noneMatch(folder -> relative.startsWith(folder.resolve("data"))))
        throw new IOException("Cannot establish the library inputs for this plan.");
      return false;
    }

    private static boolean settled(String path, FileDigest data, Prepared prepared) {
      var known = prepared.knownData().get(path);
      return known == null
          ? predates(data.changed(), prepared.beforeCommand())
          : known.sameRead(data);
    }

    Map<String, FileDigest> previouslyNamed(SiteState.@Nullable Planned previous) {
      var known = new HashMap<String, FileDigest>();
      var world = scope.world();
      String id =
          previous == null
              ? (world == null
                  ? PlanDesignInputs.newestPlan(site)
                  : PlanDesignInputs.newestPlan(world))
              : previous.planId();
      if (id == null) return Map.of();
      try {
        var manifest =
            world == null ? PlanDesignInputs.read(site, id) : PlanDesignInputs.read(world, id);
        for (var name : manifest.dataFiles()) {
          if (world == null || name.startsWith(world.assembly() + "/data/")) remember(known, name);
        }
        if (world != null) remember(known, ".ae-world/bindings/" + world.assembly() + ".json");
      } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
        // The next manifest may have removed the unreadable dependency.
      }
      return Map.copyOf(known);
    }

    private void remember(Map<String, FileDigest> known, String name) {
      try {
        var path = dataPath(site, name);
        known.put(name, digest(path, required(site, path)));
      } catch (IOException | SecurityException unreadable) {
        // The observation only covers paths that could actually be read.
      }
    }

    private FileDigest digest(Path path, SitePath.Observation file) throws IOException {
      var before = lastChange(path);
      var bytes = digestContents(file);
      if (!Objects.equals(before, lastChange(path)))
        throw new IOException(path + " changed while Studio read it.");
      var attrs = file.attributes();
      if (before == null
          && !attrs.lastModifiedTime().equals(required(site, path).attributes().lastModifiedTime()))
        throw new IOException(path + " changed while Studio read it.");
      return new FileDigest(bytes, before, attrs.lastModifiedTime(), attrs.fileKey());
    }

    private byte[] digestContents(SitePath.Observation file) throws IOException {
      try {
        return file.read(input -> {
          var content = sha256();
          int count;
          while ((count = input.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted())
              throw new InterruptedIOException("Reading design inputs was cancelled.");
            content.update(buffer, 0, count);
          }
          return content.digest();
        });
      } catch (DirectoryIteratorException unreadable) {
        throw unreadable.getCause();
      }
    }

    private @Nullable FileTime lastChange(Path path) throws IOException {
      return changeTime == null ? null : changeTime.read(site.resolve(path));
    }
  }

  private record FileDigest(
      byte[] bytes, @Nullable FileTime changed, FileTime modified, @Nullable Object key) {
    boolean sameRead(FileDigest other) {
      return Arrays.equals(bytes, other.bytes)
          && Objects.equals(changed, other.changed)
          && modified.equals(other.modified)
          && Objects.equals(key, other.key);
    }
  }

  private static @Nullable ChangeTime changeTime(Path site) {
    if (!site.getFileSystem().supportedFileAttributeViews().contains("unix")) return null;
    return file -> {
      try {
        return (FileTime) Files.getAttribute(file, "unix:ctime", LinkOption.NOFOLLOW_LINKS);
      } catch (UnsupportedOperationException unavailable) {
        return null;
      }
    };
  }

  /// A dependency learned from the result needs a change-time tick wholly before the run. A
  /// whole-second reading might stand for any time in that second. Use at most the precision
  /// visible in a subsecond reading, including the same margin at a tick boundary.
  static boolean predates(@Nullable FileTime changed, Instant launch) {
    if (changed == null) return false;
    var stamp = changed.toInstant();
    int tick = 1_000_000_000;
    while (stamp.getNano() % tick != 0) tick /= 10;
    return stamp.plusNanos(tick).isBefore(launch);
  }

  private static void include(MessageDigest aggregate, String name, byte[] digest) {
    aggregate.update(name.getBytes(StandardCharsets.UTF_8));
    aggregate.update((byte) 0);
    aggregate.update(digest);
  }

  private static String hex(byte[] digest) {
    return HexFormat.of().formatHex(digest);
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 is required by Java", impossible);
    }
  }
}
