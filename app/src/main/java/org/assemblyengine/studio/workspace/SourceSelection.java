package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.Objects;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// What a pick in the source, the Site tree or the preview does to the shared selection, and Go to
/// element.
///
/// The caret, the tree, the preview and the Inspector each select and each follow. A caret that
/// moves because a pick revealed its element reports as [EditorPanel.CaretSelection#REVEAL], and
/// any other caret move follows only while the site's remembered selection lets it. A pick
/// publishes the selection before the editor starts its read, since the read is dropped once the
/// selection it started with has changed.
///
/// Browsing the tree keeps the preview's view. Go to asks to see the element's place, so it leaves
/// Render and Profile, which show no places.
final class SourceSelection {
  private final EditorPanel editor;
  private final LanguageServer language;
  private final ElementSelection selection;
  private final RememberedSelection remembered;
  private final SiteTree tree;
  private final ElementInspector inspector;
  private final View3dPane view;
  private final PreviewData preview;
  private final Runnable leavePlan;
  private final StatusBar status;

  /// Each part is a surface a pick reads or moves.
  ///
  /// @param remembered the site's restored selection, which a pick supersedes
  /// @param tree finds the declaration under the caret when the engine names no element there
  /// @param preview whether the preview shows a plan, in which case the caret and the preview
  ///   select nothing
  /// @param leavePlan returns the preview to the design when it shows a plan
  /// @param status says when an element cannot be found in its design file
  SourceSelection(
      EditorPanel editor,
      LanguageServer language,
      ElementSelection selection,
      RememberedSelection remembered,
      SiteTree tree,
      ElementInspector inspector,
      View3dPane view,
      PreviewData preview,
      Runnable leavePlan,
      StatusBar status) {
    this.editor = editor;
    this.language = language;
    this.selection = selection;
    this.remembered = remembered;
    this.tree = tree;
    this.inspector = inspector;
    this.view = view;
    this.preview = preview;
    this.leavePlan = leavePlan;
    this.status = status;
  }

  /// Follows the caret and the preview's picks. The scene reports its picks through `scene` too, or
  /// null for a site with no scene of its own.
  void link(@Nullable LocalScene scene) {
    editor.onElementAtCaret(selection::navigationRevision, this::followCaret);
    view.onElementPick(this::pickInPreview);
    view.onDeclarationPick(this::pickDeclarationInPreview);
    // Scene picks follow the same selection path as slice picks.
    if (scene != null) scene.bindSelection(selection, this::reveal);
  }

  /// Selects an element picked in the preview, or clears the selection with null.
  void pickInPreview(@Nullable String name) {
    if (preview.isPlanShowing()) return;
    remembered.supersede();
    selection.select(name, null, ElementSelection.Origin.PICKED);
    if (name != null) reveal(name);
  }

  /// Shows the element's source and its Inspector tab.
  void reveal(String name) {
    inspector.showElementTab();
    editor.reveal(name);
  }

  void goTo(LanguageServer.Element element) {
    if (view.mode() == ViewMode.RENDER || view.mode() == ViewMode.PROFILE)
      view.setMode(ViewMode.SCENE);
    pickInTree(element);
  }

  void pickInTree(LanguageServer.Element element) {
    var location = editor.location(element).orElse(null);
    if (location == null) {
      status.message("Studio couldn’t go to " + element.name() + " in its design file.");
      return;
    }
    remembered.supersede();
    leavePlan.run();
    // This choice owns the source read, so publish it before the editor captures its origin.
    selection.select(element.name(), location.file(), ElementSelection.Origin.PICKED);
    editor.reveal(element, location);
    inspector.showElementTab();
  }

  void pickInTree(SiteTree.Declaration declaration) {
    remembered.supersede();
    editor.open(declaration.file(), declaration.first() + 1, 1);
    leavePlan.run();
    selection.select(declaration.name(), declaration.file(), ElementSelection.Origin.PICKED);
    inspector.showElementTab();
  }

  private void followCaret(@Nullable String name, EditorPanel.CaretSelection source) {
    if (preview.isPlanShowing()) return;
    var file = editor.currentFile();
    if (source == EditorPanel.CaretSelection.REVEAL) {
      remembered.supersede();
    } else {
      if (!remembered.followsCaret(file)) return;
      if (name == null && file != null) name = tree.declarationAt(file, editor.caretLine() - 1);
    }
    // Keep the selection while editing its source if the retained element ranges cannot
    // locate the caret. A different file or a closed tab is not a source repair.
    if (name == null && file != null && file.equals(selection.file()) && sourceUnsettled(file))
      return;
    selection.select(name, name == null ? null : file);
  }

  private boolean sourceUnsettled(Path file) {
    if (language.elementsSnapshot().isEmpty()) return false;
    var path = file.toString().replace('\\', '/');
    return !Objects.equals(language.fileVersions().get(path), language.elementVersions().get(path))
        || language.diagnostics().stream()
            .anyMatch(d -> d.file().equals(path) && SolveStanding.designError(d));
  }

  private void pickDeclarationInPreview(View3dPane.DeclarationPick declaration) {
    remembered.supersede();
    if (language.designCurrent()) {
      var element =
          language.elements().stream()
              .filter(candidate ->
                  candidate.name().equals(declaration.name())
                      && declaration.file().equals(Path.of(candidate.path()))
                      && candidate.first() == declaration.line())
              .findFirst()
              .orElse(null);
      var location = editor.location(element).orElse(null);
      if (element == null || location == null) return;
      // The reveal captures the selection revision, so publish this pick before it starts reading.
      selection.select(element.name(), location.file(), ElementSelection.Origin.PICKED);
      editor.reveal(element, location);
    } else {
      // With a refused binding, the pick's document symbol supplies the current source line.
      editor.open(declaration.file(), declaration.line() + 1, 1);
      selection.select(declaration.name(), declaration.file(), ElementSelection.Origin.PICKED);
    }
    inspector.showElementTab();
  }
}
