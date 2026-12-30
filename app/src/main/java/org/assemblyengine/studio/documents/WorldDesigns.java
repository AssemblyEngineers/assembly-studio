package org.assemblyengine.studio.documents;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.text.Normalizer;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.documents.StudioDocument.WorldSite;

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

  void check(Path file) throws IOException {
    world.checkCurrent();
    checkName(file);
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

  StudioDocument open(Path file) throws IOException {
    check(file);
    return StudioDocument.openWorld(site, file);
  }

  private static IOException outside(Path file) {
    return new IOException("Not an editable assembly design: " + file);
  }
}
