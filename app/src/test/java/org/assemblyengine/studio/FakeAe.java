package org.assemblyengine.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/// A stand-in `ae` for the tests of the commands that reach a server: a shell script that records
/// each call and prints the events a test gave it, as the Engine prints them with `--json`.
///
/// It reaches no server and reads no `servers.json`, so a test never touches a real one. Each
/// command, `info`, `snapshot`, `registry` and `assets`, prints the contents of its own `.out` file
/// and exits with the status in its `.exit` file, which is 0 when there is none, after waiting for
/// the seconds in its `.sleep` file when there is one. An `archive.zip` in the given mods folder
/// supplies the build output for tests that need different contents for the same game.
public final class FakeAe {
  /// A digest that a stored file of the canned events is named by.
  public static final String MANIFEST = "a".repeat(64);

  public static final String REGISTRY = "b".repeat(64);

  private final Path directory;
  private final String server;

  /// Makes the script in `directory`, with the events of a server that works.
  public FakeAe(Path directory) throws IOException {
    this(directory, "main");
  }

  /// The events name `server`, so a caller must use that alias for a successful read.
  public FakeAe(Path directory, String server) throws IOException {
    this.directory = Files.createDirectories(directory);
    this.server = server;
    var script = directory.resolve("ae");
    Files.writeString(
        script,
        """
        #!/bin/sh
        dir="$(dirname "$0")"
        echo "$PWD $*" >> "$dir/calls.log"
        case "$2" in
          info) kind=info ;;
          fetch) kind="$3" ;;
          assets) kind=assets ;;
          *) kind=other ;;
        esac
        if [ "$kind" = assets ]; then
          game=""; mods=""; out=""
          while [ "$#" -gt 0 ]; do
            if [ "$1" = --game ]; then game="$2"; fi
            if [ "$1" = --mods ]; then mods="$2"; fi
            if [ "$1" = --out ]; then out="$2"; fi
            shift
          done
          archive="$dir/archive-$game.zip"
          if [ -n "$mods" ] && [ -f "$mods/archive.zip" ]; then archive="$mods/archive.zip"; fi
          if [ -n "$out" ]; then cp "$archive" "$out" 2>/dev/null || touch "$out"; fi
        fi
        sleep "$(cat "$dir/$kind.sleep" 2>/dev/null || echo 0)"
        cat "$dir/$kind.out" 2>/dev/null
        status="$(cat "$dir/$kind.exit" 2>/dev/null)"
        exit "${status:-0}"
        """);
    if (!script.toFile().setExecutable(true)) throw new IOException("cannot make the script run");
    archive(directory.resolve("archive-1.20.1.zip"), "1.20.1");
    info("minecraft:overworld", "1.20.1");
    snapshot(1);
    registry();
    assets();
  }

  /// The script.
  public Path executable() {
    return directory.resolve("ae");
  }

  /// The calls so far, one per line: the working directory, a space, then the arguments.
  public List<String> calls() throws IOException {
    var log = directory.resolve("calls.log");
    return Files.exists(log) ? Files.readAllLines(log) : List.of();
  }

  private void write(String kind, String out, int exit) throws IOException {
    Files.writeString(directory.resolve(kind + ".out"), out);
    Files.writeString(directory.resolve(kind + ".exit"), Integer.toString(exit));
  }

  private String started(String command) {
    return "{\"command\":\"%s\",\"event\":\"started\",\"server\":\"%s\"}\n"
        .formatted(command, server);
  }

  /// Makes `kind` wait `seconds` before it prints, so a test can stop it while it runs.
  public FakeAe slow(String kind, int seconds) throws IOException {
    Files.writeString(directory.resolve(kind + ".sleep"), Integer.toString(seconds));
    return this;
  }

  /// A server that has the overworld and the nether, on `game`.
  public FakeAe info(String dimension, String game) throws IOException {
    write(
        "info",
        started("info")
            + """
            {"dimensions":[{"height":384,"id":"%s","min_y":-64},{"height":256,"id":"minecraft:the_nether","min_y":0}],"event":"finished","game":"%s","mod":"0.2.0","protocol":"0.2.0"}
            """
                .formatted(dimension, game),
        0);
    return this;
  }

  /// A fetch that stores `tiles` tiles and then the manifest.
  public FakeAe snapshot(int tiles) throws IOException {
    return snapshot(tiles, MANIFEST);
  }

  public FakeAe snapshot(int tiles, String manifest) throws IOException {
    var out = new StringBuilder(started("fetch snapshot"));
    for (int i = 1; i <= tiles; i++) {
      out.append("{\"box\":{\"count_x\":16,\"count_z\":16,\"cx\":0,\"cz\":0},\"done\":")
          .append(i)
          .append(",\"event\":\"progress\",\"path\":\".ae/snapshots/")
          .append("c".repeat(64))
          .append(".json\",\"reused\":false,\"total\":")
          .append(tiles)
          .append("}\n");
    }
    out.append("{\"event\":\"finished\",\"path\":\".ae/manifests/")
        .append(manifest)
        .append(".json\"}\n");
    write("snapshot", out.toString(), 0);
    return this;
  }

  public FakeAe registry() throws IOException {
    write(
        "registry",
        started("fetch registry")
            + "{\"event\":\"finished\",\"path\":\".ae/registry/"
            + REGISTRY
            + ".json\"}\n",
        0);
    return this;
  }

  public FakeAe assets() throws IOException {
    write(
        "assets",
        """
        {"command":"assets build","event":"started","game":"1.20.1","out":"x.zip"}
        {"done":1,"event":"progress","total":1}
        {"entries":9,"event":"finished","path":"x.zip","sha256":"sha256:%s"}
        """
            .formatted("d".repeat(64)),
        0);
    return this;
  }

  /// A command the Engine refuses with one finding.
  public FakeAe refuse(String kind, String command, String code, String cause, String message)
      throws IOException {
    var started =
        kind.equals("assets")
            ? "{\"command\":\"assets build\",\"event\":\"started\",\"game\":\"1.20.1\",\"out\":\"x.zip\"}\n"
            : started(command);
    write(
        kind,
        started
            + "{\"event\":\"refused\",\"findings\":[{\"cause\":\"%s\",\"code\":\"%s\",\"message\":\"%s\"}]}\n"
                .formatted(cause, code, message),
        1);
    return this;
  }

  /// A command that fails as the Engine reports a server it cannot reach.
  public FakeAe unreachable(String kind, String command) throws IOException {
    write(
        kind,
        started(command)
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"requesting the server failed: ConnectException\",\"path\":\"http://127.0.0.1:1/v1/info\"}}\n",
        4);
    return this;
  }

  /// Writes an asset archive as `ae assets build` makes one for `game`: with the record that names
  /// the game it was built for.
  public static Path archive(Path out, String game) throws IOException {
    try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(out))) {
      zip.putNextEntry(new java.util.zip.ZipEntry("assembly-assets.json"));
      zip.write(
          ("{\"game\":\"" + game + "\",\"sources\":[]}")
              .getBytes(java.nio.charset.StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/blockstates/stone.json"));
      zip.write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    return out;
  }
}
