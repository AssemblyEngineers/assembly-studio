package org.assemblyengine.studio.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/// Runs the launcher of the downloaded app with a stand-in for the Java runtime's library, which
/// prints the arguments it gets.
@EnabledOnOs(OS.MAC)
class AppLauncherTest {
  private static final String RUNTIME =
      """
      #include <dlfcn.h>
      #include <stdio.h>
      int JLI_Launch(int argc, char **argv) {
        static int threads;
        // The real one calls main again, from the thread that is to run Java.
        if (threads++ == 0) return ((int (*)(int, char **))dlsym(RTLD_MAIN_ONLY, "main"))(argc, argv);
        for (int i = 1; i < argc; i++) printf("%s\\n", argv[i]);
        return 7;
      }
      """;

  @TempDir Path temporary;
  private Path app;
  private Path executable;

  @BeforeEach
  void bundle() throws Exception {
    var contents = temporary.toRealPath().resolve("Assembly Studio.app/Contents");
    app = Files.createDirectories(contents.resolve("app"));
    executable = Files.createDirectories(contents.resolve("MacOS")).resolve("AssemblyStudio");
    compile(
        "-o",
        executable.toString(),
        Path.of(System.getProperty("studio.root"), "tools/macos-app/app-launcher.c").toString());
    var source = temporary.resolve("runtime.c");
    Files.writeString(source, RUNTIME);
    var library = app.resolve("engine/jdk/lib/libjli.dylib");
    Files.createDirectories(library.getParent());
    compile("-dynamiclib", "-o", library.toString(), source.toString());
  }

  @Test
  void javaGetsTheArgumentsOfTheLaunchFileAndThenThoseOfThePerson() throws Exception {
    Files.writeString(
        app.resolve("launch"),
        """
        -Dname=Assembly Studio
        -cp
        $APP_HOME/lib/one.jar:$APP_HOME/lib/two.jar
        example.Main
        """);

    assertEquals(7, launch("--site", "a site"));

    var log = Files.readString(temporary.resolve("Library/Logs/Assembly Studio/runtime.log"));
    assertTrue(log.contains("stage=native-entry"), log);
    assertEquals(
        List.of(
            "-Dname=Assembly Studio",
            "-cp",
            app + "/lib/one.jar:" + app + "/lib/two.jar",
            "example.Main",
            "--site",
            "a site"),
        log.lines().skip(1).toList());
  }

  @Test
  void anAppWithoutItsLaunchFileSaysSoInTheLog() throws Exception {
    assertEquals(1, launch());

    var log = Files.readString(temporary.resolve("Library/Logs/Assembly Studio/runtime.log"));
    assertTrue(log.contains(app.resolve("launch") + ": No such file"), log);
  }

  private int launch(String... arguments) throws Exception {
    var command = new ArrayList<>(List.of(executable.toString()));
    command.addAll(List.of(arguments));
    var builder = new ProcessBuilder(command);
    builder.environment().put("HOME", temporary.toString());
    var process = builder.start();
    assertTrue(process.waitFor(10, TimeUnit.SECONDS));
    return process.exitValue();
  }

  private static void compile(String... arguments) throws Exception {
    var command = new ArrayList<>(List.of("clang", "-O2", "-Wall", "-Werror"));
    command.addAll(List.of(arguments));
    var compiler = new ProcessBuilder(command).inheritIO().start();
    assertTrue(compiler.waitFor(20, TimeUnit.SECONDS));
    assertEquals(0, compiler.exitValue());
  }
}
