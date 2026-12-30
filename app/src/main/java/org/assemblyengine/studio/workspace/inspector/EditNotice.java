package org.assemblyengine.studio.workspace.inspector;

import java.awt.BorderLayout;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.workspace.inspector.InspectorEdits.Failure;
import org.assemblyengine.studio.workspace.inspector.InspectorEdits.Request;
import org.jspecify.annotations.Nullable;

/// The recovery shown for one settings edit that failed: its request, its action and the update
/// that rebuilds the action when the edit's retry stops or starts matching the form.
final class EditNotice extends StudioPanel {
  private static final String RETRY_EDIT = "inspector.retry-edit";
  private static final String RECOVER_SETTING = "inspector.recover-setting";

  private @Nullable Request request;
  private DesignMessage.@Nullable Action action;
  private @Nullable Runnable update;

  EditNotice() {
    super(new BorderLayout());
    setOpaque(false);
    FocusReturn.install(this);
  }

  DesignMessage.@Nullable Action action(String id) {
    return DesignMessage.Action.matching(action, id);
  }

  void begin(Request request) {
    this.request = request;
    hideRecovery();
  }

  boolean owns(Request request) {
    return this.request == request;
  }

  /// Takes the notice for an edit that started behind another, unless it already tells of a
  /// failure.
  boolean claim(Request request) {
    if (owns(request)) return true;
    if (action != null) return false;
    begin(request);
    return true;
  }

  void clear() {
    request = null;
    hideRecovery();
  }

  private void hideRecovery() {
    update = null;
    if (action == null) return;
    action = null;
    DesignMessagePanel.replace(this, null);
  }

  void refresh() {
    if (update != null) update.run();
  }

  void recover(Failure failure, BooleanSupplier matching, Runnable retry, Runnable go) {
    update =
        () -> {
          String id = matching.getAsBoolean() ? RETRY_EDIT : RECOVER_SETTING;
          if (action(id) != null) return;
          action =
              id.equals(RETRY_EDIT)
                  ? new DesignMessage.Action(RETRY_EDIT, "Retry", retry)
                  : new DesignMessage.Action(RECOVER_SETTING, "Go to setting", go);
          DesignMessagePanel.replace(
              this,
              new DesignMessagePanel(
                  new DesignMessage(
                      DesignMessage.Kind.PROBLEM, failure.message(), failure.details(), action)));
        };
    refresh();
  }
}
