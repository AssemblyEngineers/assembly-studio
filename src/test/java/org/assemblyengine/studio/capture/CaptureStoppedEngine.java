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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import org.assemblyengine.studio.json.Json;

/// A stand-in `ae` whose `serve` says that every job stopped, at one cell and at a larger box, so
/// that the places a survey stopped at can be captured. Every other message passes between Studio
/// and the Engine unchanged, and every other command runs the Engine itself.
public final class CaptureStoppedEngine {
  private CaptureStoppedEngine() {}

  /// Writes the stand-in for the Engine at `ae` and returns what Studio runs in its place.
  static Path write(Path ae, Path folder) throws IOException {
    var java = Path.of(System.getProperty("java.home"), "bin", "java");
    var script = folder.resolve("stopped-ae");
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
                CaptureStoppedEngine.class.getName()));
    if (!script.toFile().setExecutable(true))
      throw new IOException("Couldn’t make " + script + " executable.");
    return script;
  }

  /// @param arguments the Engine, then what Studio asked of it
  public static void main(String[] arguments) throws IOException {
    var engine =
        new ProcessBuilder(arguments).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    Set<Object> results = ConcurrentHashMap.newKeySet();
    var requests =
        new Thread(() ->
            forward(
                System.in,
                engine.getOutputStream(),
                message -> {
                  if ("ae/job/result".equals(message.get("method"))) results.add(message.get("id"));
                  return message;
                }));
    requests.setDaemon(true);
    requests.start();
    forward(
        engine.getInputStream(),
        System.out,
        message ->
            !message.containsKey("method") && results.contains(message.get("id"))
                ? stopped(message)
                : message);
  }

  private static Map<String, Object> stopped(Map<String, Object> reply) {
    var result = new LinkedHashMap<>(Json.object(reply.get("result")));
    result.put("outcome", "stopped");
    result.put("edit", null);
    result.remove("refused");
    result.put(
        "report",
        Map.of(
            "summary",
            "The deck has nowhere to stand.",
            "stops",
            List.of(
                stop("The pier would stand in water.", List.of(4, 4, 6), List.of(4, 4, 6)),
                stop(
                    "There is no room under the deck for the clearance it asks for.",
                    List.of(6, 4, 5),
                    List.of(8, 6, 7)))));
    var changed = new LinkedHashMap<>(reply);
    changed.put("result", result);
    return changed;
  }

  private static Map<String, Object> stop(String reason, List<Integer> min, List<Integer> max) {
    return Map.of("reason", reason, "box", Map.of("min", min, "max", max));
  }

  private static void forward(
      InputStream from, OutputStream to, UnaryOperator<Map<String, Object>> change) {
    try (var input = new BufferedInputStream(from);
        to) {
      for (var body = CaptureHeldEngine.read(input);
          body != null;
          body = CaptureHeldEngine.read(input)) {
        var message = Json.object(Json.parse(new String(body, UTF_8)));
        var passed = change.apply(message);
        var bytes = passed == message ? body : Json.encode(passed).getBytes(UTF_8);
        to.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(US_ASCII));
        to.write(bytes);
        to.flush();
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }
}
