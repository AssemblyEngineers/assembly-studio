package org.assemblyengine.studio.workspace.annotations;

import java.awt.Point;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JPopupMenu;
import javax.swing.JTextArea;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.ui.DialogScaffold;

/// Reaches the annotations package's package-private seams from tests in other packages, so the
/// seams stay out of the public surface the window uses.
public final class AnnotationsTestHooks {
  private AnnotationsTestHooks() {}

  public static CompletableFuture<Annotation> addAt(
      AnnotationsPanel panel, Annotation.Position at, String note) {
    return panel.addAt(at, note);
  }

  public static CompletableFuture<Annotation> addBox(
      AnnotationsPanel panel, Annotation.Box box, String note) {
    return panel.addBox(box, note);
  }

  public static DialogScaffold addForm(AnnotationsPanel panel, JTextArea note) {
    return panel.addForm(note);
  }

  public static DialogScaffold editForm(
      AnnotationsPanel panel, Annotation original, JTextArea note) {
    return panel.editForm(original, note);
  }

  public static void addPromptForTest(AnnotationsPanel panel, Consumer<DialogScaffold> prompt) {
    panel.addPromptForTest(prompt);
  }

  public static void addressedShape(
      AnnotationsPanel panel, Function<ShapeId, Optional<ElementShapes.Shape>> lookup) {
    panel.addressedShape(lookup);
  }

  public static JPopupMenu contextMenuAt(AnnotationsPanel panel, Point point) {
    return panel.contextMenuAt(point);
  }

  /// What a note is linked to, by the name of its [NoteLink] kind: `General`, `Unsettled`,
  /// `Linked`, `Missing` or `Uncertain`.
  public static String link(AnnotationsPanel panel, Annotation note) {
    return panel.link(note).getClass().getSimpleName();
  }

  public static String linkText(AnnotationsPanel panel, Annotation note) {
    return panel.linkText(note);
  }

  public static boolean lost(AnnotationsPanel panel, Annotation note) {
    return panel.lost(note);
  }

  public static CompletableFuture<List<Annotation>> refresh(AnnotationsPanel panel) {
    return panel.refresh();
  }

  public static void holdWorker(AnnotationsPanel panel, CompletableFuture<Void> release) {
    panel.holdWorkerForTest(release);
  }

  public static void select(AnnotationsPanel panel, String id) {
    panel.select(id);
  }

  public static void selection(
      AnnotationsPanel panel, Supplier<Optional<Annotations.Target>> supplier) {
    panel.selection(supplier);
  }

  public static void settledDesign(
      AnnotationsPanel panel, Supplier<Optional<List<LanguageServer.Element>>> design) {
    panel.settledDesign(design);
  }

  public static boolean sameTarget(Annotation note, Annotations.Target target) {
    return AnnotationsPanel.sameTarget(note, target);
  }

  public static Optional<Annotation.Position> shapePosition(ElementShapes.Shape shape) {
    return AnnotationsPanel.shapePosition(shape);
  }
}
