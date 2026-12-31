package org.assemblyengine.studio.documents;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.checkpoint.SiteFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.documents.StudioDocument.WorldSite;
import org.assemblyengine.studio.serve.WorkspaceEdit.LocalFile;
import org.jspecify.annotations.Nullable;

/// A workspace edit uses physical design names only. In particular it never treats either header as
/// an ordinary document, even when a module used the old spelling assembly.ae.
final class WorldDesigns {
  private final WorldSite site;
  private final WorldInspection.World world;
  private final Path assembly;

  WorldDesigns(WorldSite site) {
    this.site = site;
    world = site.world().orElseThrow();
    assembly = Path.of(world.format().assembly());
    if (!world.format().root().equals(site.root()))
      throw new IllegalArgumentException("World root mismatch.");
  }

  Path assembly() {
    return assembly;
  }

  SiteWriteLock lock() {
    return new SiteWriteLock(site.root(), world.format());
  }

  /// A set of new files can conflict even while the disk holds none of them. Check every directory
  /// spelling too, so two files cannot introduce distinct spellings of one folder.
  static void checkSet(Collection<Path> files) throws IOException {
    var spellings = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
    for (var file : files) {
      for (var part = file; part != null; part = part.getParent()) {
        var name = SitePath.slashed(part);
        var previous = spellings.putIfAbsent(name, name);
        if (previous != null && !previous.equals(name))
          throw new IOException("Conflicting design paths: " + previous + " and " + name);
      }
    }
    SitePath.requireNoFileDirectoryCollision(files.stream().map(SitePath::slashed).toList());
  }

  boolean rawData(Path file) {
    return file.startsWith(assembly)
        && SiteFiles.rawDataPath(SitePath.slashed(assembly.relativize(file)));
  }

  /// Only complete local proposals can touch data. Engine text edits still go through check().
  void checkLocal(Path file) throws IOException {
    if (!rawData(file)) {
      check(file);
      return;
    }
    SitePath.requireWritable(site.root().resolve(assembly), assembly.relativize(file));
    checkPhysical(file);
  }

  void checkCoverage(Map<Path, LocalFile> files) throws IOException {
    world.checkCurrent();
    var changes = new LinkedHashMap<String, @Nullable String>();
    for (var entry : files.entrySet())
      changes.put(SitePath.slashed(assembly.relativize(entry.getKey())), entry.getValue().text());
    SiteFiles.requireAssemblyCoverage(site.root().resolve(assembly), changes);
    world.checkCurrent();
  }

  /// Only a move's source step can reach a header. Ordinary workspace edits always call check().
  void checkMoveHeader(Path file, String repaired) throws IOException {
    if (!world.allowsHeaderMove(file)) throw outside(file);
    StudioDocument.checkWorldPath(site, file);
    if (file.equals(Path.of("world.ae")))
      DesignText.checkWorldHeader(repaired, world.format().world());
    else DesignText.assemblyDimension(repaired, world.assembly().name());
  }

  void check(Path file) throws IOException {
    checkName(file);
    checkPhysical(file);
  }

  private void checkPhysical(Path file) throws IOException {
    world.checkCurrent();
    var root = site.root();
    var observation = SitePath.observe(root, file);
    if (observation == null) {
      if (!Files.notExists(root.resolve(file), LinkOption.NOFOLLOW_LINKS) || mapped(file))
        throw outside(file);
      var taken = NewDesignFile.taken(root, file);
      if (taken != null) throw new IOException(taken);
    } else {
      if (!observation.attributes().isRegularFile()) throw outside(file);
      StudioDocument.checkWorldPath(site, file);
    }
    for (var folder = file.getParent(); folder != null; folder = folder.getParent()) {
      var path = root.resolve(folder);
      SitePath.checkAssemblyDirectory(path, path);
    }
    world.checkCurrent();
  }

  private void checkName(Path file) throws IOException {
    if (file.isAbsolute()
        || !file.normalize().equals(file)
        || !file.startsWith(assembly)
        || file.getNameCount() < 2) throw outside(file);
    var local = assembly.relativize(file);
    var spelling = SitePath.slashed(local);
    if (!Normalizer.isNormalized(spelling, Normalizer.Form.NFC)
        || !spelling.endsWith(".ae")
        || spelling.contains("\\")
        || spelling.contains(":")
        || spelling.chars().anyMatch(Character::isISOControl)
        || local.getName(0).toString().equalsIgnoreCase("data")
        || local.getName(0).toString().equalsIgnoreCase("assembly.ae")) throw outside(file);
    for (var part : local) if (part.toString().startsWith(".")) throw outside(file);
  }

  boolean mapped(Path file) {
    return assembly.relativize(file).toString().equals(world.format().renamedDesign());
  }

  StudioDocument openMoveHeader(Path file) throws IOException {
    if (!world.allowsHeaderMove(file)) throw outside(file);
    return StudioDocument.openWorld(site, file);
  }

  StudioDocument open(Path file) throws IOException {
    check(file);
    return StudioDocument.openWorld(site, file);
  }

  private static IOException outside(Path file) {
    return new IOException("Not an editable assembly design: " + file);
  }
}
