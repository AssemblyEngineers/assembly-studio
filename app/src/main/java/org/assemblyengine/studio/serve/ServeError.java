package org.assemblyengine.studio.serve;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.ServeRefusal;

/// A refusal from `ae serve`, identified by code and message. A caller can retry `Content modified`
/// with another request, or answer `Session open` by showing the open session, and `Compile
/// stopped` by saying the design needs to change.
///
/// The [ServeRefusal] it was made from is the cause, and [#describe] gives the sentence for the
/// user that it holds. A refusal the table does not list is a plain `ServeError`.
public sealed class ServeError extends IOException {
  private final ServeRefusal refusal;

  private ServeError(ServeRefusal refusal) {
    super(refusal.getMessage(), refusal);
    this.refusal = refusal;
  }

  /// Types the refusal by its code and message.
  public static ServeError of(ServeRefusal refusal) {
    long code = refusal.code();
    String message = Objects.requireNonNull(refusal.getMessage());
    if (refusal.contentModified()) return new ContentModified(refusal);
    if (code == -32803)
      return switch (message) {
        case "Session open" -> new SessionOpen(refusal);
        case "Job running" -> new JobRunning(refusal);
        case "Compile stopped" -> new CompileStopped(refusal);
        case "Worker stopped" -> new WorkerStopped(refusal);
        case "Locked library" -> new LockedLibrary(refusal);
        case "Response too large" -> new ResponseTooLarge(refusal);
        default -> new ServeError(refusal);
      };
    if (code == -32602)
      return switch (message) {
        case "Unknown element",
            "Unknown group",
            "Unknown file",
            "Unknown member",
            "Unknown tool",
            "Unknown solver",
            "Unknown session",
            "Unknown pick",
            "Unknown range",
            "Unknown job" ->
            new Unknown(refusal);
        case "Invalid params",
            "No settings block",
            "Wrong kind",
            "Name taken",
            "Required member",
            "Pick count",
            "Duplicate element",
            "Invalid number",
            "Reversed range",
            "Input refused",
            "Invalid value" ->
            new Rejected(refusal);
        default -> new ServeError(refusal);
      };
    return new ServeError(refusal);
  }

  /// Types a refusal from its parts, as a replay of a recorded error does.
  public static ServeError of(long code, String message, Map<String, Object> data) {
    return of(new ServeRefusal(code, message, data));
  }

  /// The refusal as the connection read it.
  public ServeRefusal refusal() {
    return refusal;
  }

  /// The JSON-RPC error code.
  public long code() {
    return refusal.code();
  }

  /// The members of the error's `data`, empty when it has none.
  public Map<String, Object> data() {
    return refusal.data();
  }

  /// A sentence for the user.
  public String describe() {
    return refusal.describe();
  }

  /// A data member the table says this refusal carries, or empty when the engine left it out.
  Optional<String> text(String member) {
    return data().get(member) instanceof String s ? Optional.of(s) : Optional.empty();
  }

  /// The request was made for state that has since changed (`-32801`). Asking again for the
  /// retained snapshot or the current text is the answer.
  public static final class ContentModified extends ServeError {
    private ContentModified(ServeRefusal refusal) {
      super(refusal);
    }
  }

  /// A tool session is open, so another cannot begin (`-32803`).
  public static final class SessionOpen extends ServeError {
    private SessionOpen(ServeRefusal refusal) {
      super(refusal);
    }

    /// The id of the session that is open, to commit or cancel first.
    public Optional<String> session() {
      return text("session");
    }
  }

  /// A job is running, so a tool session cannot begin (`-32803`).
  public static final class JobRunning extends ServeError {
    private JobRunning(ServeRefusal refusal) {
      super(refusal);
    }

    /// The job that runs, or empty while its start is only queued.
    public Optional<String> job() {
      return text("job");
    }

    /// The queued start that has no job yet, when no job runs.
    public Optional<String> start() {
      return text("start");
    }
  }

  /// The compile the request needs was stopped (`-32803`).
  public static final class CompileStopped extends ServeError {
    private CompileStopped(ServeRefusal refusal) {
      super(refusal);
    }

    /// Why it stopped: `time_limit`, `overflow`, `exited` or `resource`.
    public Optional<String> reason() {
      return text("reason");
    }

    /// Whether the design, the lock or the context has to change, which only `time_limit` needs.
    public boolean needsChange() {
      return reason().filter("time_limit"::equals).isPresent();
    }
  }

  /// The worker ended while the request waited, so the session or job is begun again (`-32803`).
  public static final class WorkerStopped extends ServeError {
    private WorkerStopped(ServeRefusal refusal) {
      super(refusal);
    }

    /// Why it ended, such as `unresponsive` or `tool_failure`.
    public Optional<String> reason() {
      return text("reason");
    }
  }

  /// The file belongs to a locked library and does not change (`-32803`).
  public static final class LockedLibrary extends ServeError {
    private LockedLibrary(ServeRefusal refusal) {
      super(refusal);
    }

    /// The path of the locked file.
    public Optional<String> path() {
      return text("path");
    }
  }

  /// The reply was larger than `ae serve` will send (`-32803`).
  public static final class ResponseTooLarge extends ServeError {
    private ResponseTooLarge(ServeRefusal refusal) {
      super(refusal);
    }

    /// The bound in bytes, when the engine gave it.
    public Optional<Long> limit() {
      return data().get("limit") instanceof Long n ? Optional.of(n) : Optional.empty();
    }
  }

  /// The request named something `ae serve` does not have (`-32602`): an element, group, file,
  /// member, tool, solver, session or job.
  public static final class Unknown extends ServeError {
    private Unknown(ServeRefusal refusal) {
      super(refusal);
    }

    /// What kind of thing is unknown, as the message says it, such as `element` or `session`.
    public String subject() {
      return Objects.requireNonNull(getMessage()).substring("Unknown ".length());
    }

    /// The name the engine gave back in `data`, such as the tool or the session id, if it did.
    public Optional<String> name() {
      return data().values().stream()
          .filter(String.class::isInstance)
          .map(String.class::cast)
          .findFirst();
    }
  }

  /// A parameter was missing, of another type or not acceptable (`-32602`): `Invalid params`, `No
  /// settings block`, `Wrong kind`, `Name taken`, `Required member` and `Invalid value`.
  public static final class Rejected extends ServeError {
    private Rejected(ServeRefusal refusal) {
      super(refusal);
    }

    /// The member, kind, name, group or type the engine names in `data`, by its key.
    public Optional<String> detail(String key) {
      return text(key);
    }

    /// The finding a scene request was refused with, as the engine gave it in `data.finding`.
    public Optional<Map<String, Object>> finding() {
      return data().get("finding") instanceof Map<?, ?> finding
          ? Optional.of(Json.object(finding))
          : Optional.empty();
    }

    /// Whether this is the scene refusal `no_design`: the retained compile bound but lowered no
    /// elements, or none has bound, so the design layer has nothing to draw.
    public boolean noDesign() {
      return finding().map(f -> "no_design".equals(f.get("cause"))).orElse(false);
    }
  }
}
