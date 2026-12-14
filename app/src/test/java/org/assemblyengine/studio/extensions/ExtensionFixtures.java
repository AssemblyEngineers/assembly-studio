package org.assemblyengine.studio.extensions;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.studio.json.Json;

final class ExtensionFixtures {
  private ExtensionFixtures() {}

  static Path copy(Path target) throws Exception {
    Path source = Path.of(System.getProperty("studio.root"), "fixtures/test-extension/site");
    try (var files = Files.walk(source)) {
      for (Path file : files.toList()) {
        Path destination = target.resolve(source.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(destination);
        else Files.copy(file, destination);
      }
    }
    return target;
  }

  static Map<String, byte[]> component(Path site) throws Exception {
    var lock = Json.object(Json.read(site.resolve("ae.lock")));
    String fingerprint = (String) Json.object(lock.get("components")).get("fixture.test");
    return entries(
        Files.readAllBytes(site.resolve(".ae/components/" + fingerprint.substring(7) + ".jar")));
  }

  static String pin(Path site, Map<String, byte[]> entries) throws Exception {
    byte[] jar = archive(entries);
    String digest = LockedModules.digest(jar);
    Files.createDirectories(site.resolve(".ae/components"));
    Files.write(site.resolve(".ae/components/" + digest + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        Json.encode(
            Map.of(
                "components", Map.of("fixture.test", "sha256:" + digest), "libraries", Map.of())));
    return digest;
  }

  static Map<String, byte[]> entries(byte[] jar) throws Exception {
    Map<String, byte[]> entries = new LinkedHashMap<>();
    try (var input = new ZipInputStream(new ByteArrayInputStream(jar), StandardCharsets.UTF_8)) {
      ZipEntry entry;
      while ((entry = input.getNextEntry()) != null)
        entries.put(entry.getName(), input.readAllBytes());
    }
    return entries;
  }

  static byte[] archive(Map<String, byte[]> entries) throws Exception {
    var output = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
      for (var entry : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue());
        zip.closeEntry();
      }
    }
    return output.toByteArray();
  }
}
