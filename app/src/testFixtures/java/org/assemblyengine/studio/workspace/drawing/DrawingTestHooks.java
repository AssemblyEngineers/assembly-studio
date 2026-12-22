package org.assemblyengine.studio.workspace.drawing;

import java.awt.Component;
import java.util.function.Consumer;
import javax.swing.JTextField;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;

/// Reaches the drawing package's package-private seams from tests in other packages, so the seams
/// stay out of the public surface the window uses.
public final class DrawingTestHooks {
  /// The coordinate entry a drawing tool opens over the 3D view, for finding it by class.
  public static final Class<? extends JTextField> DRAWING_EDITOR = ToolDrawingEditor.class;

  private DrawingTestHooks() {}

  public static boolean isOpen(JTextField drawingEditor) {
    return ((ToolDrawingEditor) drawingEditor).isOpen();
  }

  public static String text(ToolBlocker blocker) {
    return blocker.text();
  }

  public static void focusRequest(ToolPanel tools, Consumer<Component> request) {
    tools.focusRequest(request);
  }

  public static ElementInspector.MemberSelection selection(ToolPanel tools) {
    return tools.selection();
  }

  public static void startDrawing(ToolPanel tools, ToolSession.HostDraft draft) {
    tools.startDrawing(draft);
  }

  /// Runs what a tool that Engine started does to the preview.
  public static void showWorkerDrawing(ToolPanel tools, ToolClient.ToolInfo tool) {
    tools.showWorkerDrawing(tool);
  }

  public static boolean ownsActiveTool(ToolPanel tools, String componentId, String toolId) {
    return tools.ownsActiveTool(componentId, toolId);
  }

  public static void run(ToolPanel tools, String id) {
    tools.run(id);
  }

  public static String unavailableReason(ToolPanel tools, String id) {
    return tools.unavailableReason(id);
  }

  /// Runs the callback a finished drawing uses to select `element` in `file`.
  public static void selectDrawnElement(ToolPanel tools, String element, String file) {
    tools.selectDrawnElement(element, file);
  }
}
