package org.assemblyengine.studio.workspace.inspector;

import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JComponent;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanMaterials;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.workspace.site.SaveClock;

/// The inspector package's test seams, for tests of the window and its panes in other packages. The
/// seams stay package-private in the inspector package, so main code outside it cannot reach them.
public final class InspectorTestHooks {
  private InspectorTestHooks() {}

  public static ElementInspector.MemberSelection memberSelection(
      WorkspaceClient.ElementTarget target, WorkspaceClient.Members members, boolean readOnly) {
    return new ElementInspector.MemberSelection(target, members, readOnly);
  }

  public static String shownElement(ElementInspector inspector) {
    return inspector.shownElement();
  }

  public static DesignMessagePanel recoveryDetails(ElementInspector inspector) {
    return inspector.recoveryDetails();
  }

  public static boolean selectMessageAddress(ElementInspector inspector, ShapeId address) {
    return inspector.selectMessageAddress(address);
  }

  public static void focusRequest(ElementInspector inspector, Consumer<JComponent> request) {
    inspector.focusRequest(request);
  }

  public static boolean runAddressAction(ElementInspector inspector, ShapeId address, String id) {
    return inspector.runAddressAction(address, id);
  }

  public static void useSaveClock(ElementInspector inspector, SaveClock clock) {
    inspector.useSaveClock(clock);
  }

  public static void presentationProvider(
      ElementInspector inspector, MemberPresentation.Provider provider) {
    inspector.presentationProvider(provider);
  }

  public static Point parseCoordinates(String text) {
    return ExactCoordinates.parse(text);
  }

  public static MaterialPanel material(
      Function<PlanCells.Result, PlanMaterials.Summary> summarize) {
    return new MaterialPanel(summarize);
  }

  public static String text(MaterialPanel material) {
    return material.text();
  }
}
