package org.assemblyengine.studio.workspace;

import java.util.ArrayList;
import java.util.List;

/// The order in which a window releases what it owns, as named stages that run once, in the order
/// they were added.
///
/// Every step runs even when an earlier one fails, so one broken part cannot keep a language
/// session, a render thread or a file watcher alive after the window has gone. The first failure is
/// rethrown once every step has run, with the others suppressed on it.
final class Teardown {
  /// One thing to release. Steps take no arguments and report failure by throwing.
  @FunctionalInterface
  interface Step {
    void close() throws Exception;
  }

  private record Stage(String name, List<Step> steps) {}

  private final List<Stage> stages = new ArrayList<>();
  private boolean ran;

  /// Adds a stage after every stage added so far.
  ///
  /// @param name why the stage comes where it does, for a reader and for a failure report
  Teardown then(String name, Step... steps) {
    if (ran) throw new IllegalStateException("The window has already been released.");
    stages.add(new Stage(name, List.of(steps)));
    return this;
  }

  /// The stage names in the order they run.
  List<String> order() {
    return stages.stream().map(Stage::name).toList();
  }

  /// Runs every step of every stage once. Later calls do nothing.
  void run() {
    if (ran) return;
    ran = true;
    RuntimeException first = null;
    for (var stage : stages)
      for (var step : stage.steps()) {
        try {
          step.close();
        } catch (Exception | Error failure) {
          var wrapped = new IllegalStateException("Closing failed: " + stage.name(), failure);
          if (first == null) first = wrapped;
          else first.addSuppressed(wrapped);
        }
      }
    if (first != null) throw first;
  }
}
