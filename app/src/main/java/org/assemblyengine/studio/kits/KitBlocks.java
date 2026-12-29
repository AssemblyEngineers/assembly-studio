package org.assemblyengine.studio.kits;

import java.awt.BorderLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.swing.JComponent;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.kit.PopupText;
import org.assemblyengine.studio.view3d.KitPreviewCanvas;
import org.assemblyengine.studio.view3d.SceneSource;
import org.jspecify.annotations.Nullable;

/// The preview of one bay: a kit's blocks in 3D, or a flat drawing in fill colors until they are
/// drawn or where they can't be, with a note of what is shown that isn't the kit's blocks as the
/// engine connects them.
///
/// Used on the event thread.
final class KitBlocks extends StudioPanel {
  private final JComponent flat;
  private final Prose note = Prose.small("", "text-muted");
  // The whole note, of which the note shows less when the preview would lose half its height.
  private String whole = "";
  // Measures how much of it fits, without laying this panel out again.
  private final Prose measure = Prose.small("", "text-muted");
  // Why the drawing is flat, or null while there is nothing to say of it.
  private @Nullable String whyFlat;
  // What the renderer said when it couldn't draw, under the pointer with the note.
  private @Nullable String flatCause;
  private @Nullable KitPreviewCanvas canvas;
  private @Nullable Supplier<@Nullable Path> blockList;
  private @Nullable KitStates states;
  private KitStates.@Nullable Question painted;

  /// @param flat the flat drawing, which shows until [#draw3d]
  KitBlocks(JComponent flat) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    this.flat = flat;
    setOpaque(false);
    note.setName("kitPreviewNote");
    note.setFocusable(false);
    add(flat, BorderLayout.CENTER);
    add(note, BorderLayout.SOUTH);
    say();
  }

  /// The preview keeps at least half of the height. A longer note is cut there, and its last line
  /// in view ends in an ellipsis.
  @Override
  public void doLayout() {
    int gap = StudioTheme.px("space-4");
    int line = note.getFontMetrics(note.getFont()).getHeight();
    int most = Math.max(0, (getHeight() / 2 - gap) / line * line);
    var shown = getWidth() > 0 && getHeight() > 0 ? fitting(most) : whole;
    if (!shown.equals(note.getText())) note.setText(shown);
    // The note's height follows its width, which is this panel's from here on.
    note.setSize(getWidth(), note.getHeight());
    super.doLayout();
    if (!note.isVisible() || note.getHeight() <= most) return;
    note.setBounds(0, getHeight() - most, getWidth(), most);
    drawing().setBounds(0, 0, getWidth(), getHeight() - most - gap);
  }

  /// As much of the note as `height` holds, ending in an ellipsis when that isn't all of it.
  private String fitting(int height) {
    measure.setFont(note.getFont());
    measure.setWidthHint(getWidth());
    var shown = whole;
    for (int end = whole.length(); end > 0; ) {
      measure.setText(shown);
      if (measure.getPreferredSize().height <= height) break;
      end = Math.max(whole.lastIndexOf(' ', end - 1), whole.lastIndexOf('\n', end - 1));
      // A full stop before the ellipsis would read as the end of the note.
      shown = whole.substring(0, Math.max(0, end)).replaceFirst("[\\s.,]+$", "") + "…";
    }
    return shown;
  }

  /// Takes over from the flat drawing, or from the 3D preview of an earlier scene and engine.
  ///
  /// @param blockList the site's block list, or null while it has none
  /// @param builds runs each mesh build, away from the event thread
  void draw3d(
      SceneSource world,
      Supplier<@Nullable Path> blockList,
      LanguageServer engine,
      Executor builds) {
    var before = drawing();
    close();
    this.blockList = blockList;
    canvas = new KitPreviewCanvas(world, builds, this::say, this::cannotDraw);
    states = new KitStates(engine, this::redraw);
    swap(before, canvas);
    if (painted != null) show(painted);
  }

  /// Draws the section as it is now painted.
  void show(KitStates.Question next) {
    painted = next;
    flat.repaint();
    if (canvas == null) return;
    // The canvas and its states come and go together.
    Objects.requireNonNull(states).follow(next);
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
    Objects.requireNonNull(states).stop();
    canvas.close();
  }

  // The colors that stand for blocks come from the theme.
  @Override
  public void updateUI() {
    super.updateUI();
    if (canvas != null) redraw();
  }

  private void cannotDraw(Throwable cause) {
    // Only the canvas calls this.
    Objects.requireNonNull(states).stop();
    states = null;
    swap(Objects.requireNonNull(canvas), flat);
    canvas = null;
    whyFlat = "Studio can’t draw 3D here, so this is a flat drawing in paint colors.";
    flatCause = cause.getMessage();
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
      // Only a preview with a canvas redraws.
      var states = Objects.requireNonNull(this.states);
      var block = states.block(section.name(), at, id);
      var blocks = paints.get(paint).blocks();
      var written = block != null && states.compiled() ? written(blocks, block.id()) : null;
      // A brace's blocks start with its flat one.
      if (block == null) block = EngineKits.Block.written(blocks.getFirst());
      var color = StudioTheme.color(fills.get(paint).colorToken());
      cells.add(
          new KitPreviewCanvas.Cell(
              at % section.width(),
              at / section.width(),
              block.id(),
              block.properties(),
              color.getRed() << 16 | color.getGreen() << 8 | color.getBlue(),
              written));
    }
    Objects.requireNonNull(canvas)
        .show(
            new KitPreviewCanvas.Bay(
                section.width(),
                section.height(),
                KitEditor.repeatsDrawn(section),
                cells,
                Objects.requireNonNull(blockList).get()));
  }

  /// The names of the properties the paint writes for the block `id`, which for a brace is one of
  /// its slopes.
  private static Set<String> written(List<String> blocks, String id) {
    return blocks.stream()
        .map(EngineKits.Block::written)
        .filter(block -> block.id().equals(id))
        .flatMap(block -> block.properties().keySet().stream())
        .collect(Collectors.toUnmodifiableSet());
  }

  private void say() {
    var lines = new ArrayList<String>();
    if (canvas == null) {
      if (whyFlat != null) lines.add(whyFlat);
    } else {
      // With no textures every cell is its paint color, and how blocks connect can't be seen.
      if (!canvas.textured()) lines.add("Paint colors: no block textures yet.");
      else {
        lines.addAll(blockNotes(canvas.plain(), canvas.unlisted()));
        var without = names(canvas.answeredWithout());
        if (!without.isEmpty()) lines.add(checkedWithout(without));
        if (states != null && states.note() != null) lines.add(states.note());
      }
    }
    var text = String.join("\n", lines);
    if (!text.equals(whole)) {
      whole = text;
      note.setText(text);
      note.getAccessibleContext().setAccessibleName(text);
    }
    var cause = canvas == null ? flatCause : null;
    // All of a cut note stays under the pointer. A screen reader has it as the name already, so
    // the description is only what the name doesn't say.
    note.setToolTipText(
        text.isEmpty() ? null : tooltip(cause == null ? text : text + "\n" + cause));
    note.getAccessibleContext().setAccessibleDescription(cause == null ? "" : cause);
    note.setVisible(!lines.isEmpty());
  }

  private String tooltip(String text) {
    var metrics = getFontMetrics(StudioTheme.font("ui-body"));
    return "<html>"
        + PopupText.wrap(text, metrics, StudioTheme.px("dialog-width-compact"))
        + "</html>";
  }

  private static List<String> blockNotes(List<String> plain, List<String> unlisted) {
    var bare = names(plain);
    var lacked = names(unlisted);
    // When every block the list lacks also has no model, one line says both. Naming a block twice
    // leaves the preview no room in a small window.
    boolean together = !lacked.isEmpty() && bare.containsAll(lacked);
    var rest = together ? bare.stream().filter(name -> !lacked.contains(name)).toList() : bare;
    var lines = new ArrayList<String>();
    if (!rest.isEmpty())
      lines.add("Studio has no model for " + listed(rest) + ", so " + paintColor(rest));
    // Not an error of the kit, which may be right and the block list older than it.
    if (!lacked.isEmpty()) {
      var effect = together ? paintColor(lacked) : asWritten(lacked);
      lines.add("The block list doesn’t have " + listed(lacked) + ", so " + effect);
    }
    return lines;
  }

  private static String checkedWithout(List<String> names) {
    return "The site was last checked with another block list, so "
        + listed(names)
        + (names.size() == 1 ? " is" : " are")
        + " drawn as written.";
  }

  private static String paintColor(List<String> names) {
    return names.size() == 1 ? "it shows its paint color." : "they show their paint colors.";
  }

  private static String asWritten(List<String> names) {
    return names.size() == 1 ? "it’s drawn as written." : "they’re drawn as written.";
  }

  private static List<String> names(List<String> blocks) {
    return blocks.stream().map(id -> id.replaceFirst("^minecraft:", "")).distinct().toList();
  }

  /// Up to three names, or the first two and how many more.
  private static String listed(List<String> names) {
    if (names.size() == 1) return names.getFirst();
    return names.size() <= 3
        ? String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast()
        : String.join(", ", names.subList(0, 2)) + " and " + (names.size() - 2) + " more blocks";
  }
}
