package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.studio.lsp.WorldServeFixture;

/// A site whose `test_panel` elements are built from a kit and solved against it, with the
/// component of `fixtures/kit-solve` compiled and locked by the pinned runtime, and the world
/// snapshot and block list `ae solve --stale` compiles against.
public final class KitSolveSite {
  /// A kit of the site, which `test_panel` elements name.
  public static final String KIT = "data/kits/plateau_stone.aekit";

  private KitSolveSite() {}

  /// Writes the world at `site`, with `panels` as its `bay/panels.ae` and [#KIT] as a kit of one
  /// row. `work` takes the component's build.
  public static Path create(Path site, Path work, String panels) throws Exception {
    Files.createDirectories(site);
    Files.writeString(
        site.resolve("site.ae"),
        "site kit_site {\n  language = 1\n  uses = [\"fixture.kits\"]\n"
            + "  dimension = \"minecraft:overworld\"\n"
            + "  bounds = { min = [0, 0, 0] max = [63, 15, 63] }\n}\n");
    Files.writeString(site.resolve("panels.ae"), panels);
    var kit = site.resolve(KIT);
    Files.createDirectories(kit.getParent());
    Files.writeString(
        kit,
        "kit plateau_stone {\n  version = 1\n"
            + "  roles = { face = \"minecraft:stone\" edge = \"minecraft:dirt\" }\n"
            + "  legend = { f = face e = edge }\n}\n\n"
            + "section walk {\n  bay = 1\n  at = [0, 0]\n  rows = [ \"e...e\", \"efffe\" ]\n}\n");
    copy(LinkSite.SNAPSHOT + ".json", site.resolve(".ae/snapshots"));
    copy(LinkSite.REGISTRY + ".json", site.resolve(".ae/registry"));
    var runtime = LinkSite.runtime();
    Files.writeString(site.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    WorldServeFixture.convert(runtime.resolve("ae"), site);
    run(
        site,
        List.of(
            runtime.resolve("ae").toString(),
            "component",
            "add",
            "--file",
            component(runtime, work).toString()));
    return site.toRealPath();
  }

  private static Path component(Path runtime, Path work) throws Exception {
    var fixture = LinkSite.ROOT.resolve("fixtures/kit-solve").toAbsolutePath();
    var engine = compile(runtime, fixture.resolve("engine"), work.resolve("engine"));
    var authoring = compile(runtime, fixture.resolve("authoring"), work.resolve("authoring"));
    var jar = work.resolve("kit-solve.jar");
    try (var out = new ZipOutputStream(Files.newOutputStream(jar))) {
      entries(out, engine, "");
      entry(out, "component.json", Files.readAllBytes(fixture.resolve("component.json")));
      var tools = new ByteArrayOutputStream();
      try (var inner = new ZipOutputStream(tools)) {
        entries(inner, authoring, "");
      }
      entry(out, "META-INF/assembly/authoring.jar", tools.toByteArray());
      entries(out, fixture.resolve("library"), "META-INF/assembly/library/");
    }
    return jar;
  }

  private static Path compile(Path runtime, Path sources, Path classes) throws Exception {
    Files.createDirectories(classes);
    var command = new ArrayList<String>();
    command.add(runtime.resolve("jdk/bin/javac").toString());
    command.addAll(List.of("--release", "25", "-d", classes.toString(), "-cp"));
    command.add(
        runtime.resolve("lib/extension-api.jar")
            + System.getProperty("path.separator")
            + runtime.resolve("lib/authoring-api.jar"));
    try (Stream<Path> walk = Files.walk(sources)) {
      walk.filter(file -> file.toString().endsWith(".java"))
          .forEach(file -> command.add(file.toString()));
    }
    run(classes, command);
    return classes;
  }

  private static void entries(ZipOutputStream out, Path folder, String prefix) throws IOException {
    List<Path> files;
    try (Stream<Path> walk = Files.walk(folder)) {
      files = walk.filter(Files::isRegularFile).sorted().toList();
    }
    for (var file : files)
      entry(
          out,
          prefix + folder.relativize(file).toString().replace('\\', '/'),
          Files.readAllBytes(file));
  }

  private static void entry(ZipOutputStream out, String name, byte[] bytes) throws IOException {
    out.putNextEntry(new ZipEntry(name));
    out.write(bytes);
    out.closeEntry();
  }

  private static void run(Path directory, List<String> command) throws Exception {
    var log = Files.createTempFile("kit-solve", ".log");
    try {
      var process =
          new ProcessBuilder(command)
              .directory(directory.toFile())
              .redirectErrorStream(true)
              .redirectOutput(log.toFile())
              .start();
      assertTrue(process.waitFor(2, TimeUnit.MINUTES), () -> command + " did not finish");
      assertEquals(0, process.exitValue(), Files.readString(log));
    } finally {
      Files.delete(log);
    }
  }

  private static void copy(String name, Path directory) throws IOException {
    Files.createDirectories(directory);
    try (InputStream in = KitSolveSite.class.getResourceAsStream("/stale-chain/" + name)) {
      Files.copy(Objects.requireNonNull(in), directory.resolve(name));
    }
  }
}
