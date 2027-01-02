package org.assemblyengine.studio.capture;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.assemblyengine.studio.json.Json;

/// A stand-in `ae` whose `serve` never says that a job ended, so a running job can be captured.
/// Every other message passes between Studio and the Engine unchanged, so the job is a real one,
/// and every other command runs the Engine itself.
public final class CaptureHeldEngine {
  private CaptureHeldEngine() {}

  /// Writes the stand-in for the Engine at `ae` and returns what Studio runs in its place.
  static Path write(Path ae, Path folder) throws IOException {
    var java = Path.of(System.getProperty("java.home"), "bin", "java");
    var script = folder.resolve("held-ae");
    Files.writeString(
        script,
        """
        #!/bin/sh
        export AE_LOG=off
        if [ "$1" != serve ]; then exec '%1$s' "$@"; fi
        exec '%2$s' -cp '%3$s' %4$s '%1$s' "$@"
        """
            .formatted(
                ae,
                java,
                System.getProperty("java.class.path"),
                CaptureHeldEngine.class.getName()));
    if (!script.toFile().setExecutable(true))
      throw new IOException("Couldn’t make " + script + " executable.");
    return script;
  }

  /// @param arguments the Engine, then what Studio asked of it
  public static void main(String[] arguments) throws IOException {
    var engine =
        new ProcessBuilder(arguments).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    Set<Object> held = ConcurrentHashMap.newKeySet();
    var requests =
        new Thread(() ->
            forward(
                System.in,
                engine.getOutputStream(),
                message -> {
                  if ("ae/job/result".equals(message.get("method"))) held.add(message.get("id"));
                  return true;
                }));
    requests.setDaemon(true);
    requests.start();
    forward(
        engine.getInputStream(),
        System.out,
        message -> message.containsKey("method") || !held.contains(message.get("id")));
  }

  private static void forward(
      InputStream from, OutputStream to, Predicate<Map<String, Object>> passes) {
    try (var input = new BufferedInputStream(from);
        to) {
      for (var body = read(input); body != null; body = read(input)) {
        if (!passes.test(Json.object(Json.parse(new String(body, UTF_8))))) continue;
        to.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(US_ASCII));
        to.write(body);
        to.flush();
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /// The body of the next message, or null at the end of the stream.
  static byte[] read(InputStream from) throws IOException {
    int length = 0;
    var line = new StringBuilder();
    for (int next = from.read(); next >= 0; next = from.read()) {
      if (next == '\r') continue;
      if (next != '\n') {
        line.append((char) next);
        continue;
      }
      if (line.isEmpty()) return from.readNBytes(length);
      var header = line.toString();
      if (header.regionMatches(true, 0, "Content-Length:", 0, 15))
        length = Integer.parseInt(header.substring(15).strip());
      line.setLength(0);
    }
    return null;
  }
}
