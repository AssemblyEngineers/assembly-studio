package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.assemblyengine.studio.demo.DemoSite;

/// Content, rather than checkout dates, identifies the saved design a plan command read.
final class DesignFingerprint {
  private DesignFingerprint() {}

  static String read(Path site) throws IOException {
    return read(site, DemoSite.scanFiles(site));
  }

  static String read(Path site, List<Path> files) throws IOException {
    if (files.isEmpty()) throw new IOException("The site has no design files.");
    try {
      var aggregate = MessageDigest.getInstance("SHA-256");
      var content = MessageDigest.getInstance("SHA-256");
      var buffer = new byte[8192];
      for (var relative : files.stream().sorted().toList()) {
        Path file = relative.isAbsolute() ? relative : site.resolve(relative);
        var name =
            site.toAbsolutePath()
                .normalize()
                .relativize(file.toAbsolutePath().normalize())
                .toString()
                .replace('\\', '/')
                .getBytes(StandardCharsets.UTF_8);
        aggregate.update(name);
        aggregate.update((byte) 0);
        content.reset();
        try (var input = Files.newInputStream(file)) {
          int count;
          while ((count = input.read(buffer)) != -1) content.update(buffer, 0, count);
        }
        aggregate.update(content.digest());
      }
      return HexFormat.of().formatHex(aggregate.digest());
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 is required by Java", impossible);
    }
  }
}
