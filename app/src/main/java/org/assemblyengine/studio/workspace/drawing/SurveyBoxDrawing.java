package org.assemblyengine.studio.workspace.drawing;

import java.util.List;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.tools.ToolSession;

/// The box of a module's survey, drawn with the gesture the drawing tools have for any box: two
/// corners and a height, by pointer or typed. It writes nothing to the design. Used on the event
/// thread.
public final class SurveyBoxDrawing {
  private record Open(ToolSession.HostDraft draft, Runnable abandoned) {}

  private final ToolPanel tools;
  private Open open;

  public SurveyBoxDrawing(ToolPanel tools) {
    this.tools = tools;
    tools.session().onChange(this::changed);
  }

  /// Opens the drawing.
  ///
  /// @param drawn given the box once the drawing has closed
  /// @param abandoned run when the drawing closes without one
  /// @return what takes the drawing down, if it is still open
  /// @throws ExtensionCalls.Refusal if the tools can't draw now, with why
  public Runnable draw(String title, Consumer<Jobs.Box> drawn, Runnable abandoned) {
    var session = tools.session();
    var refused = session.unavailableReason("begin");
    if (refused != null) throw new ExtensionCalls.Refusal(refused);
    var draft =
        new ToolSession.HostDraft(
            title,
            "The survey reads what the box covers.",
            false,
            new ToolClient.Box(),
            List.of(),
            (points, done) -> {
              open = null;
              done.accept(null);
              // The tool closes when the drawing is taken, which has to come first.
              SwingUtilities.invokeLater(() -> drawn.accept(box(points)));
            },
            null,
            "Use this box");
    tools.startDrawing(draft);
    if (session.hostDraft() != draft)
      throw new ExtensionCalls.Refusal("Studio couldn’t open the drawing tools.");
    var asked = new Open(draft, abandoned);
    open = asked;
    return () -> {
      if (open != asked) return;
      open = null;
      if (session.hostDraft() == draft) session.cancel();
    };
  }

  private void changed() {
    var current = open;
    if (current == null || tools.session().hostDraft() == current.draft()) return;
    open = null;
    current.abandoned().run();
  }

  /// The corners as drawn may be either way round on each axis.
  private static Jobs.Box box(List<Point> points) {
    var first = points.getFirst();
    var last = points.getLast();
    return new Jobs.Box(
        new Jobs.Cell(
            Math.min(first.x(), last.x()),
            Math.min(first.y(), last.y()),
            Math.min(first.z(), last.z())),
        new Jobs.Cell(
            Math.max(first.x(), last.x()),
            Math.max(first.y(), last.y()),
            Math.max(first.z(), last.z())));
  }
}
