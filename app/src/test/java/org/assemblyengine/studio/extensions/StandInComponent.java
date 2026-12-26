package org.assemblyengine.studio.extensions;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.json.Json;

/// Adds a component whose Studio part is [StandInModule] to a copy of a site.
public final class StandInComponent {
  private StandInComponent() {}

  /// Pins the component `id` beside what `site` already pins, and answers its digest. `requires`
  /// names the components it declares that it requires.
  public static String pin(Path site, String id, List<String> requires) throws Exception {
    return pin(site, id, requires, classes(StandInModule.class), StandInModule.class);
  }

  /// As [#pin], with a module that fails to start.
  public static String pinBroken(Path site, String id, List<String> requires) throws Exception {
    return pin(site, id, requires, classes(StandInModule.class), StandInModule.Broken.class);
  }

  /// As [#pin], with a module that lets events run while it starts, after publishing its pictures.
  public static String pinPumping(Path site, String id, List<String> requires) throws Exception {
    // Its start runs the stand-in's, so the jar holds that class and the ones nested in it.
    return pin(site, id, requires, classes(StandInModule.class), StandInModule.Pumping.class);
  }

  /// Pins a component without a Studio part, which only passes a requirement on.
  static String pinEngineOnly(Path site, String id, List<String> requires) throws Exception {
    return pin(site, id, requires, Map.of(), null);
  }

  private static String pin(
      Path site,
      String id,
      List<String> requires,
      Map<String, byte[]> studio,
      Class<? extends StudioModule> module)
      throws Exception {
    var descriptor = new LinkedHashMap<String, Object>();
    descriptor.put("id", id);
    descriptor.put("api", "0.5.17");
    descriptor.put("requires", requires);
    descriptor.put("exports", List.of());
    descriptor.put("entry", "fixture.standin.Entry");
    var entries = new LinkedHashMap<String, byte[]>();
    if (!studio.isEmpty()) {
      descriptor.put("studio", Map.of("api", StudioModule.API_VERSION, "entry", module.getName()));
      entries.put("META-INF/assembly/studio.jar", ExtensionFixtures.archive(studio));
    }
    entries.put("component.json", Json.encode(descriptor).getBytes(StandardCharsets.UTF_8));
    byte[] jar = ExtensionFixtures.archive(entries);
    String digest = LockedModules.digest(jar);
    Files.createDirectories(site.resolve(".ae/components"));
    Files.write(site.resolve(".ae/components/" + digest + ".jar"), jar);
    var lock = Json.object(Json.read(site.resolve("ae.lock")));
    Json.object(lock.get("components")).put(id, "sha256:" + digest);
    Files.writeString(site.resolve("ae.lock"), Json.encode(lock));
    return digest;
  }

  // The module's class and the ones nested in it, as the compiler wrote them.
  private static Map<String, byte[]> classes(Class<?> module)
      throws IOException, URISyntaxException {
    var simple = module.getSimpleName();
    var compiled = Path.of(module.getResource(simple + ".class").toURI()).getParent();
    var path = module.getPackageName().replace('.', '/') + "/";
    var entries = new LinkedHashMap<String, byte[]>();
    try (var files = Files.list(compiled)) {
      for (var file : files.sorted().toList()) {
        var name = file.getFileName().toString();
        if (name.equals(simple + ".class") || name.startsWith(simple + "$"))
          entries.put(path + name, Files.readAllBytes(file));
      }
    }
    return entries;
  }
}
