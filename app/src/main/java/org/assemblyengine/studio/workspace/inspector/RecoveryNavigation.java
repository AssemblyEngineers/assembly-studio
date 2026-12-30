package org.assemblyengine.studio.workspace.inspector;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.jspecify.annotations.Nullable;

/// Where a settings message's recovery can take the builder, as the window supplies it.
record RecoveryNavigation(
    @Nullable Consumer<Diagnostic> openFinding,
    @Nullable Runnable openSettingsFile,
    BooleanSupplier hasSettingsFile) {
  static final RecoveryNavigation NONE = new RecoveryNavigation(null, null, () -> false);

  /// The id of the command that opens the finding that keeps settings read-only.
  static final String OPEN_BLOCKING_FINDING = "inspector.open-blocking-finding";

  /// The id of the command that opens the site's settings file.
  static final String OPEN_SETTINGS_FILE = "inspector.open-settings-file";
}
