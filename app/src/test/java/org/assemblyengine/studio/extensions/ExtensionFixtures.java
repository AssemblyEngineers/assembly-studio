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
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.json.Json;

public final class ExtensionFixtures {
  private ExtensionFixtures() {}

  public static Path copy(Path target) throws Exception {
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

  /// Turn the temporary fixture into a world using its existing locked component bytes.
  public static WorldInspection.World world(Path site) throws Exception {
    Files.move(site.resolve(".ae"), site.resolve(".ae-world"));
    Files.move(site.resolve("ae.lock"), site.resolve("world.lock"));
    Files.delete(site.resolve("site.ae"));
    Files.writeString(site.resolve(WorldFormat.FORMAT), WorldFormat.newDeclaration("hall", "bay"));
    Files.writeString(site.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.createDirectory(site.resolve("bay"));
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,2,3] } }");
    return new WorldInspection.World(
        WorldFormat.read(site, "hall", "bay"),
        new WorldInspection.Assembly(
            "bay",
            "minecraft:overworld",
            new WorldInspection.Point(0, 0, 0),
            new WorldInspection.Point(1, 2, 3)),
        null);
  }

  static Map<String, byte[]> component(Path site) throws Exception {
    return component(site, "fixture.test");
  }

  private static Map<String, byte[]> component(Path site, String id) throws Exception {
    return component(site.resolve("ae.lock"), site.resolve(".ae/components"), id);
  }

  private static Map<String, byte[]> component(Path lockFile, Path components, String id)
      throws Exception {
    var lock = Json.object(Json.read(lockFile));
    String fingerprint = (String) Json.object(lock.get("components")).get(id);
    return entries(Files.readAllBytes(components.resolve(fingerprint.substring(7) + ".jar")));
  }

  /// Change one component's declaration and release, keeping all other pins and libraries.
  static void replace(Path site, String id, Map<String, Object> members, String release)
      throws Exception {
    boolean world = Files.exists(site.resolve("world.lock"));
    var lockFile = site.resolve(world ? "world.lock" : "ae.lock");
    var components = site.resolve(world ? ".ae-world/components" : ".ae/components");
    var entries = component(lockFile, components, id);
    var descriptor =
        Json.object(Json.parse(new String(entries.get("component.json"), StandardCharsets.UTF_8)));
    descriptor.putAll(members);
    entries.put("component.json", Json.encode(descriptor).getBytes(StandardCharsets.UTF_8));
    if (release.isEmpty()) {
      entries.remove("META-INF/MANIFEST.MF");
    } else {
      entries.put(
          "META-INF/MANIFEST.MF",
          ("Manifest-Version: 1.0\r\nImplementation-Version: " + release + "\r\n\r\n")
              .getBytes(StandardCharsets.UTF_8));
    }
    byte[] jar = archive(entries);
    String digest = LockedModules.digest(jar);
    Files.write(components.resolve(digest + ".jar"), jar);
    var lock = Json.object(Json.read(lockFile));
    Json.object(lock.get("components")).put(id, "sha256:" + digest);
    Files.writeString(lockFile, Json.encode(lock));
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
