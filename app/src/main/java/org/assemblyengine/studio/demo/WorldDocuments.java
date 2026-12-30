package org.assemblyengine.studio.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.SitePath;

/// The editor's physical paths. Only a module's private view translates them to legacy names.
final class WorldDocuments {
  static final Path WORLD_HEADER = Path.of("world.ae");
  static final Comparator<Path> ORDER =
      (left, right) ->
          Arrays.compare(
              SitePath.slashed(left).codePoints().toArray(),
              SitePath.slashed(right).codePoints().toArray());

  private final WorldInspection.World inspection;
  private final Path root;
  private final Path assembly;
  private final List<Path> headers;

  WorldDocuments(WorldInspection.World inspection) {
    this.inspection = inspection;
    root = inspection.format().root();
    assembly = Path.of(inspection.format().assembly());
    headers = List.of(WORLD_HEADER, assembly.resolve("assembly.ae"));
  }

  WorldInspection.World inspection() {
    return inspection;
  }

  List<Path> headers() {
    return headers;
  }

  DemoSite.Listing scan(long started, boolean includeText) {
    var visitor = new Visitor(includeText);
    try {
      DemoSite.checkScanInterrupted();
      inspection.checkCurrent();
      Files.walkFileTree(root, visitor);
      inspection.checkCurrent();
      DemoSite.checkScanInterrupted();
      visitor.designs.sort(ORDER);
      visitor.text.sort(ORDER);
      return new DemoSite.Listing(
          started, visitor.designs, includeText ? Optional.of(visitor.text) : Optional.empty());
    } catch (IOException e) {
      throw new UncheckedIOException(
          "Cannot list world files in " + root + ": " + e.getMessage(), e);
    }
  }

  private final class Visitor extends SimpleFileVisitor<Path> {
    private final boolean includeText;
    private final List<Path> designs = new ArrayList<>();
    private final List<Path> text = new ArrayList<>();

    Visitor(boolean includeText) {
      this.includeText = includeText;
    }

    @Override
    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
        throws IOException {
      DemoSite.checkScanInterrupted();
      if (dir.equals(root)) return FileVisitResult.CONTINUE;
      Path relative = root.relativize(dir);
      if (!visible(relative)) return FileVisitResult.SKIP_SUBTREE;
      if (relative.getNameCount() == 1 && !relative.equals(assembly)) {
        if (relative.toString().equalsIgnoreCase("index")
            || relative.toString().equalsIgnoreCase("receipts"))
          throw new IOException("Competing site records: " + dir);
        refuseMarker(dir.resolve("assembly.ae"));
        refuseMarker(dir.resolve("world.ae"));
        return FileVisitResult.SKIP_SUBTREE;
      }
      checkAssemblyDirectory(dir);
      return FileVisitResult.CONTINUE;
    }

    @Override
    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
      DemoSite.checkScanInterrupted();
      var relative = root.relativize(file);
      if (!visible(relative)) return FileVisitResult.CONTINUE;
      if (attrs.isSymbolicLink()) throw new IOException("Linked world path: " + file);
      if (!attrs.isRegularFile()) return FileVisitResult.CONTINUE;
      requireSingleLink(file);
      if (headers.contains(relative)) return FileVisitResult.CONTINUE;
      if (isDesign(relative)) designs.add(relative);
      else if (includeText && isText(relative) && DemoSite.textFile(root, file)) text.add(relative);
      return FileVisitResult.CONTINUE;
    }
  }

  private static void refuseMarker(Path marker) throws IOException {
    if (!Files.notExists(marker, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Competing world or assembly: " + marker);
  }

  private static void checkAssemblyDirectory(Path dir) throws IOException {
    refuseMarker(dir.resolve(".ae-world"));
  }

  /// A regular file can still be another name for a header or a private store entry.
  private static void requireSingleLink(Path file) throws IOException {
    try {
      if (!Integer.valueOf(1)
          .equals(Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS)))
        throw new IOException("Linked world path: " + file);
    } catch (UnsupportedOperationException | IllegalArgumentException unsupported) {
      throw new IOException("Cannot check links for world document: " + file, unsupported);
    }
  }

  private boolean visible(Path path) {
    if (path.isAbsolute() || !path.normalize().equals(path)) return false;
    for (var name : path) if (name.toString().startsWith(".")) return false;
    if (!path.startsWith(assembly)) return path.getNameCount() == 1;
    var local = assembly.relativize(path);
    if (local.toString().isEmpty()) return true;
    return !SitePath.caseVariant(local)
        && !local.startsWith(Path.of("data", "solved"))
        && !local.startsWith(Path.of("data", "stores"));
  }

  private boolean isDesign(Path path) {
    return path.startsWith(assembly)
        && visible(path)
        && !headers.contains(path)
        && DemoSite.isDesignFilePath(assembly.relativize(path));
  }

  private boolean isText(Path path) {
    if (!visible(path) || headers.contains(path) || isDesign(path)) return false;
    if (path.startsWith(assembly)) return true;
    return !path.toString().endsWith(".ae")
        && !path.toString().equalsIgnoreCase("ae.lock")
        && !path.toString().equalsIgnoreCase("world.lock")
        && !path.toString().equalsIgnoreCase("servers.json");
  }

  void checkDesign(Path path) {
    if (!isDesign(path)) throw new IllegalArgumentException("Not an assembly design: " + path);
  }

  void checkListing(DemoSite.Listing listing) {
    listing.files().forEach(this::checkDesign);
    for (var path : listing.textFiles().orElseGet(List::of))
      if (!isText(path)) throw new IllegalArgumentException("Not a world text file: " + path);
  }

  private SitePath.Observation observe(Path path) throws IOException {
    if (!headers.contains(path) && !isDesign(path) && !isText(path))
      throw new IOException("Not a world document: " + path);
    inspection.checkCurrent();
    var file = SitePath.observe(root, path);
    if (file == null || !file.attributes().isRegularFile())
      throw new NoSuchFileException(path.toString());
    if (!root.resolve(path)
        .toRealPath(LinkOption.NOFOLLOW_LINKS)
        .toString()
        .equals(root.resolve(path).toString()))
      throw new IOException("Wrong spelling for world document: " + path);
    checkDocument(path);
    return file;
  }

  private void checkDocument(Path path) throws IOException {
    requireSingleLink(root.resolve(path));
    for (Path dir = path.getParent(); dir != null; dir = dir.getParent())
      checkAssemblyDirectory(root.resolve(dir));
  }

  Path resolve(Path path) throws IOException {
    observe(path).verify();
    checkDocument(path);
    inspection.checkCurrent();
    return root.resolve(path);
  }

  String read(Path path) throws IOException {
    var bytes = observe(path).readBytes(Integer.MAX_VALUE - 8L);
    checkDocument(path);
    inspection.checkCurrent();
    return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
  }
}
