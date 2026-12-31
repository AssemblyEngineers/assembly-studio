package org.assemblyengine.studio;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.stream.Stream;

/// A copy of the test extension's site with a design file of `test_link` elements and the world
/// snapshot and block list that `ae solve --stale` compiles against. The snapshot and block list
/// are the Earthworks fixture's (`build/fixture/.ae`), one stone, dirt and air chunk.
public final class LinkSite {
  public static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  public static final String SNAPSHOT =
      "6eb8a0c9f7f49cb351c994728667e83eb0ec3fa7ae64f79f6b62aed43e21df27";
  public static final String REGISTRY =
      "20ced67f5287ecf35f03f5d281ac188daf997b3ad0d44ba37c5bc0a31aba90f8";

  private LinkSite() {}

  /// The pinned runtime the test extension is built with.
  public static Path runtime() {
    return TestEngine.runtime();
  }

  /// Writes the site at `site`, with `links` as its `links.ae`.
  public static Path create(Path site, String links) throws IOException {
    var from = ROOT.resolve("fixtures/test-extension/site");
    try (Stream<Path> walk = Files.walk(from)) {
      for (var source : (Iterable<Path>) walk::iterator) {
        var target = site.resolve(from.relativize(source).toString());
        if (Files.isDirectory(source)) Files.createDirectories(target);
        else Files.copy(source, target);
      }
    }
    copyInputs(site);
    Files.writeString(site.resolve("links.ae"), links);
    return site.toRealPath();
  }

  /// Supply the saved inputs without adding a design file.
  public static void copyInputs(Path site) throws IOException {
    copy(SNAPSHOT + ".json", site.resolve(".ae/snapshots"));
    copy(REGISTRY + ".json", site.resolve(".ae/registry"));
  }

  private static void copy(String name, Path directory) throws IOException {
    Files.createDirectories(directory);
    try (InputStream in = LinkSite.class.getResourceAsStream("/stale-chain/" + name)) {
      Files.copy(Objects.requireNonNull(in), directory.resolve(name));
    }
  }
}
