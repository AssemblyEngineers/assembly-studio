package org.assemblyengine.studio.workspace;

import java.util.Optional;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.jspecify.annotations.Nullable;

/// What the window's tools and status ask about the solves extension modules run. Before a module
/// loads, and in a window that hosts no extensions, no job runs.
interface ExtensionJobsStatus {
  /// Whether a module's solve is running.
  boolean busy();

  /// What the first active module job is doing, such as "Solving grade", or null when none runs.
  @Nullable String activeJob();

  /// Whether that job is a survey, which the controls that stop it name.
  default boolean surveying() {
    return false;
  }

  /// Stops every module's running solve.
  void cancelRunning();

  /// Tells the jobs a member was written, and says whether one of them changed its answers.
  boolean memberWritten(ElementInspector.MemberChange change);

  /// The newest stop of any element's solve, for the design as a whole.
  Optional<Jobs.StopAge> anyStop();

  /// Takes down what modules were told about a solve waiting to be started, once none waits.
  void solveAnswered();
}
