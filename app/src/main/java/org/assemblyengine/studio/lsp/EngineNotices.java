package org.assemblyengine.studio.lsp;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// What the engine connection tells the maintainer has gone wrong: a failed start, a stopped design
/// check, or a stopped worker, and whether the engine is slow to start.
///
/// A failed start hides a stopped check, which hides a stopped worker. Writers run under the
/// server's lock, except a worker stop, which the reader thread records; readers take no lock, so
/// each notice is a volatile slot.
final class EngineNotices {
  private volatile @Nullable EngineNotice compile;
  private volatile @Nullable EngineNotice worker;
  private volatile @Nullable String startup;
  private volatile LanguageServer.@Nullable Refusal refusal;
  private volatile boolean slowStart;

  /// Clears every notice for a new connection.
  void begin() {
    compile = null;
    worker = null;
    startup = null;
    refusal = null;
    slowStart = false;
  }

  /// Records why the engine did not start, or why Studio won't start it again by itself.
  void startupFailed(String reason) {
    startup = reason;
    refusal = null;
  }

  /// Records a failed start that the engine explained itself.
  void startupRefused(String reason, LanguageServer.Refusal said) {
    startup = reason;
    refusal = said;
  }

  LanguageServer.@Nullable Refusal refusal() {
    return refusal;
  }

  void markSlow() {
    slowStart = true;
  }

  boolean slowStart() {
    return slowStart;
  }

  /// Records a stopped design check. `output` yields the engine's recent output for it.
  ///
  /// ae/compile/stopped carries no identity of the inputs it was compiling. One that arrives late,
  /// for the inputs chosen before the current ones, cannot be told from one for the current inputs,
  /// so it sets this notice again after a change of inputs cleared it. The notice then stays until
  /// the next status clears it.
  void compileStopped(CompileStop stop, String details, Supplier<List<String>> output) {
    compile = new EngineNotice(stop.sentence(), details, stop.retry(), stop.word(), output);
  }

  /// A later check published, or new inputs were accepted.
  void clearCompile() {
    compile = null;
  }

  @Nullable EngineNotice compile() {
    return compile;
  }

  /// Records a stopped worker, unless it only stopped to cancel.
  ///
  /// @return whether the notice changed
  boolean workerStopped(Map<String, @Nullable Object> params) {
    var reason = params.get("reason");
    if ("cancel_timeout".equals(reason)) return false;
    worker =
        new EngineNotice(
            ServeRefusal.workerStopped(reason),
            "ae/worker/stopped\n" + Json.encode(params),
            false,
            null,
            List::of);
    return true;
  }

  @Nullable EngineNotice worker() {
    return worker;
  }

  /// Clears the worker notice when it is still `seen`, and says whether it did.
  boolean clearWorker(@Nullable EngineNotice seen) {
    if (seen != worker) return false;
    worker = null;
    return true;
  }

  /// The headline the maintainer sees: a failed start first, then the current problem.
  Optional<String> headline() {
    var failedStartup = startup;
    if (failedStartup != null) return Optional.of(failedStartup);
    var current = current();
    return current == null ? Optional.empty() : Optional.of(current.headline());
  }

  /// A stopped check, else a stopped worker.
  @Nullable EngineNotice current() {
    var stopped = compile;
    return stopped == null ? worker : stopped;
  }

  Optional<String> details() {
    var current = current();
    return current == null ? Optional.empty() : Optional.ofNullable(current.details());
  }

  /// The current problem, or none while a failed start hides it.
  @Nullable EngineNotice problem() {
    return startup == null ? current() : null;
  }
}
