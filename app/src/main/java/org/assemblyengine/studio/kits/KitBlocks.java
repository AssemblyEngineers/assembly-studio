package org.assemblyengine.studio.kits;

import java.awt.BorderLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import javax.swing.JComponent;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.view3d.KitPreviewCanvas;
import org.assemblyengine.studio.view3d.SceneSource;

/// The preview of one bay: a `.aekit` kit's blocks in 3D, or a flat drawing in fill colors where
/// there are no blocks to draw or no way to draw them, with a note of what is shown that isn't the
/// kit's blocks as the engine connects them.
///
/// Used on the event thread.
final class KitBlocks extends StudioPanel {
  private final JComponent flat;
  private final Prose note = Prose.small("", "text-muted");
  // Why the drawing is flat, or null while there is nothing to say of it.
  private String whyFlat;
  private KitPreviewCanvas canvas;
  private Supplier<Path> blockList;
  private KitStates states;
  private KitStates.Question painted;

  /// @param flat the flat drawing, which shows until [#draw3d]
  /// @param whyFlat what to say under it, or null
  KitBlocks(JComponent flat, String whyFlat) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    this.flat = flat;
    this.whyFlat = whyFlat;
    setOpaque(false);
    note.setName("kitPreviewNote");
    note.setFocusable(false);
    add(flat, BorderLayout.CENTER);
    add(note, BorderLayout.SOUTH);
    say();
  }

  /// Takes over from the flat drawing, or from the 3D preview of an earlier scene and engine.
  ///
  /// @param blockList the site's block list, or null while it has none
  /// @param painting gives the text of unsaved painting, or null for a kit that takes none
  /// @param builds runs each mesh build, away from the event thread
  void draw3d(
      SceneSource world,
      Supplier<Path> blockList,
      LanguageServer engine,
      KitPainting painting,
      Executor builds) {
    var before = drawing();
    close();
    this.blockList = blockList;
    canvas = new KitPreviewCanvas(world, builds, this::say, this::cannotDraw);
    states = new KitStates(engine, painting, this::redraw);
    swap(before, canvas);
    if (painted != null) show(painted);
  }

  /// Draws the section as it is now painted.
  void show(KitStates.Question next) {
    painted = next;
    flat.repaint();
    if (canvas == null) return;
    states.follow(next);
    redraw();
  }

  /// The engine's state changed, and with it perhaps the block list the site uses.
  void retry() {
    if (states == null) return;
    states.retry();
    redraw();
  }

  /// Whether the preview is drawn in 3D, and so can orbit.
  boolean orbits() {
    return canvas != null;
  }

  void orbit(String action) {
    if (canvas != null) canvas.orbit(action);
  }

  /// What takes the keyboard to orbit, or the flat drawing.
  JComponent drawing() {
    return canvas == null ? flat : canvas;
  }

  /// Releases the renderer and drops every answer still to come.
  void close() {
    if (canvas == null) return;
    states.stop();
    canvas.close();
  }

  // The colors that stand for blocks come from the theme.
  @Override
  public void updateUI() {
    super.updateUI();
    if (canvas != null) redraw();
  }

  private void cannotDraw(Throwable cause) {
    states.stop();
    states = null;
    swap(canvas, flat);
    canvas = null;
    whyFlat = "Studio can’t draw 3D here, so this is a flat drawing in paint colors.";
    note.setToolTipText(cause.getMessage());
    say();
  }

  private void swap(JComponent from, JComponent to) {
    remove(from);
    add(to, BorderLayout.CENTER);
    revalidate();
    repaint();
  }

  private void redraw() {
    say();
    if (painted == null) return;
    var section = painted.grids().kit().sections().get(painted.section());
    var fills = painted.grids().kit().fills();
    var paints = painted.grids().details().paints();
    var ids = fills.stream().map(fill -> fill.id()).toList();
    var cells = new ArrayList<KitPreviewCanvas.Cell>();
    for (int at = 0; at < section.cells().size(); at++) {
      var id = section.cells().get(at);
      if (id.isEmpty()) continue;
      int paint = ids.indexOf(id);
      var block = states.block(section.name(), at, id);
      // A brace's blocks start with its flat one.
      if (block == null) block = EngineKits.Block.written(paints.get(paint).blocks().getFirst());
      var color = StudioTheme.color(fills.get(paint).colorToken());
      cells.add(
          new KitPreviewCanvas.Cell(
              at % section.width(),
              at / section.width(),
              block.id(),
              block.properties(),
              color.getRed() << 16 | color.getGreen() << 8 | color.getBlue()));
    }
    canvas.show(
        new KitPreviewCanvas.Bay(
            section.width(),
            section.height(),
            KitEditor.repeatsDrawn(section),
            cells,
            blockList.get()));
  }

  private void say() {
    var lines = new ArrayList<String>();
    if (canvas == null) {
      if (whyFlat != null) lines.add(whyFlat);
    } else {
      // With no textures every cell is its paint color, and how blocks connect can't be seen.
      if (!canvas.textured()) lines.add("Paint colors: no block textures yet.");
      else {
        if (!canvas.plain().isEmpty()) lines.add(noModel(canvas.plain()));
        if (states != null && states.note() != null) lines.add(states.note());
      }
    }
    var text = String.join("\n", lines);
    if (!text.equals(note.getText())) {
      note.setText(text);
      note.getAccessibleContext().setAccessibleName(text);
    }
    note.setVisible(!lines.isEmpty());
  }

  private static String noModel(List<String> blocks) {
    var names = blocks.stream().map(id -> id.replaceFirst("^minecraft:", "")).distinct().toList();
    if (names.size() == 1)
      return "Studio has no model for " + names.getFirst() + ", so it shows its paint color.";
    var listed =
        names.size() <= 3
            ? String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast()
            : String.join(", ", names.subList(0, 2))
                + " and "
                + (names.size() - 2)
                + " more blocks";
    return "Studio has no model for " + listed + ", so they show their paint colors.";
  }
}
