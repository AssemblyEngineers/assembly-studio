package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;

/// A scene with the plan and finding layers over it: whatever the base draws, plus the boxes of
/// [PlanLayer] and [FindingLayer].
///
/// The layers are the workspace's and do not depend on which scene is under them, so a demo site's
/// built-in scene and a local site's tiles both get them from here. A change in either layer tells
/// the pane to look again, as a change of the base does.
public final class LayeredScene implements SceneSource, AutoCloseable {
  private final SceneSource base;
  private final PlanLayer plan;
  private final FindingLayer findings;
  private final ReviewLayer review;
  private final AnnotationLayer annotations;
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private volatile boolean designHidden;

  /// Puts empty layers over `base`.
  public LayeredScene(SceneSource base) {
    this.base = base;
    this.plan = new PlanLayer(base, this::changed);
    this.findings = new FindingLayer(this::changed);
    this.review = new ReviewLayer(this::changed);
    this.annotations = new AnnotationLayer(this::changed);
    base.onChange(this::baseChanged);
  }

  private void baseChanged() {
    plan.worldChanged();
    changed();
  }

  private void changed() {
    for (var listener : listeners) listener.run();
  }

  /// The layer of the cells the selected plan changes.
  public PlanLayer plan() {
    return plan;
  }

  /// The layer of the markers at the cells findings point at.
  public FindingLayer findings() {
    return findings;
  }

  /// The layer a review of a proposal draws: the cells that changed, or the design as it was or is.
  public ReviewLayer review() {
    return review;
  }

  public AnnotationLayer annotations() {
    return annotations;
  }

  /// Hides the base's design tiles, so a review that draws the design cells itself is not drawn
  /// over the design as it is now.
  public void hideDesign(boolean hide) {
    designHidden = hide;
    changed();
  }

  /// Whether the base's design tiles are hidden.
  public boolean isDesignHidden() {
    return designHidden;
  }

  /// Ends the layers' builder threads. The base is the caller's.
  @Override
  public void close() {
    plan.close();
    findings.close();
    review.close();
    annotations.close();
  }

  @Override
  public @Nullable TextureAtlas atlas() {
    return base.atlas();
  }

  @Override
  public List<TileMesh> meshes() {
    return base.meshes();
  }

  @Override
  public List<TileMesh> designMeshes() {
    if (comparing()) return plan.comparison().afterBlocks();
    return designHidden ? List.of() : base.designMeshes();
  }

  @Override
  public @Nullable BlockMeshes blocks() {
    return base.blocks();
  }

  @Override
  public DesignCells designCells() {
    return designHidden || comparing() ? DesignCells.NONE : base.designCells();
  }

  @Override
  public List<TileMesh> highlightMeshes() {
    return base.highlightMeshes();
  }

  /// Whether the plan is drawn in place of the design, which would otherwise be drawn over it.
  private boolean comparing() {
    return plan.comparison() != SceneComparison.NONE;
  }

  @Override
  public SceneComparison comparison() {
    return plan.comparison();
  }

  @Override
  public List<TileMesh> planMeshes() {
    return review.meshes();
  }

  @Override
  public List<TileMesh> findingMeshes() {
    return findings.meshes();
  }

  @Override
  public List<TileMesh> annotationMeshes() {
    return annotations.meshes();
  }

  @Override
  public boolean annotationsThroughTerrain() {
    return annotations.isThroughTerrain();
  }

  @Override
  public void onChange(Runnable listener) {
    listeners.add(listener);
  }

  @Override
  public void removeChangeListener(Runnable listener) {
    listeners.remove(listener);
  }
}
