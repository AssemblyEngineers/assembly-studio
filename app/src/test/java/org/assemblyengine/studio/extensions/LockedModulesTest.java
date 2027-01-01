package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.swing.SwingUtilities;
import javax.tools.ToolProvider;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.assemblyengine.studio.testkit.StudioModuleChecks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LockedModulesTest {
  @TempDir Path temporary;

  @Test
  void worldDiscoveryUsesTheSharedLockAndComponentsWithoutALegacyRoot() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    Files.move(site.resolve(".ae"), site.resolve(".ae-world"));
    Files.move(site.resolve("ae.lock"), site.resolve("world.lock"));
    Files.delete(site.resolve("site.ae"));
    Files.writeString(
        site.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(site.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.createDirectory(site.resolve("bay"));
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,2,3] } }");
    var world =
        new WorldInspection.World(
            WorldFormat.read(site, "hall", "bay"),
            new WorldInspection.Assembly(
                "bay",
                "minecraft:overworld",
                new WorldInspection.Point(0, 0, 0),
                new WorldInspection.Point(1, 2, 3)),
            null);
    var snapshot = LockedModules.read(site, temporary.resolve("cache"), world);
    assertTrue(snapshot.notices().isEmpty(), snapshot.notices()::toString);
    assertEquals("fixture.test", snapshot.modules().getFirst().name());
    assertEquals(snapshot.lockFingerprint(), LockedModules.lockFingerprint(site, world));
    Files.delete(site.resolve("world.lock"));
    assertTrue(LockedModules.lockFingerprint(site, world).isEmpty());
    assertFalse(Files.exists(site.resolve(".ae")));
    assertFalse(Files.exists(site.resolve("ae.lock")));
  }

  @Test
  void discoveryLeavesBothReleaseDeclarationsToTheEngine() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    StandInComponent.pin(site, "pulse", List.of());
    ExtensionFixtures.replace(
        site,
        "fixture.test",
        Map.of("requires", List.of("pulse"), "minimumVersions", Map.of("pulse", "2.0.0")),
        "1.0.0");
    Path cache = temporary.resolve("cache");
    for (String release : List.of("1.9.0", "2.0.0", "3.0.0", "")) {
      ExtensionFixtures.replace(site, "pulse", Map.of("compatibleSince", "3.0.0"), release);
      var snapshot = LockedModules.read(site, cache);
      assertTrue(snapshot.notices().isEmpty(), snapshot.notices()::toString);
      assertEquals(
          List.of("pulse", "fixture.test"),
          snapshot.modules().stream().map(LockedModules.Module::name).toList());
      assertEquals(snapshot.lockFingerprint(), LockedModules.lockFingerprint(site));
    }
  }

  @Test
  void realFixtureExtractsByVerifiedNestedDigestAndRepairsCorruptCache() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    Path cache = temporary.resolve("cache");
    var snapshot = LockedModules.read(site, cache);
    assertTrue(snapshot.notices().isEmpty(), snapshot.notices()::toString);
    var module = snapshot.modules().getFirst();
    assertEquals("fixture.test", module.name());
    assertEquals(module.nestedDigest() + ".jar", module.cachedJar().getFileName().toString());
    byte[] nested = ExtensionFixtures.component(site).get("META-INF/assembly/studio.jar");
    assertArrayEquals(nested, Files.readAllBytes(module.cachedJar()));
    assertEquals(
        module.nestedDigest(), LockedModules.digest(Files.readAllBytes(module.cachedJar())));
    Files.writeString(module.cachedJar(), "corrupt cached bytes");
    var repaired = LockedModules.read(site, cache);
    assertTrue(repaired.notices().isEmpty());
    assertArrayEquals(nested, Files.readAllBytes(repaired.modules().getFirst().cachedJar()));
  }

  @Test
  void aRequiredModuleComesBeforeTheOneThatRequiresItAndThenTheLowerId() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    StandInComponent.pin(site, "zeta", List.of());
    StandInComponent.pin(site, "alpha", List.of("bridge"));
    // Passes alpha's requirement of zeta on, with no Studio part of its own.
    StandInComponent.pinEngineOnly(site, "bridge", List.of("zeta"));
    StandInComponent.pin(site, "beta", List.of());
    assertEquals(
        List.of("beta", "fixture.test", "zeta", "alpha"), names(site, temporary.resolve("cache")));
  }

  @Test
  void componentsThatRequireEachOtherAreStillAllListed() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    StandInComponent.pin(site, "first", List.of("second"));
    StandInComponent.pin(site, "second", List.of("first"));
    assertEquals(
        List.of("fixture.test", "first", "second"), names(site, temporary.resolve("cache")));
  }

  @Test
  void aModuleThatOnlyRequiresACycleStillComesAfterIt() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    StandInComponent.pin(site, "alpha", List.of("mid"));
    StandInComponent.pin(site, "mid", List.of("north"));
    StandInComponent.pin(site, "north", List.of("mid"));
    assertEquals(
        List.of("fixture.test", "mid", "north", "alpha"), names(site, temporary.resolve("cache")));
  }

  private static List<String> names(Path site, Path cache) throws Exception {
    return LockedModules.read(site, cache).modules().stream()
        .map(LockedModules.Module::name)
        .toList();
  }

  @Test
  void fingerprintMismatchRefusesBeforeReadingMetadataOrExtractingAnything() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var lock = Json.object(Json.read(site.resolve("ae.lock")));
    String fingerprint = (String) Json.object(lock.get("components")).get("fixture.test");
    Path jar = site.resolve(".ae/components/" + fingerprint.substring(7) + ".jar");
    Files.writeString(jar, "not the locked jar");
    Path cache = temporary.resolve("cache");
    var result = LockedModules.read(site, cache);
    assertTrue(result.modules().isEmpty());
    var details = result.notices().getFirst().details();
    assertTrue(details.contains("Expected fingerprint: " + fingerprint));
    assertTrue(
        details.contains(
            "File fingerprint: sha256:" + LockedModules.digest(Files.readAllBytes(jar))));
    assertFalse(Files.exists(cache));
  }

  @ParameterizedTest
  @ValueSource(strings = {"1.0.0", "1.1.0", "1.5.0", "1.9.0", "1.10.0", "2.4.0", "3.0.0"})
  void mismatchedApiHasNoExtractionAndReportsWhy(String version) throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    Map<String, byte[]> entries = ExtensionFixtures.component(site);
    var descriptor =
        Json.object(Json.parse(new String(entries.get("component.json"), StandardCharsets.UTF_8)));
    Json.object(descriptor.get("studio")).put("api", version);
    entries.put("component.json", Json.encode(descriptor).getBytes(StandardCharsets.UTF_8));
    ExtensionFixtures.pin(site, entries);
    var result = LockedModules.read(site, temporary.resolve("cache"));
    assertTrue(result.modules().isEmpty());
    var problem = result.notices().getFirst();
    assertFalse(problem.message().contains(version));
    assertTrue(problem.details().contains("Extension Studio API: " + version));
    assertTrue(
        problem
            .details()
            .contains(
                "Studio supports: 1.6.0, 1.7.0, 1.8.0, 2.0.0, 2.1.0, 2.2.0, 2.2.1, "
                    + StudioModule.API_VERSION));
    assertFalse(Files.exists(temporary.resolve("cache")));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "1.6.0",
        "1.7.0",
        "1.8.0",
        "2.0.0",
        "2.1.0",
        "2.2.0",
        "2.2.1",
        StudioModule.API_VERSION
      })
  void aModuleBuiltAgainstASupportedEarlierVersionStillLoads(String version) throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    Map<String, byte[]> entries = ExtensionFixtures.component(site);
    var descriptor =
        Json.object(Json.parse(new String(entries.get("component.json"), StandardCharsets.UTF_8)));
    Json.object(descriptor.get("studio")).put("api", version);
    entries.put("component.json", Json.encode(descriptor).getBytes(StandardCharsets.UTF_8));
    ExtensionFixtures.pin(site, entries);
    var result = LockedModules.read(site, temporary.resolve("cache"));
    assertTrue(result.notices().isEmpty(), () -> result.notices().toString());
    assertEquals(1, result.modules().size());
  }

  // The checked-in component needs the current API, so this one keeps the proof that bytecode
  // compiled against an earlier contract still loads and runs.
  @Test
  void aComponentCompiledAgainstTheFirstSupportedContractStillLoadsAndRuns() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    try (var jar = getClass().getResourceAsStream("/extensions/fixture-test-api-1.6.0.jar")) {
      ExtensionFixtures.pin(
          site, ExtensionFixtures.entries(Objects.requireNonNull(jar).readAllBytes()));
    }
    var result = LockedModules.read(site, temporary.resolve("cache"));
    assertTrue(result.notices().isEmpty(), () -> result.notices().toString());
    var module = result.modules().getFirst();
    try (var loader = new ModuleClassLoader(module.entries())) {
      var type = loader.loadClass(module.entry()).asSubclass(StudioModule.class);
      StudioModuleChecks.assertClosesCleanly(type.getConstructor().newInstance());
    }
  }

  @Test
  void aModuleCompiledAgainstThe221ToolRegistrationStillLoadsAndUsesTheToggle() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var entries = ExtensionFixtures.component(site);
    var descriptor =
        Json.object(Json.parse(new String(entries.get("component.json"), StandardCharsets.UTF_8)));
    Json.object(descriptor.get("studio")).put("api", "2.2.1");
    Json.object(descriptor.get("studio")).put("entry", "example.Drawing");
    entries.put("component.json", Json.encode(descriptor).getBytes(StandardCharsets.UTF_8));
    entries.put(
        "META-INF/assembly/studio.jar",
        ExtensionFixtures.archive(Map.of("example/Drawing.class", compileDrawingAgainst221())));
    ExtensionFixtures.pin(site, entries);
    var result = LockedModules.read(site, temporary.resolve("cache"));
    assertTrue(result.notices().isEmpty(), () -> result.notices().toString());
    var module = result.modules().getFirst();
    try (var loader = new ModuleClassLoader(module.entries())) {
      var type = loader.loadClass(module.entry()).asSubclass(StudioModule.class);
      var drawing = type.getConstructor().newInstance();
      SwingUtilities.invokeAndWait(() -> {
        var context = new FakeStudioContext();
        drawing.start(context);
        assertTrue(context.outstandingRegistrations().contains("tool draw"));
        drawing.close();
        assertTrue(context.outstandingRegistrations().isEmpty());
        context.close();
      });
    }
  }

  // Compile against the old interface, then package just the module. Studio supplies the current
  // interface at runtime, including the newly added default method.
  private byte[] compileDrawingAgainst221() throws Exception {
    var api = temporary.resolve("Viewport.java");
    Files.writeString(
        api,
        """
        package org.assemblyengine.studio.api;
        import java.util.Optional;
        import java.util.function.Consumer;
        import java.util.function.Supplier;
        public interface Viewport {
          record Tool(String id, String title, String description, String icon, String workerToolId,
              String actionId, Supplier<Optional<String>> unavailableReason, boolean editsDesign) {}
          record Finished() {}
          interface ToolRegistration extends Registration {
            Optional<String> unavailableReason();
            void requestActivation();
            Registration listenFinished(Consumer<Finished> listener);
          }
        }
        """);
    var source = temporary.resolve("Drawing.java");
    Files.writeString(
        source,
        """
        package example;
        import java.util.Optional;
        import org.assemblyengine.studio.api.StudioContext;
        import org.assemblyengine.studio.api.StudioModule;
        import org.assemblyengine.studio.api.Viewport;
        public final class Drawing implements StudioModule {
          private Viewport.ToolRegistration handle;
          public void start(StudioContext context) {
            handle = context.tool(new Viewport.Tool("draw", "Draw", "Draw a shape.", "area",
                "worker", "start", Optional::empty, true));
            handle.requestActivation();
          }
          public void close() { handle.close(); }
        }
        """);
    var classpath =
        Path.of(StudioModule.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    assertEquals(
        0,
        ToolProvider.getSystemJavaCompiler()
            .run(
                null,
                null,
                null,
                "-classpath",
                classpath.toString(),
                "-d",
                temporary.toString(),
                api.toString(),
                source.toString()));
    return Files.readAllBytes(temporary.resolve("example/Drawing.class"));
  }

  @Test
  void classLoaderSeesOnlyNestedStudioClassesApiAndJdk() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var module = LockedModules.read(site, temporary.resolve("cache")).modules().getFirst();
    try (var loader = new ModuleClassLoader(module.entries())) {
      assertSame(StudioModule.class, loader.loadClass(StudioModule.class.getName()));
      assertSame(javax.swing.JPanel.class, loader.loadClass("javax.swing.JPanel"));
      assertTrue(StudioModule.class.isAssignableFrom(loader.loadClass(module.entry())));
      assertThrows(
          ClassNotFoundException.class,
          () -> loader.loadClass("org.assemblyengine.studio.Screens"));
      assertThrows(
          ClassNotFoundException.class,
          () -> loader.loadClass("org.assemblyengine.extension.api.Component"));
      assertThrows(ClassNotFoundException.class, () -> loader.loadClass("fixture.test.Entry"));
      assertThrows(
          ClassNotFoundException.class, () -> loader.loadClass("fixture.test.authoring.Tools"));
      assertNull(loader.getResource("org/assemblyengine/studio/Screens.class"));
      assertNull(loader.getResource("fixture/test/Entry.class"));
      assertNotNull(loader.getResource("fixture/test/studio/Studio.class"));
    }
  }

  @Test
  void missingPartAndManifestClasspathRefuseWithoutRunningCode() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var entries = ExtensionFixtures.component(site);
    byte[] nested = entries.remove("META-INF/assembly/studio.jar");
    ExtensionFixtures.pin(site, entries);
    assertTrue(
        LockedModules.read(site, temporary.resolve("cache"))
            .notices()
            .getFirst()
            .details()
            .contains("missing"));
    var studio = ExtensionFixtures.entries(nested);
    studio.put(
        "META-INF/MANIFEST.MF",
        "Manifest-Version: 1.0\r\nClass-Path: ../../app.jar\r\n\r\n"
            .getBytes(StandardCharsets.UTF_8));
    entries.put("META-INF/assembly/studio.jar", ExtensionFixtures.archive(studio));
    ExtensionFixtures.pin(site, entries);
    var result = LockedModules.read(site, temporary.resolve("cache"));
    assertTrue(result.modules().isEmpty());
    assertTrue(result.notices().getFirst().details().contains("Class-Path"));
  }

  @Test
  void cacheSymlinkAndMalformedLockAreRefused() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    Path cache = temporary.resolve("cache");
    var module = LockedModules.read(site, cache).modules().getFirst();
    Files.delete(module.cachedJar());
    Path external = temporary.resolve("external.jar");
    Files.writeString(external, "untrusted");
    Files.createSymbolicLink(module.cachedJar(), external);
    var result = LockedModules.read(site, cache);
    assertTrue(result.modules().isEmpty());
    assertEquals("untrusted", Files.readString(external));
    Files.writeString(
        site.resolve("ae.lock"), "{\"components\":{},\"components\":{},\"libraries\":{}}");
    assertThrows(IllegalArgumentException.class, () -> LockedModules.read(site, cache));
  }

  @Test
  void truncatedAndSplitViewNestedJarsAreRefused() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var entries = ExtensionFixtures.component(site);
    byte[] nested = entries.get("META-INF/assembly/studio.jar");
    entries.put(
        "META-INF/assembly/studio.jar", java.util.Arrays.copyOf(nested, nested.length - 22));
    ExtensionFixtures.pin(site, entries);
    var truncated = LockedModules.read(site, temporary.resolve("cache"));
    assertTrue(truncated.modules().isEmpty());
    assertTrue(truncated.notices().getFirst().details().contains("directory"));

    byte[] split = nested.clone();
    var bytes = java.nio.ByteBuffer.wrap(split).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    for (int position = 0; position < split.length - 46; position++) {
      if (bytes.getInt(position) == 0x02014b50) {
        split[position + 46] = 'x';
        break;
      }
    }
    entries.put("META-INF/assembly/studio.jar", split);
    ExtensionFixtures.pin(site, entries);
    var disagreement = LockedModules.read(site, temporary.resolve("cache"));
    assertTrue(disagreement.modules().isEmpty());
    assertTrue(disagreement.notices().getFirst().details().contains("disagree"));
  }
}
