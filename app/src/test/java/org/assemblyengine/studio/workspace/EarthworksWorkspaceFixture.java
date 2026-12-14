package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;

record EarthworksWorkspaceFixture(Path site, Path engine, String studioModuleDigest) {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  static EarthworksWorkspaceFixture copyTo(Path destination, String missingFixture)
      throws IOException {
    var source =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var engine = TestEngine.earthworksRuntime().resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(engine) && Files.isRegularFile(source.resolve("ae.lock")),
        missingFixture);
    try (var files = Files.walk(source)) {
      for (Path file : files.toList()) {
        var relative = source.relativize(file);
        // Jobs and plans belong to the source run. Each workspace starts with its own history.
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = destination.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    var site = destination.toRealPath();
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    return new EarthworksWorkspaceFixture(
        site, engine, ((String) pins.get("earthworks")).substring("sha256:".length()));
  }

  static StudioPreferences preferences(Path state, Path site, String consentDigest, Path engine)
      throws IOException {
    Files.createDirectories(state);
    if (consentDigest != null) {
      var consent = Files.createDirectories(state.resolve("extension-consent"));
      Files.writeString(consent.resolve(consentDigest + ".decision"), "allowed\n");
    }
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, engine != null);
    if (engine != null) preferences.setEnginePath(engine);
    return preferences;
  }

  static String selector(Path directory) throws IOException {
    try (Stream<Path> entries = Files.list(directory)) {
      return entries
          .map(path -> path.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .findFirst()
          .orElseThrow()
          .substring(0, 12);
    }
  }
}
