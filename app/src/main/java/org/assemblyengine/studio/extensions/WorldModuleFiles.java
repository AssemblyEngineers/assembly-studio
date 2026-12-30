package org.assemblyengine.studio.extensions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Function;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.checkpoint.SiteFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.documents.DesignText;
import org.jspecify.annotations.Nullable;

/// A module sees only its assembly, the shared lock and libraries, and its own opaque store. All
/// names passed to the editor and to filesystem operations are relative to the world.
public final class WorldModuleFiles {
  private static final Path SITE = Path.of("site.ae");
  private static final Path LOCK = Path.of("ae.lock");
  private static final Path HEADER = Path.of("assembly.ae");
  private static final Path HIDDEN = Path.of(".ae");
  private static final Path SHARED = Path.of(".ae-world");
  private static final List<Path> RESERVED = List.of(SITE, LOCK, HIDDEN, SHARED);
  private static final Path LIBRARIES = HIDDEN.resolve("libraries");

  private final WorldInspection.World world;
  private final String component;
  private final Path root;
  private final Path assembly;
  private final Path store;
  private final @Nullable String renamed;

  public WorldModuleFiles(WorldInspection.World world, String component) {
    this.world = world;
    this.component = component;
    root = world.format().root();
    assembly = Path.of(world.format().assembly());
    store = HIDDEN.resolve(component);
    renamed = world.format().renamedDesign();
    if (!component.matches("[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)*")
        || List.of("libraries", "components", "jobs", "stores", "scene", "studio")
            .contains(component)) throw new IllegalArgumentException("Invalid module store name.");
  }

  /// Only element positions are qualified. Component IDs, settings and text are opaque.
  public String qualified(String element) {
    var prefix = assembly + ".";
    var local = element.startsWith(prefix) ? element.substring(prefix.length()) : element;
    if (!local.matches("[a-z][a-z0-9_]*")) throw outside();
    return prefix + local;
  }

  public String localName(String element) {
    var prefix = assembly + ".";
    if (!element.startsWith(prefix)) throw outside();
    return qualified(element).substring(prefix.length());
  }

  public Jobs.Subject localSubject(Jobs.Subject subject) {
    return new Jobs.Subject(
        localName(subject.element()), subject.member(), subject.row(), subject.field());
  }

  public String localPath(String physical) {
    var path = Path.of(physical);
    if (!path.normalize().equals(path)
        || !SitePath.slashed(path).equals(physical)
        || physical.contains("\\")
        || physical.chars().anyMatch(Character::isISOControl)) throw outside();
    var libraries = SHARED.resolve("libraries");
    if (path.startsWith(libraries)) {
      if (path.getNameCount() < 4 || !path.getName(2).toString().matches("[0-9a-f]{64}"))
        throw outside();
      return SitePath.slashed(LIBRARIES.resolve(libraries.relativize(path)));
    }
    if (!path.startsWith(assembly) || path.equals(assembly)) throw outside();
    var local = assembly.relativize(path);
    if (local.equals(HEADER)) throw outside();
    return local.toString().equals(renamed) ? HEADER.toString() : SitePath.slashed(local);
  }

  /// A proposal can also name ordinary data. The worker checks its references against the entire
  /// edit, since a design in the same proposal can introduce a new data file.
  public Path proposalPath(String name, boolean replacing) {
    if (SiteFiles.rawDataPath(name)) return assembly.resolve(name);
    return designPath(name, replacing);
  }

  public void checkProposalCoverage(Map<Path, @Nullable String> changes) throws IOException {
    var local = new LinkedHashMap<String, @Nullable String>();
    for (var entry : changes.entrySet())
      local.put(SitePath.slashed(assembly.relativize(entry.getKey())), entry.getValue());
    world.checkCurrent();
    SiteFiles.requireAssemblyCoverage(root.resolve(assembly), local);
    world.checkCurrent();
  }

  /// A design destination must round-trip. The only writable interpretation of assembly.ae is the
  /// existing, relocated design. Creation and moves cannot allocate that name.
  public Path designPath(String name, boolean replacing) {
    var logical = designName(name);
    if (logical.equals(HEADER)) {
      if (!replacing || renamed == null) throw outside();
      return assembly.resolve(renamed);
    }
    return assembly.resolve(logical);
  }

  private Path designName(String name) {
    var logical = Path.of(name);
    if (logical.isAbsolute()
        || !SitePath.slashed(logical).equals(name)
        || name.indexOf('\\') >= 0
        || name.indexOf(':') >= 0
        || name.chars().anyMatch(Character::isISOControl)
        || !name.endsWith(".ae")
        || logical.getName(0).toString().equalsIgnoreCase("data")
        || logical.startsWith(SITE)
        || logical.startsWith(LOCK)
        || logical.startsWith(HEADER) && !logical.equals(HEADER)
        || logical.getName(0).toString().equals(renamed)) throw outside();
    for (var part : logical) if (part.toString().startsWith(".")) throw outside();
    return logical;
  }

  /// On the worker, recheck the declaration and every existing ancestor, including links.
  public void checkProposalPath(String logical, Path target) throws IOException {
    read(
        Path.of(logical),
        () -> {
          var file = observe(Path.of(logical), target);
          if (file == null && logical.equals(HEADER.toString())) throw missing(HEADER);
          if (file != null && !file.attributes().isRegularFile()) throw outside();
          if (file == null && !Files.notExists(root.resolve(target), LinkOption.NOFOLLOW_LINKS))
            throw outside();
          return Boolean.TRUE;
        });
  }

  public String assembly() {
    return world.format().assembly();
  }

  String assemblyHeader() {
    return SitePath.slashed(assembly.resolve(HEADER));
  }

  Jobs jobs(Jobs host) {
    return new Jobs() {
      @Override
      public OwnedJob start(Request request) {
        var args = new LinkedHashMap<>(request.arguments());
        args.computeIfPresent("element", (key, value) -> qualified(value));
        args.computeIfPresent("path", (key, value) -> SitePath.slashed(designPath(value, true)));
        return host.start(new Request(request.jobId(), args, request.stopReasonsForBuilders()));
      }

      @Override
      public OwnedJob startSurvey(SurveyRequest request) {
        return host.startSurvey(
            new SurveyRequest(
                request.jobId(),
                request.area(),
                request.settings(),
                SitePath.slashed(designPath(request.path(), true))));
      }

      @Override
      public void solveOutOfDate() {
        host.solveOutOfDate();
      }

      @Override
      public Optional<StopAge> latestStop(String element) {
        return host.latestStop(qualified(element));
      }
    };
  }

  String checkpointPath(String directory) {
    var logical = Path.of(directory);
    if (!logical.startsWith(store) && !logical.equals(Path.of("data", "stores", component)))
      throw outside();
    return SitePath.slashed(
        logical.startsWith(store) ? privateStore(logical) : assembly.resolve(logical));
  }

  List<String> list(Path logical) throws IOException {
    return read(
        logical,
        () -> {
          var names = new TreeSet<String>();
          if (logical.equals(HIDDEN)) {
            addIfPresent(names, LIBRARIES);
            addIfPresent(names, store);
          } else {
            if (logical.equals(SITE)) throw new NotDirectoryException(SITE.toString());
            var target = physical(logical);
            var directory = required(logical, target);
            if (!directory.attributes().isDirectory())
              throw new NotDirectoryException(logical.toString());
            try (var stream = ConfinedFiles.openDirectory(root.resolve(target))) {
              for (var child : stream) {
                var name = child.getFileName().toString();
                if (logical.toString().isEmpty()) {
                  if (name.equals(HEADER.toString())) continue;
                  if (name.equals(renamed)) name = HEADER.toString();
                }
                var entry = logical.resolve(name);
                if (visible(entry)) names.add(SitePath.slashed(entry));
              }
            }
            verify(logical, target, directory);
            if (logical.toString().isEmpty()) {
              names.add(SITE.toString());
              names.add(HIDDEN.toString());
              addIfPresent(names, LOCK);
            }
          }
          return List.copyOf(names);
        });
  }

  private void addIfPresent(TreeSet<String> names, Path logical) throws IOException {
    if (observe(logical, physical(logical)) != null) names.add(SitePath.slashed(logical));
  }

  private boolean visible(Path logical) throws IOException {
    if (logical.toString().contains("\\") || SitePath.caseVariant(logical)) return false;
    try {
      return observe(logical, physical(logical)) != null;
    } catch (IllegalArgumentException outside) {
      return false;
    }
  }

  byte[] bytes(Path logical, int limit) throws IOException {
    return read(
        logical,
        () -> {
          if (logical.equals(SITE)) {
            var bytes = header(null).getBytes(StandardCharsets.UTF_8);
            if (limit < 0) throw new IllegalArgumentException("Negative read limit");
            if (bytes.length > limit) throw new IOException("site.ae exceeds the byte limit.");
            return bytes;
          }
          var target = physical(logical);
          var file = required(logical, target);
          if (!file.attributes().isRegularFile())
            throw new IOException("A regular site file is required");
          if (limit < 0) throw new IllegalArgumentException("Negative read limit");
          if (file.attributes().size() > limit)
            throw new IOException(logical + " exceeds the byte limit.");
          var bytes = ConfinedFiles.readBytes(root.resolve(target), limit);
          verify(logical, target, file);
          return bytes;
        });
  }

  String text(Path logical, int limit, @Nullable Function<Path, Optional<String>> editor)
      throws IOException {
    return read(
        logical,
        () -> {
          if (editor != null
              && (!logical.toString().endsWith(".ae")
                  || logical.startsWith("data")
                  || logical.startsWith(store)))
            throw new IllegalArgumentException("A design file is required.");
          var text =
              logical.equals(SITE)
                  ? header(editor)
                  : content(logical, physical(logical), limit, editor);
          if (text.length() > limit)
            throw ModuleContext.exceedsDisplayLimit(SitePath.slashed(logical), limit);
          return text;
        });
  }

  private String header(@Nullable Function<Path, Optional<String>> editor) throws IOException {
    return DesignText.siteHeader(
        world.format().world(),
        world.format().assembly(),
        content(SITE, Path.of("world.ae"), Integer.MAX_VALUE, editor),
        content(SITE, assembly.resolve(HEADER), Integer.MAX_VALUE, editor));
  }

  private String content(
      Path logical, Path target, int limit, @Nullable Function<Path, Optional<String>> editor)
      throws IOException {
    var file = observe(logical, target);
    if (file == null) {
      // Only an ordinary open design can outlive its file. Never substitute the new header.
      if (editor == null
          || logical.equals(HEADER)
          || logical.equals(SITE)
          || !Files.notExists(root.resolve(target), LinkOption.NOFOLLOW_LINKS)
          || SitePath.observe(root, Objects.requireNonNull(target.getParent())) == null)
        throw missing(logical);
      return editor.apply(target).orElseThrow(() -> missing(logical));
    }
    if (!file.attributes().isRegularFile())
      throw new IOException("A regular site file is required");
    var buffer = editor == null ? Optional.<String>empty() : editor.apply(target);
    if (buffer.isPresent()) {
      verify(logical, target, file);
      return buffer.get();
    }
    try (var directory =
            ConfinedFiles.openDirectory(Objects.requireNonNull(root.resolve(target).getParent()));
        var channel = ConfinedFiles.openFile(directory, target)) {
      var text = ModuleContext.decodeUtf8(channel, SitePath.slashed(logical), limit);
      verify(logical, target, file);
      return text;
    }
  }

  private Path physical(Path path) throws IOException {
    ModuleContext.checkPrivateDirectory(path, component);
    if (path.equals(LOCK)) return Path.of("world.lock");
    if (path.startsWith(LOCK) || path.startsWith(SITE))
      throw new NotDirectoryException(path.toString());
    if (path.equals(HEADER)) {
      if (renamed == null) throw missing(path);
      return assembly.resolve(renamed);
    }
    if (path.startsWith(HEADER)) throw new NotDirectoryException(path.toString());
    if (path.startsWith(LIBRARIES)) return SHARED.resolve(HIDDEN.relativize(path));
    if (path.startsWith(store)) return privateStore(path);
    if (path.startsWith(HIDDEN)
        || path.startsWith(SHARED)
        || path.startsWith("world.lock")
        || path.getName(0).toString().equals(renamed)) throw outside();
    return assembly.resolve(path);
  }

  private Path privateStore(Path path) {
    return SHARED.resolve("studio").resolve(assembly).resolve(HIDDEN.relativize(path));
  }

  private SitePath.Observation required(Path logical, Path target) throws IOException {
    var file = observe(logical, target);
    if (file == null) throw missing(logical);
    return file;
  }

  private SitePath.@Nullable Observation observe(Path logical, Path target) throws IOException {
    if (SitePath.caseVariant(logical)) return null;
    Path prefix = root;
    var absolute = root.resolve(target);
    for (var segment : target) {
      prefix = prefix.resolve(segment);
      if (Files.isSymbolicLink(prefix)) throw outside();
      if (!prefix.equals(absolute) && Files.isRegularFile(prefix, LinkOption.NOFOLLOW_LINKS))
        throw new NotDirectoryException(SitePath.slashed(logical));
    }
    var file = SitePath.observe(root, target);
    checkBoundary(logical, target, file);
    if (file == null) return null;
    if (!absolute.toRealPath(LinkOption.NOFOLLOW_LINKS).endsWith(target)) throw outside();
    if (ModuleContext.solverStore(logical)
        && logical.getNameCount() == 5
        && file.attributes().isDirectory()) throw outside();
    return file;
  }

  private void checkBoundary(Path logical, Path target, SitePath.@Nullable Observation file)
      throws IOException {
    if (file != null && file.attributes().isRegularFile())
      SitePath.requireSingleLink(root.resolve(target), logical);
    if (!target.startsWith(assembly)) return;
    var directory = file != null && file.attributes().isDirectory() ? target : target.getParent();
    while (directory != null) {
      SitePath.checkAssemblyDirectory(root.resolve(directory), assembly.relativize(directory));
      directory = directory.getParent();
    }
  }

  private void verify(Path logical, Path target, SitePath.Observation file) throws IOException {
    file.verify();
    checkBoundary(logical, target, file);
  }

  private interface Read<T> {
    T get() throws IOException;
  }

  private <T> T read(Path logical, Read<T> operation) throws IOException {
    try {
      world.checkCurrent();
      for (var reserved : RESERVED) {
        if (!Files.notExists(root.resolve(assembly).resolve(reserved), LinkOption.NOFOLLOW_LINKS))
          throw conflict(reserved);
      }
      var result = operation.get();
      world.checkCurrent();
      return result;
    } catch (NoSuchFileException missing) {
      throw missing(logical);
    } catch (NotDirectoryException file) {
      throw new NotDirectoryException(SitePath.slashed(logical));
    } catch (AccessDeniedException denied) {
      throw ModuleContext.storeAccessFailure(
          logical, new AccessDeniedException(SitePath.slashed(logical)));
    } catch (SitePath.ReadFailure failure) {
      throw new IOException("Studio can’t read " + SitePath.slashed(logical) + ".");
    }
  }

  private static NoSuchFileException missing(Path logical) {
    return new NoSuchFileException(SitePath.slashed(logical));
  }

  private static IOException conflict(Path logical) {
    return new IOException("Conflicting site path: " + logical);
  }

  private static IllegalArgumentException outside() {
    return new IllegalArgumentException("This site path is not readable.");
  }
}
