package org.assemblyengine.studio.serve;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.SourceLines;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic.SourceRange;
import org.assemblyengine.studio.serve.JobClient.Stop;
import org.jspecify.annotations.Nullable;

/// A live job's link is separate from its report. Its positions count code points from one.
public record StopPlace(Path file, Point start, Point end, String hash) {
  public record Point(int line, int column) {
    private static Point read(Object raw) {
      if (!(raw instanceof List<?> pair)
          || pair.size() != 2
          || !(pair.getFirst() instanceof Long line)
          || !(pair.getLast() instanceof Long column)
          || line < 1
          || column < 1) throw new IllegalArgumentException("Invalid stop position");
      return new Point(Math.toIntExact(line), Math.toIntExact(column));
    }

    private int character(String source) {
      int from = SourceLines.offset(source, line - 1, 0);
      if (from < 0) return -1;
      int at = from;
      for (int i = 1; i < column; i++) {
        if (at == source.length() || source.charAt(at) == '\r' || source.charAt(at) == '\n')
          return -1;
        at += Character.charCount(source.codePointAt(at));
      }
      return at - from;
    }
  }

  static List<Stop> attach(List<Stop> stops, @Nullable Object raw) {
    if (!(raw instanceof List<?> rows)) return stops;
    var result = new ArrayList<>(stops);
    int previous = -1;
    for (var row : rows) {
      if (!(row instanceof Map<?, ?> entry)
          || !(entry.get("index") instanceof Long number)
          || !(entry.get("path") instanceof String path)
          || !(entry.get("hash") instanceof String hash)
          || entry.get("start") == null
          || entry.get("end") == null) continue;
      try {
        int index = Math.toIntExact(number);
        if (index <= previous || index >= stops.size()) return stops;
        previous = index;
        var stop = stops.get(index);
        if (stop.subject().isEmpty()) continue;
        var place = read(row, path, hash);
        if (place == null) continue;
        result.set(index, new Stop(stop.reason(), stop.box(), stop.subject(), Optional.of(place)));
      } catch (IllegalArgumentException | ArithmeticException invalid) {
        // Missing optional evidence leaves the report and its subject usable.
      }
    }
    return List.copyOf(result);
  }

  private static @Nullable StopPlace read(Object row, String path, String hash) {
    var file = Path.of(path);
    if (path.isBlank()
        || !DesignFiles.acceptsElements(file)
        || !file.normalize().equals(file)
        || !SitePath.slashed(file).equals(path)
        || path.contains("\\")
        || path.matches("^[A-Za-z]:.*")
        || !hash.matches("[0-9a-f]{64}")) return null;
    return new StopPlace(
        file, Point.read(Wire.value(row, "start")), Point.read(Wire.value(row, "end")), hash);
  }

  public Optional<SourceRange> checked(String text) {
    if (!StandardCharsets.UTF_8.newEncoder().canEncode(text) || !hash.equals(hash(text)))
      return Optional.empty();
    var range =
        new SourceRange(
            start.line() - 1, start.character(text), end.line() - 1, end.character(text));
    return range.offsetIn(text) < 0 ? Optional.empty() : Optional.of(range);
  }

  static String hash(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException(unavailable);
    }
  }
}
