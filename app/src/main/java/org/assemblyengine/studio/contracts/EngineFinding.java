package org.assemblyengine.studio.contracts;

import java.util.Map;
import java.util.Set;

/** A finding from the pinned Engine event and render contracts. */
public record EngineFinding(
    String code,
    String cause,
    String message,
    String path,
    Long line,
    Long column,
    String name,
    FindingCells cells) {
  public EngineFinding {
    if (code == null || cause == null || message == null)
      throw new IllegalArgumentException("missing finding value");
    if (cells == null) cells = FindingCells.none();
  }

  /// Whether this says an element's cells already hold its blocks in the world snapshot: warning
  /// `AE5007` with cause `nothing_written`. The engine words it as a warning, but it is the result
  /// a builder wants after an Apply, so Studio shows it as a design already in the world and never
  /// as a problem. A wrongly made element that sets no cell is `sets_no_cells`, which stays a
  /// finding.
  public boolean alreadyInPlace() {
    return code.equals("AE5007") && cause.equals("nothing_written");
  }

  /// Whether this names cells that a failed change could not put back.
  public boolean notPutBack() {
    return code.equals("AE6019");
  }

  /** A finding with no world cells. */
  public EngineFinding(
      String code, String cause, String message, String path, Long line, Long column, String name) {
    this(code, cause, message, path, line, column, name, FindingCells.none());
  }

  public static final class Unsupported extends IllegalArgumentException {
    public Unsupported(String message) {
      super(message);
    }
  }

  /// Reads the shared finding shape. This is the one list of the members a finding may have, so
  /// every reader of an event's findings leaves the check to it, and an unknown member is refused
  /// as unsupported.
  public static EngineFinding parse(Map<String, Object> value) {
    Set<String> allowed =
        Set.of(
            "code", "cause", "message", "path", "line", "column", "name", "cells", "cells_omitted");
    if (value.keySet().stream().anyMatch(key -> !allowed.contains(key)))
      throw new Unsupported("unknown finding member");
    String code = string(value, "code");
    if (!code.matches("AE[1-8][0-9]{3}"))
      throw new IllegalArgumentException("invalid finding code");
    String cause = string(value, "cause");
    if (!cause.matches("[a-z][a-z0-9_]*"))
      throw new IllegalArgumentException("invalid finding cause");
    String message = string(value, "message");
    if (message.isEmpty()) throw new IllegalArgumentException("empty finding message");
    String path = optionalString(value, "path");
    String name = optionalString(value, "name");
    Long line = position(value, "line");
    Long column = position(value, "column");
    if ((line == null) != (column == null) || (line != null && path == null))
      throw new IllegalArgumentException("invalid finding position");
    return new EngineFinding(
        code,
        cause,
        message,
        path,
        line,
        column,
        name,
        FindingCells.parse(value.get("cells"), value.get("cells_omitted")));
  }

  private static String string(Map<String, Object> value, String key) {
    if (!(value.get(key) instanceof String text))
      throw new IllegalArgumentException("expected string: " + key);
    return text;
  }

  private static String optionalString(Map<String, Object> value, String key) {
    if (!value.containsKey(key)) return null;
    String text = string(value, key);
    if (text.isEmpty()) throw new IllegalArgumentException("empty finding " + key);
    return text;
  }

  private static Long position(Map<String, Object> value, String key) {
    if (!value.containsKey(key)) return null;
    if (!(value.get(key) instanceof Long number) || number < 1)
      throw new IllegalArgumentException("invalid position: " + key);
    return number;
  }
}
