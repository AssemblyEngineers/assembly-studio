package org.assemblyengine.studio.workspace.editor;

import java.awt.Component;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.jspecify.annotations.Nullable;

/// Publishes file reads on the event thread and presents an ordinary open's retry.
class EditorOpenDelivery {
  record Failure(String headline, @Nullable String reason, String details, Runnable retry) {}

  void post(Runnable delivery) {
    SwingUtilities.invokeLater(delivery);
  }

  void failed(Component parent, Consumer<String> status, Failure failure) {
    if (!parent.isShowing()) {
      status.accept(failure.headline());
      return;
    }
    ProblemDetails.show(
        parent,
        "Open file",
        failure.headline(),
        failure.reason(),
        failure.details(),
        "file.open-design",
        failure.retry());
  }
}
