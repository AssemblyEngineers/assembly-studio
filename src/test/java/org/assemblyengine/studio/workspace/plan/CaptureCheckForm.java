package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.nio.file.Path;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;

/// Opens the Check form for a capture, which needs the form's package-private constructor.
public final class CaptureCheckForm {
  private CaptureCheckForm() {}

  /// @return the form, shown over `parent`
  public static LocalCommandPanel open(Component parent, Path site, WorkspaceEngine engines) {
    var panel =
        LocalCommandPanel.withEngine(
            LocalCommandPanel.withOwner(
                new CheckEvidencePanel(site, () -> {}), new LocalCommandRuns()),
            engines);
    panel.bindResultAction(entry -> {});
    LocalCommandPanel.showDialog(parent, "Check applied change", panel);
    return panel;
  }
}
