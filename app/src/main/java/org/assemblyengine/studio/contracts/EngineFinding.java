package org.assemblyengine.studio.contracts;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.serve.ContractSchema;
import org.jspecify.annotations.Nullable;

/** A finding from the pinned Engine event and render contracts. */
public record EngineFinding(
    String code,
    String cause,
    String message,
    @Nullable String path,
    @Nullable Long line,
    @Nullable Long column,
    @Nullable String name,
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
      String code,
      String cause,
      String message,
      @Nullable String path,
      @Nullable Long line,
      @Nullable Long column,
      @Nullable String name) {
    this(code, cause, message, path, line, column, name, FindingCells.none());
  }

  public static final class Unsupported extends IllegalArgumentException {
    public Unsupported(String message) {
      super(message);
    }
  }

  static final Set<String> MEMBERS =
      Set.of(
          "code",
          "cause",
          "message",
          "path",
          "line",
          "column",
          "name",
          "cells",
          "cells_omitted",
          "steps",
          "explanation");

  /// Reads the shared finding shape. This is the one list of the members a finding may have, so
  /// every reader of an event's findings leaves the check to it, and an unknown member is refused
  /// as unsupported.
  public static EngineFinding parse(Map<String, @Nullable Object> value) {
    if (value.keySet().stream().anyMatch(key -> !MEMBERS.contains(key)))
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
    requireSteps(value);
    if (value.containsKey("explanation"))
      ContractSchema.validateFindingExplanation(value.get("explanation"));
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

  /// Checks the commands that an `ambiguous_solver` finding offers. Studio does not show them yet.
  private static void requireSteps(Map<String, @Nullable Object> value) {
    if (!value.containsKey("steps")) return;
    if (!(value.get("steps") instanceof List<?> steps) || steps.size() < 2)
      throw new IllegalArgumentException("invalid finding steps");
    for (var step : steps) {
      if (!(step instanceof Map<?, ?> members)
          || !members.keySet().equals(Set.of("text", "example"))
          || !members.values().stream().allMatch(v -> v instanceof String s && !s.isEmpty()))
        throw new IllegalArgumentException("invalid finding step");
    }
  }

  private static String string(Map<String, @Nullable Object> value, String key) {
    if (!(value.get(key) instanceof String text))
      throw new IllegalArgumentException("expected string: " + key);
    return text;
  }

  private static @Nullable String optionalString(Map<String, @Nullable Object> value, String key) {
    if (!value.containsKey(key)) return null;
    String text = string(value, key);
    if (text.isEmpty()) throw new IllegalArgumentException("empty finding " + key);
    return text;
  }

  private static @Nullable Long position(Map<String, @Nullable Object> value, String key) {
    if (!value.containsKey(key)) return null;
    if (!(value.get(key) instanceof Long number) || number < 1)
      throw new IllegalArgumentException("invalid position: " + key);
    return number;
  }
}
