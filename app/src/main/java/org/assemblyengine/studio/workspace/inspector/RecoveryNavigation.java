package org.assemblyengine.studio.workspace.inspector;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;

/// Where a settings message's recovery can take the builder, as the window supplies it.
record RecoveryNavigation(
    Consumer<Diagnostic> openFinding, Runnable openSettingsFile, BooleanSupplier hasSettingsFile) {
  static final RecoveryNavigation NONE = new RecoveryNavigation(null, null, () -> false);
}
