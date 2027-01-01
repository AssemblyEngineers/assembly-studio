package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.assemblyengine.studio.agent.AgentContext;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.site.ElementSelection;

/// What an agent turn is told about where the builder is working: the selected element, the open
/// file, the camera, the findings list, and the world data the site uses.
///
/// Each part is read as the turn starts, on the event thread, so the agent hears what the builder
/// sees then.
final class AgentSiteContext {
  private final Path root;
  private final Path notes;
  private final ElementSelection selection;
  private final Supplier<Path> openFile;
  private final Supplier<Camera> camera;
  private final Supplier<List<Findings.Finding>> findings;
  private final Supplier<CommandFlow.Inputs> used;

  /// @param openFile the file open in the editor, relative to `root` or absolute, or null
  /// @param findings the findings the Findings list holds
  /// @param used the world snapshot and block list the site uses now
  AgentSiteContext(
      Path root,
      ElementSelection selection,
      Supplier<Path> openFile,
      Supplier<Camera> camera,
      Supplier<List<Findings.Finding>> findings,
      Supplier<CommandFlow.Inputs> used) {
    this(root, selection, openFile, camera, findings, used, Annotations.file(root));
  }

  AgentSiteContext(
      Path root,
      ElementSelection selection,
      Supplier<Path> openFile,
      Supplier<Camera> camera,
      Supplier<List<Findings.Finding>> findings,
      Supplier<CommandFlow.Inputs> used,
      Path notes) {
    this.root = root;
    this.notes = notes;
    this.selection = selection;
    this.openFile = openFile;
    this.camera = camera;
    this.findings = findings;
    this.used = used;
  }

  String text() {
    var eye = camera.get();
    var inputs = used.get();
    var file = openFile.get();
    return new AgentContext(
            selection.current() == null ? "" : selection.current(),
            file == null ? "" : (file.isAbsolute() ? root.relativize(file) : file).toString(),
            List.of(eye.x(), eye.y(), eye.z(), eye.yaw(), eye.pitch(), eye.distance()),
            findings.get().stream()
                .map(f -> f.severity() + " " + f.code() + " " + f.place() + ": " + f.message())
                .toList(),
            notes.toString(),
            // A fetch stores several snapshots, such as the whole site and its tiles. The agent is
            // told the one the site uses, so a plan it makes is made from what Studio checks.
            Objects.requireNonNullElse(inputs.snapshot(), ""),
            Objects.requireNonNullElse(inputs.registry(), ""))
        .text();
  }
}
