package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineLocatorTest {
  @TempDir Path directory;

  @Test
  void remembersTheChosenEngineBeforeInstalledEnginesAndPath() throws IOException {
    var remembered = executable(directory.resolve("chosen engine"));
    var runtimes = Files.createDirectory(directory.resolve("runtimes"));
    installed(runtimes, "newer", 2000);
    var onPath = executable(directory.resolve("on-path"));

    assertEquals(
        remembered.toRealPath(),
        EngineLocator.locate(remembered, runtimes, onPath.getParent().toString())
            .orElseThrow()
            .executable());
    assertEquals(
        remembered.toRealPath(),
        EngineLocator.locate(remembered.getParent(), runtimes, onPath.getParent().toString())
            .orElseThrow()
            .executable());
  }

  @Test
  void triesInstalledEnginesByNewestFolderBeforePath() throws IOException {
    var runtimes = Files.createDirectory(directory.resolve("runtimes"));
    var older = installed(runtimes, "z-older", 1000);
    var newer = installed(runtimes, "a-newer", 2000);
    Files.setLastModifiedTime(older, FileTime.fromMillis(9000));
    Files.setLastModifiedTime(newer, FileTime.fromMillis(1000));
    var onPath = executable(directory.resolve("on-path"));

    assertEquals(
        newer.toRealPath(),
        EngineLocator.locate(directory.resolve("missing"), runtimes, onPath.getParent().toString())
            .orElseThrow()
            .executable());
  }

  @Test
  void prefersTheEngineOfTheAppToAnyButTheChosenOne() throws IOException {
    var remembered = executable(directory.resolve("chosen engine"));
    var bundled = executable(directory.resolve("Assembly Studio.app/Contents/app/engine"));
    var runtimes = Files.createDirectory(directory.resolve("runtimes"));
    installed(runtimes, "newer", 2000);
    var onPath = executable(directory.resolve("on-path")).getParent().toString();

    assertEquals(
        remembered.toRealPath(),
        EngineLocator.locate(remembered, bundled.getParent(), runtimes, onPath)
            .orElseThrow()
            .executable());
    assertEquals(
        bundled.toRealPath(),
        EngineLocator.locate(directory.resolve("missing"), bundled.getParent(), runtimes, onPath)
            .orElseThrow()
            .executable());
  }

  @Test
  void breaksEqualFolderTimesByName() throws IOException {
    var runtimes = Files.createDirectory(directory.resolve("runtimes"));
    installed(runtimes, "z-engine", 1000);
    var first = installed(runtimes, "a-engine", 1000);

    assertEquals(
        first.toRealPath(), EngineLocator.locate(null, runtimes, null).orElseThrow().executable());
  }

  @Test
  void neverChoosesAHiddenFolderSuchAsAnInstallStillBeingStaged() throws IOException {
    var runtimes = Files.createDirectory(directory.resolve("runtimes"));
    var installedEngine = installed(runtimes, "1e87a6cd3", 1000);
    installed(runtimes, ".1e87a6cd3.staging", 2000);

    assertEquals(
        installedEngine.toRealPath(),
        EngineLocator.locate(null, runtimes, null).orElseThrow().executable());
    Files.delete(installedEngine);
    assertTrue(EngineLocator.locate(null, runtimes, null).isEmpty());
  }

  @Test
  void findsAnEngineLinkedIntoTheRuntimesFolder() throws IOException {
    var runtimes = Files.createDirectory(directory.resolve("runtimes"));
    var elsewhere = Files.createDirectories(directory.resolve("builds/engine"));
    var engine = executable(elsewhere);
    Files.createSymbolicLink(runtimes.resolve("dev"), elsewhere);
    // A link whose folder has gone holds no engine and stops nothing.
    Files.createSymbolicLink(runtimes.resolve("gone"), directory.resolve("builds/removed"));

    assertEquals(
        engine.toRealPath(), EngineLocator.locate(null, runtimes, null).orElseThrow().executable());
  }

  @Test
  void skipsInvalidRememberedAndInstalledCandidates() throws IOException {
    var runtimes = Files.createDirectory(directory.resolve("runtimes"));
    var valid = installed(runtimes, "valid", 1000);
    var notExecutable = installed(runtimes, "not-executable", 2000);
    assertTrue(notExecutable.toFile().setExecutable(false, false));
    var directoryInstead = Files.createDirectory(runtimes.resolve("not-a-file"));
    Files.createDirectory(directoryInstead.resolve("ae"));
    Files.setLastModifiedTime(directoryInstead, FileTime.fromMillis(3000));
    Files.createDirectory(runtimes.resolve("empty"));
    var remembered = Files.writeString(directory.resolve("remembered"), "not executable");

    assertEquals(
        valid.toRealPath(),
        EngineLocator.locate(remembered, runtimes, null).orElseThrow().executable());
  }

  @Test
  void fallsBackToPathInEntryOrderAndSkipsInvalidEntries() throws IOException {
    var runtimes = Files.createDirectory(directory.resolve("runtimes"));
    var invalid = installed(runtimes, "invalid", 1000);
    assertTrue(invalid.toFile().setExecutable(false, false));
    var missing = directory.resolve("missing");
    var first = executable(directory.resolve("first path folder"));
    var second = executable(directory.resolve("second-path-folder"));
    var path =
        String.join(
            File.pathSeparator,
            "",
            " ",
            "relative/bin",
            "\u0000",
            missing.toString(),
            first.getParent().toString(),
            second.getParent().toString());

    assertEquals(
        first.toRealPath(),
        EngineLocator.locate(Path.of("relative/ae"), runtimes, path).orElseThrow().executable());
  }

  @Test
  void findsNothingWhenEveryLocationIsMissing() {
    assertTrue(EngineLocator.locate(null, null, null).isEmpty());
    assertTrue(
        EngineLocator.locate(
                directory.resolve("missing"),
                directory.resolve("missing-runtimes"),
                directory.resolve("missing-path").toString())
            .isEmpty());
  }

  private static Path installed(Path runtimes, String name, long modified) throws IOException {
    var executable = executable(runtimes.resolve(name));
    Files.setLastModifiedTime(executable.getParent(), FileTime.fromMillis(modified));
    return executable;
  }

  private static Path executable(Path folder) throws IOException {
    Files.createDirectories(folder);
    var executable = Files.writeString(folder.resolve("ae"), "stand-in engine, never launched\n");
    assertTrue(executable.toFile().setExecutable(true));
    return executable;
  }
}
