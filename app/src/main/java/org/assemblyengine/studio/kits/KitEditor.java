package org.assemblyengine.studio.kits;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Polygon;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import javax.swing.AbstractAction;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.SceneSource;

/// Paints which fill takes each cell of a kit's sections, with one bay of the section drawn in 3D:
/// with its blocks once it has a scene to take textures from, and until then as a flat drawing in
/// the fill colors. Nothing here reaches a world or a server.
///
/// There are two kinds of kit, which share the grid and nothing of how it is kept.
///
/// A `.aekit` file's grid is a view of the text in its editor tab. It holds no unsaved work of its
/// own: each stroke goes to the text through a [KitDocument], whose readings [#show] then draws,
/// and the tab saves, follows the disk and undoes. It also shows the blocks and legend letters of
/// its paints, and where each section stands on its path.
///
/// A kit in a format of an extension is read and written through that extension alone. The grid
/// holds its painting until [#save], which writes the file as a local document through the same
/// [StudioDocument] check as a design file, so a file changed on disk since it was opened is never
/// overwritten unasked.
public final class KitEditor extends StudioPanel {
  /// The palette entry for an empty cell, which every kit has.
  static final String EMPTY_LABEL = "Empty";

  // The engine sets no limit on a bay. Past 16 repeats the blocks are too small to make out in a
  // short pane, and the flat drawing, which the event thread paints, draws 16,000 blocks in about
  // 40 ms.
  private static final int PREVIEW_REPEATS = 16;
  private static final int PREVIEW_BLOCKS = 16_000;
  private static final Executor BUILDS =
      work -> Thread.ofVirtual().name("studio-kit-preview").start(work);

  // Where an extension's kit is saved, or null for a `.aekit` kit.
  private final StudioDocument document;
  // The text a `.aekit` kit is painted into, or null for an extension's kit.
  private final KitDocument text;
  private final Path file;
  private final String shownPath;
  private Contributions.KitFormat format;
  // Why this kit takes no painting, or null.
  private final String readOnly;
  // Set once the host has closed the editor, after which it takes no painting and starts no save.
  private boolean released;
  private List<Contributions.Fill> fills;
  private final List<String[]> cells = new ArrayList<>();
  private List<Contributions.Section> sections;
  // What the engine says beyond the grids, and the legend letters. Both are null for a kit of an
  // extension's format.
  private KitDetails details;
  private final KitLetters letters;
  private final JLabel path = Ui.small("", "text-primary");
  private final JLabel bay = Ui.small("", "text-primary");
  private final DefaultListModel<String> sectionNames = new DefaultListModel<>();
  private final JList<String> sectionList = new JList<>(sectionNames);
  private final DefaultListModel<String> paletteNames = new DefaultListModel<>();
  private final JList<String> palette = new JList<>(paletteNames);
  private final Grid grid;
  private final Preview preview;
  private final KitBlocks blocks;
  private final Prose bayNote = Prose.small("", "text-muted");
  private final JLabel status = StudioTheme.fg(new JLabel(), "text-secondary");
  private final JLabel cursorText = StudioTheme.fg(new JLabel(), "text-muted");
  // Each heading of a list, which a host's button can stand beside.
  private final StudioPanel sectionsHeading = new HeadingRow();
  private final StudioPanel paintsHeading = new HeadingRow();
  private final JButton save = Buttons.primary("Save kit");
  private final StudioPanel commands =
      new StudioPanel(new FlowLayout(FlowLayout.TRAILING, StudioTheme.px("space-8"), 0));
  private String original;
  private int section;
  private int column;
  private int row;
  // The cells painted by the press or key now down, not yet given to the text.
  private Gesture gesture;
  private boolean pressed;
  // Set while the lists are refilled from a new reading, which is no choice of the builder's.
  private boolean refilling;
  private boolean awaitingSaved;
  private boolean changed;
  private SaveWrite pendingWrite;
  // A format can trigger unload from inside serialization, before there is a pending disk write.
  private boolean serializing;
  private boolean savedHere;
  // Counts paints, so a save that finishes after more painting leaves the kit unsaved.
  private long revision;
  private Runnable saveAction = this::save;
  private Runnable onChange = () -> {};
  private ConflictPrompt conflict = new ConflictPrompt(path -> KEEP, () -> {}, true);

  /// The answers to a kit file that changed on disk, as for a design file.
  public static final int OVERWRITE = 0;

  public static final int RELOAD = 1;
  public static final int KEEP = 2;

  private record Backing(
      Contributions.KitFormat format,
      KitDetails details,
      KitDocument text,
      KitPainting letters,
      String readOnly) {}

  /// Opens the kit file `document`, read away from the event thread, shown as `shownPath`, through
  /// an extension's format.
  public KitEditor(StudioDocument document, String shownPath, Contributions.KitFormat format) {
    this(
        document,
        document.path(),
        document.text(),
        shownPath,
        Objects.requireNonNull(format).read(document.text()),
        new Backing(format, null, null, null, null));
  }

  /// The grid of the `.aekit` file at `file`, whose text reads as `grids` and takes its painting
  /// through `text`.
  ///
  /// @param readOnly why the kit takes no painting, or null when it does
  /// @param letters asked which letters unpainted paints would be given, or null for a kit that
  ///   takes no painting
  static KitEditor of(
      KitDocument text,
      EngineKits.Grids grids,
      Path file,
      String shownPath,
      String readOnly,
      KitPainting letters) {
    return new KitEditor(
        null,
        file,
        text.readText(),
        shownPath,
        grids.kit(),
        new Backing(null, grids.details(), Objects.requireNonNull(text), letters, readOnly));
  }

  private KitEditor(
      StudioDocument document,
      Path file,
      String original,
      String shownPath,
      Contributions.Kit kit,
      Backing backing) {
    super(new BorderLayout(StudioTheme.px("space-12"), StudioTheme.px("space-8")));
    this.document = document;
    this.text = backing.text();
    this.file = file;
    this.shownPath = Objects.requireNonNull(shownPath);
    this.format = backing.format();
    this.readOnly = backing.readOnly();
    this.details = backing.details();
    this.letters =
        details == null ? null : new KitLetters(backing.letters(), details, this::showLetters);
    this.original = original;
    if (kit.sections().isEmpty())
      throw new IllegalArgumentException(shownPath + " has no sections to paint.");
    fills = kit.fills();
    sections = new ArrayList<>(kit.sections());
    for (var each : sections) cells.add(each.cells().toArray(String[]::new));
    grid = new Grid();
    preview = new Preview();
    blocks =
        new KitBlocks(
            preview,
            details == null
                ? "This kit’s format gives no blocks, so this is a flat drawing in its fill colors."
                : null);
    setName("kitEditor");
    StudioTheme.bg(this, "surface-panel");
    int pad = StudioTheme.px("space-12");
    setBorder(Ui.pad(pad, pad, pad, pad));
    getAccessibleContext().setAccessibleName("Kit " + shownPath);
    add(header(pad), BorderLayout.NORTH);
    configureSectionAndPalette();
    add(paintingWorkspace(pad), BorderLayout.CENTER);
    updateStatus();
    followLetters();
  }

  /// Draws `grids`, what the text of a `.aekit` kit now reads as. The section, the cursor and the
  /// chosen paint stay where they can, by name.
  void show(EngineKits.Grids grids) {
    var next = grids.kit();
    var sectionName = sections.get(section).name();
    var paint = chosenPaint();
    boolean renamed =
        !next.sections().stream()
            .map(Contributions.Section::name)
            .toList()
            .equals(sections.stream().map(Contributions.Section::name).toList());
    boolean repainted =
        !next.fills().equals(fills) || !grids.details().paints().equals(details.paints());
    details = grids.details();
    original = text.readText();
    fills = next.fills();
    sections = new ArrayList<>(next.sections());
    cells.clear();
    for (var each : sections) cells.add(each.cells().toArray(String[]::new));
    refilling = true;
    try {
      if (renamed) refillSections();
      if (renamed || repainted) refillPalette(paint);
    } finally {
      refilling = false;
    }
    var names = sections.stream().map(Contributions.Section::name).toList();
    int at = names.indexOf(sectionName);
    section = at >= 0 ? at : Math.min(section, sections.size() - 1);
    applyGesture();
    // A tab ends its save before it records what it saved, so this waits for both.
    if (text.saving()) awaitingSaved = true;
    else if (awaitingSaved && !text.unsaved()) {
      savedHere = true;
      awaitingSaved = false;
    }
    showSection(section);
    followLetters();
    updateStatus();
    onChange.run();
  }

  private void refillSections() {
    sectionNames.clear();
    for (var each : sections) sectionNames.addElement(each.name());
  }

  private void refillPalette(String paint) {
    paletteNames.clear();
    // Before the rows go in: the list measures each as it arrives, and the last renderer knows
    // nothing of a paint added since.
    palette.setCellRenderer(new PaintRows(fills, details.paints(), letters, readOnly == null));
    for (var fill : fills) paletteNames.addElement(fill.label());
    paletteNames.addElement(EMPTY_LABEL);
    int index = paint.isEmpty() ? fills.size() : 0;
    for (int i = 0; i < fills.size(); i++) if (fills.get(i).id().equals(paint)) index = i;
    palette.setSelectedIndex(index);
  }

  /// The id of the chosen fill, or the empty string for Empty.
  private String chosenPaint() {
    int index = palette.getSelectedIndex();
    return index >= 0 && index < fills.size() ? fills.get(index).id() : "";
  }

  /// Asks which letters the paints as they now stand would have.
  private void followLetters() {
    if (letters != null) letters.follow(original, details, kit());
  }

  private void showLetters() {
    // Setting a row to itself has the list measure it again.
    for (int i = 0; i < paletteNames.size(); i++) paletteNames.set(i, paletteNames.get(i));
    describeCursor();
    grid.repaint();
  }

  /// The engine's state changed, so what it could not give before may be had now.
  void engineChanged() {
    if (letters != null) letters.retry();
    blocks.retry();
  }

  /// Draws the preview as the kit's blocks, with the textures of `world`, connected as `engine`
  /// says they connect. A kit of an extension's format has no blocks and keeps its flat drawing.
  ///
  /// @param blockList the site's block list, whose defaults complete the blocks a kit writes, or
  ///   null while it has none
  public void previewWith(SceneSource world, Supplier<Path> blockList, LanguageServer engine) {
    previewWith(world, blockList, engine, BUILDS);
  }

  void previewWith(
      SceneSource world, Supplier<Path> blockList, LanguageServer engine, Executor builds) {
    if (details == null || released) return;
    blocks.draw3d(world, blockList, engine, builds);
  }

  /// What shows the preview, which takes the keyboard when it can orbit.
  public JComponent preview() {
    return blocks.drawing();
  }

  /// Whether the preview is drawn in 3D, and so can orbit.
  public boolean orbits() {
    return blocks.orbits();
  }

  /// Turns the preview as one of [org.assemblyengine.studio.view3d.KitPreviewCanvas#ORBIT_ACTIONS]
  /// does, and does nothing for a flat drawing.
  public void orbit(String action) {
    blocks.orbit(action);
  }

  private void followPreview() {
    if (details != null)
      blocks.show(
          new KitStates.Question(
              original,
              text.pending() || gesture != null,
              new EngineKits.Grids(kit(), details),
              section));
    else preview.repaint();
  }

  private JComponent header(int pad) {
    var title = Ui.title(shownPath);
    status.setName("kitStatus");
    status.setFont(StudioTheme.font("ui-small"));
    save.setName("kitSave");
    save.putClientProperty("studio.actionId", "kit.save");
    save.addActionListener(event -> saveAction.run());
    var header = new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
    header.setOpaque(false);
    header.add(onOneBaseline(pad, title, status, cursorText), BorderLayout.CENTER);
    commands.setOpaque(false);
    commands.add(save);
    save.setVisible(readOnly == null);
    header.add(commands, BorderLayout.EAST);
    if (readOnly == null) return header;
    var reason = Prose.small(readOnly, "text-secondary");
    reason.setName("kitReadOnly");
    reason.setFocusable(false);
    var stack = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-4")));
    stack.setOpaque(false);
    stack.add(header, BorderLayout.NORTH);
    stack.add(reason, BorderLayout.SOUTH);
    return stack;
  }

  /// The title and what is said of it, sharing a baseline however tall the buttons beside them are.
  private static JComponent onOneBaseline(int gap, JComponent... texts) {
    var line = new StudioPanel(new GridBagLayout());
    line.setOpaque(false);
    var at = new GridBagConstraints();
    at.anchor = GridBagConstraints.BASELINE_LEADING;
    at.insets = new Insets(0, 0, 0, gap);
    for (var text : texts) {
      at.weightx = text == texts[texts.length - 1] ? 1 : 0;
      line.add(text, at);
    }
    return line;
  }

  /// Places a button of the host's ahead of Save kit.
  public void addHeaderAction(JButton button) {
    commands.add(button, 0);
  }

  private void configureSectionAndPalette() {
    for (var each : sections) sectionNames.addElement(each.name());
    sectionList.setName("kitSections");
    sectionList.getAccessibleContext().setAccessibleName("Sections");
    sectionList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    sectionList.setSelectedIndex(0);
    sectionList.addListSelectionListener(event -> {
      int index = sectionList.getSelectedIndex();
      if (refilling || event.getValueIsAdjusting() || index < 0 || index == section) return;
      commit();
      showSection(index);
    });
    for (var fill : fills) paletteNames.addElement(fill.label());
    paletteNames.addElement(EMPTY_LABEL);
    palette.setName("kitPalette");
    palette.getAccessibleContext().setAccessibleName("Paint with");
    palette.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    palette.setSelectedIndex(0);
    palette.setCellRenderer(
        details == null
            ? new Swatches()
            : new PaintRows(fills, details.paints(), letters, readOnly == null));
    palette.addListSelectionListener(event -> grid.repaint());
  }

  private JComponent paintingWorkspace(int pad) {
    var sectionColumn = column(new StudioPanel(), sectionsHeading, "Sections", sectionList);
    var paletteColumn =
        column(
            details == null ? new StudioPanel() : new NavigationWidth(),
            paintsHeading,
            readOnly == null ? "Paint with" : "Paints",
            palette);
    palette.setEnabled(readOnly == null);
    var help =
        Prose.small(
            readOnly == null
                ? "Arrow keys move, Space paints and Delete empties a cell. 1 to 9 choose a "
                    + (details == null ? "fill" : "paint")
                    + ", 0 chooses Empty."
                : "Arrow keys move over the cells.",
            "text-muted");
    help.setFocusable(false);
    help.setName("kitHelp");
    help.setAlignmentX(LEFT_ALIGNMENT);
    paletteColumn.add(help);
    cursorText.setFont(StudioTheme.font("ui-small"));
    cursorText.setName("kitCursor");

    var gridColumn = new StudioPanel();
    gridColumn.setOpaque(false);
    gridColumn.setLayout(new BoxLayout(gridColumn, BoxLayout.Y_AXIS));
    var gridLabel = Ui.small("Section", "text-secondary");
    gridLabel.setLabelFor(grid);
    for (var part : new JComponent[] {gridLabel, grid}) {
      part.setAlignmentX(LEFT_ALIGNMENT);
      gridColumn.add(part);
      gridColumn.add(Box.createVerticalStrut(StudioTheme.px("space-4")));
    }

    showSection(0);
    if (details == null)
      paletteColumn.setPreferredSize(
          new Dimension(
              StudioTheme.px("dock-navigation-width"), paletteColumn.getPreferredSize().height));

    var body = new StudioPanel();
    body.setOpaque(false);
    body.setLayout(new BoxLayout(body, BoxLayout.X_AXIS));
    // The lists and grid keep their own width; the bay preview takes what is left.
    body.add(scrolled(sectionColumn));
    body.add(Box.createHorizontalStrut(pad));
    body.add(scrolled(gridColumn));
    body.add(Box.createHorizontalStrut(pad));
    if (details != null) {
      body.add(sectionFacts());
      body.add(Box.createHorizontalStrut(pad));
    }
    body.add(scrolled(paletteColumn));
    body.add(Box.createHorizontalStrut(pad));
    bayNote.setName("kitBayNote");
    bayNote.setFocusable(false);
    var previewColumn = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-4")));
    previewColumn.setOpaque(false);
    previewColumn.add(blocks, BorderLayout.CENTER);
    previewColumn.add(bayNote, BorderLayout.SOUTH);
    // Asking for no width has the preview give way first, so the columns, one more of them for an
    // engine kit, keep the grid whole in a narrow window.
    if (details != null)
      previewColumn.setPreferredSize(new Dimension(0, previewColumn.getPreferredSize().height));
    body.add(previewColumn);
    for (var part : body.getComponents()) ((JComponent) part).setAlignmentY(TOP_ALIGNMENT);
    return body;
  }

  /// Where the section lies on its path and how long its bay is, in a column beside the grid. It is
  /// short, so it stays in view in a low pane, and it never gives up its width to scroll.
  private JComponent sectionFacts() {
    var facts = new StudioPanel();
    facts.setOpaque(false);
    facts.setLayout(new BoxLayout(facts, BoxLayout.Y_AXIS));
    var through = Ui.small("Path runs through", "text-secondary");
    through.setIcon(new PathMark(StudioTheme.px("space-8"), "text-secondary"));
    through.setIconTextGap(StudioTheme.px("space-4"));
    through.setLabelFor(path);
    var length = Ui.small("One bay is", "text-secondary");
    length.setLabelFor(bay);
    path.setName("kitPathCell");
    bay.setName("kitBay");
    for (var line : new JComponent[] {through, path, length, bay}) {
      line.setAlignmentX(LEFT_ALIGNMENT);
      facts.add(line);
      facts.add(Box.createVerticalStrut(StudioTheme.px(line == path ? "space-8" : "space-2")));
    }
    facts.setMinimumSize(facts.getPreferredSize());
    facts.setMaximumSize(new Dimension(facts.getPreferredSize().width, Integer.MAX_VALUE));
    return facts;
  }

  /// A palette column as wide as a navigation pane however long its block names are, and as tall as
  /// its rows are once their letters are known.
  private static final class NavigationWidth extends StudioPanel {
    @Override
    public Dimension getPreferredSize() {
      return new Dimension(
          StudioTheme.px("dock-navigation-width"), super.getPreferredSize().height);
    }
  }

  /// The corner that marks the cell on the path, in the grid and beside it.
  private record PathMark(int size, String token) implements Icon {
    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
      paint(g, StudioTheme.color(token), x, y, size);
    }

    /// A triangle in the bottom right corner of the square of `size` at `x`, `y`.
    static void paint(Graphics graphics, Color color, int x, int y, int size) {
      graphics.setColor(color);
      graphics.fillPolygon(new int[] {x + size, x + size, x}, new int[] {y, y + size, y + size}, 3);
    }

    @Override
    public int getIconWidth() {
      return size;
    }

    @Override
    public int getIconHeight() {
      return size;
    }
  }

  /// A column that scrolls when the pane is too short for it, as the bottom dock often is.
  private static JScrollPane scrolled(JComponent column) {
    // Asked each time, since an edit of a kit's text can widen or lengthen what a column holds.
    var scroll =
        new JScrollPane(column) {
          @Override
          public Dimension getPreferredSize() {
            // Room for the bar is kept, so that its coming never costs the column its width.
            var content = column.getPreferredSize();
            return new Dimension(
                content.width + getVerticalScrollBar().getPreferredSize().width, content.height);
          }

          @Override
          public Dimension getMaximumSize() {
            return new Dimension(getPreferredSize().width, Integer.MAX_VALUE);
          }
        };
    scroll.setBorder(null);
    scroll.setOpaque(false);
    scroll.getViewport().setOpaque(false);
    int step = StudioTheme.px("row-height-compact");
    scroll.getVerticalScrollBar().setUnitIncrement(step);
    scroll.getHorizontalScrollBar().setUnitIncrement(step);
    scroll.setMinimumSize(new Dimension(0, 0));
    return scroll;
  }

  /// A list's heading and the space under it. It is no taller with a button beside it, which in a
  /// short dock would cost the list its rows.
  private static final class HeadingRow extends StudioPanel {
    HeadingRow() {
      super(new BorderLayout(StudioTheme.px("space-4"), 0));
      setOpaque(false);
    }

    @Override
    public Dimension getPreferredSize() {
      var size = super.getPreferredSize();
      var label = ((BorderLayout) getLayout()).getLayoutComponent(BorderLayout.WEST);
      if (label != null) size.height = label.getPreferredSize().height + StudioTheme.px("space-4");
      return size;
    }

    @Override
    public Dimension getMaximumSize() {
      return new Dimension(Short.MAX_VALUE, getPreferredSize().height);
    }
  }

  private static StudioPanel column(
      StudioPanel column, StudioPanel headingRow, String heading, JComponent list) {
    column.setOpaque(false);
    column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
    var label = Ui.small(heading, "text-secondary");
    label.setLabelFor(list);
    label.setVerticalAlignment(JLabel.TOP);
    headingRow.add(label, BorderLayout.WEST);
    headingRow.setAlignmentX(LEFT_ALIGNMENT);
    list.setAlignmentX(LEFT_ALIGNMENT);
    StudioTheme.bg(list, "surface-panel");
    column.add(headingRow);
    column.add(list);
    return column;
  }

  /// Lets the workspace track a write started by the editor's Save button.
  public void onSave(Runnable action) {
    saveAction = Objects.requireNonNull(action);
  }

  /// Runs `listener` after each paint and save, so a host can update the save action.
  public void onChange(Runnable listener) {
    onChange = Objects.requireNonNull(listener);
  }

  /// Why this kit takes no painting, or null when it does.
  public String readOnlyReason() {
    return readOnly;
  }

  /// How a save asks about a kit file that changed on disk since it was opened: `decide` answers
  /// [#OVERWRITE], [#RELOAD] or [#KEEP], and `reload` reopens the file from disk for the second.
  public void onConflict(ToIntFunction<Path> decide, Runnable reload) {
    conflict =
        new ConflictPrompt(Objects.requireNonNull(decide), Objects.requireNonNull(reload), true);
  }

  public String shownPath() {
    return shownPath;
  }

  public boolean saving() {
    return text == null ? pendingWrite != null : text.saving();
  }

  /// The text the grid was last read from, or an extension's kit file as last read or written. A
  /// save that was refused or failed leaves the latter as it was.
  public String text() {
    return original;
  }

  /// Where the builder is in a grid, by name, for a grid read again from disk to take over.
  ///
  /// @param paint the id of the chosen fill, or the empty string for Empty
  record Place(String section, int column, int row, String paint) {}

  Place place() {
    return new Place(sections.get(section).name(), column, row, chosenPaint());
  }

  /// Moves to a cell of the section named `name`, or stays where this grid has no such section.
  void goTo(String name, int column, int row) {
    for (int i = 0; i < sections.size(); i++)
      if (sections.get(i).name().equals(name)) {
        showSection(i);
        moveTo(column, row);
      }
  }

  public Path file() {
    return file;
  }

  public boolean changed() {
    return text == null ? changed : text.unsaved();
  }

  /// Identifies the painting the user reviewed when Studio began preparing to quit. A `.aekit` kit
  /// counts the strokes its text has taken, since one on its way is not in the text yet.
  public long editRevision() {
    return text == null ? revision : text.strokes();
  }

  /// The grid, which takes the keyboard for painting.
  public JComponent grid() {
    return grid;
  }

  public JList<String> sections() {
    return sectionList;
  }

  /// The name of the section on the grid.
  public String selectedSection() {
    return sections.get(section).name();
  }

  /// Places a button of the host's beside the heading of the section list.
  public void addSectionsAction(JButton button) {
    sectionsHeading.add(button, BorderLayout.EAST);
  }

  /// Places a button of the host's beside the heading of the paint list.
  public void addPaintsAction(JButton button) {
    paintsHeading.add(button, BorderLayout.EAST);
  }

  public JList<String> palette() {
    return palette;
  }

  /// The kit as painted so far.
  public Contributions.Kit kit() {
    var current = new ArrayList<Contributions.Section>();
    for (int i = 0; i < sections.size(); i++) {
      var each = sections.get(i);
      current.add(
          new Contributions.Section(
              each.name(), each.width(), each.height(), each.bay(), Arrays.asList(cells.get(i))));
    }
    return new Contributions.Kit(fills, current);
  }

  /// Writes an extension's kit and saves the file away from the event thread. Completes on the
  /// event thread with why it couldn't, or empty once the file holds a kit that reads back as
  /// painted. On reload, completion follows the host's request to reopen. A `.aekit` kit is saved
  /// by its tab.
  public CompletableFuture<Optional<String>> save() {
    return save(conflict);
  }

  /// Saves as [#save] does, but asks nothing about a file that changed on disk or is gone: then
  /// nothing is written, `changedOnDisk` runs on the event thread, and the answer says why.
  public CompletableFuture<Optional<String>> saveWithoutAsking(Runnable changedOnDisk) {
    Objects.requireNonNull(changedOnDisk);
    return save(
        new ConflictPrompt(
            path -> {
              changedOnDisk.run();
              return KEEP;
            },
            () -> {},
            false));
  }

  private CompletableFuture<Optional<String>> save(ConflictPrompt prompt) {
    if (saving()) return CompletableFuture.completedFuture(Optional.of("The kit is still saving."));
    return saveAfter(null, prompt);
  }

  /// Serializes the final painting while the extension is still available, even if an earlier write
  /// must finish first.
  public CompletableFuture<Optional<String>> saveOnUnload() {
    var current = pendingWrite;
    // A save that asks nothing gives up on a changed file, so it can't stand for this one.
    if (current != null && current.revision() == revision && current.prompt().asks())
      return current.done();
    return saveAfter(current, conflict);
  }

  /// Whether the host has closed the editor.
  public boolean closed() {
    return released;
  }

  /// Releases the extension or the Engine on the EDT once the host closes the editor. Accepted
  /// writes already own their serialized text and can finish independently.
  public void releaseFormat() {
    released = true;
    format = null;
    if (letters != null) letters.stop();
    blocks.close();
    save.setEnabled(false);
  }

  private CompletableFuture<Optional<String>> saveAfter(SaveWrite previous, ConflictPrompt prompt) {
    var source = format;
    if (source == null) return CompletableFuture.completedFuture(Optional.of("The kit is closed."));
    if (serializing)
      return CompletableFuture.completedFuture(Optional.of("The kit is still saving."));
    String text;
    serializing = true;
    try {
      var kit = kit();
      text = source.write(previous == null ? original : previous.text(), kit);
      if (format == null)
        return CompletableFuture.completedFuture(Optional.of("The kit is closed."));
      boolean roundTrips = source.read(text).equals(kit);
      if (format == null)
        return CompletableFuture.completedFuture(Optional.of("The kit is closed."));
      if (!roundTrips)
        return CompletableFuture.completedFuture(
            failed("The extension wrote a kit that doesn’t read back as painted. Nothing saved."));
    } catch (RuntimeException | LinkageError failure) {
      return CompletableFuture.completedFuture(
          failed("The extension couldn’t write this kit. Nothing saved."));
    } finally {
      serializing = false;
    }
    var next = new SaveWrite(text, revision, prompt, new CompletableFuture<>());
    if (previous == null) return startWrite(next);
    return previous
        .done()
        .thenCompose(outcome ->
            outcome.isEmpty() || !previous.prompt().asks()
                ? startWrite(next)
                : CompletableFuture.completedFuture(outcome));
  }

  private record SaveWrite(
      String text,
      long revision,
      ConflictPrompt prompt,
      CompletableFuture<Optional<String>> done) {}

  /// @param asks whether it puts a question to the builder, whose answer the host's latest
  ///   callbacks then take
  private record ConflictPrompt(ToIntFunction<Path> decide, Runnable reload, boolean asks) {}

  private CompletableFuture<Optional<String>> startWrite(SaveWrite pending) {
    pendingWrite = pending;
    updateStatus();
    write(pending, null);
    return pending.done();
  }

  private void write(SaveWrite pending, StudioDocument.SaveConflict approved) {
    Thread.ofVirtual()
        .start(() -> {
          try {
            var blocked = replace(pending.text(), approved);
            SwingUtilities.invokeLater(
                () -> written(pending, blocked.orElse(null), approved != null));
          } catch (IOException failure) {
            SwingUtilities.invokeLater(() -> {
              pendingWrite = null;
              pending
                  .done()
                  .complete(
                      failed("Studio couldn’t save " + shownPath + ". Nothing changed on disk."));
            });
          }
        });
  }

  private Optional<StudioDocument.SaveConflict> replace(
      String text, StudioDocument.SaveConflict approved) throws IOException {
    synchronized (document) {
      document.setText(text);
      return approved == null
          ? document.trySaveRemakingFolder()
          : document.tryOverwriteRemakingFolder(approved);
    }
  }

  private void written(SaveWrite pending, StudioDocument.SaveConflict blocked, boolean retry) {
    try {
      if (blocked == null) {
        saved(pending);
      } else if (retry) {
        finishConflict(
            pending,
            shownPath
                + " changed again on disk. Your painting is still open. Save again to review the latest change.");
      } else {
        resolveConflict(pending, blocked);
      }
    } catch (RuntimeException | Error failure) {
      if (pendingWrite == pending) pendingWrite = null;
      pending.done().completeExceptionally(failure);
      throw failure;
    }
  }

  private void saved(SaveWrite pending) {
    pendingWrite = null;
    original = pending.text();
    savedHere = true;
    if (revision == pending.revision()) changed = false;
    updateStatus();
    onChange.run();
    pending.done().complete(Optional.empty());
  }

  private void resolveConflict(SaveWrite pending, StudioDocument.SaveConflict blocked) {
    int choice;
    try {
      var prompt = pending.prompt().asks() ? conflict : pending.prompt();
      choice = prompt.decide().applyAsInt(file);
    } catch (RuntimeException | LinkageError failure) {
      finishConflict(
          pending, "Studio couldn’t ask what to do with " + shownPath + ". Nothing saved.");
      return;
    }
    switch (choice) {
      // Approval belongs to this disk version even if the serialized write outlives its pane.
      case OVERWRITE -> write(pending, blocked);
      case RELOAD -> reload(pending);
      default ->
          finishConflict(
              pending, shownPath + " changed on disk. Nothing saved; your painting is still open.");
    }
  }

  private void reload(SaveWrite pending) {
    if (released) {
      finishConflict(pending, "Reopen " + shownPath + " once its extension is on.");
      return;
    }
    // Unload can replace the callbacks before the conflict is delivered or during its prompt.
    if (pending.prompt() != conflict) {
      finishConflict(pending, "Reopen " + shownPath + " to read it from disk.");
      return;
    }
    if (Files.notExists(file)) {
      // Nothing to reload, so the painting is the one copy left of this kit.
      finishConflict(pending, shownPath + " is gone. Nothing saved; your painting is still open.");
      return;
    }
    // The host can close this editor. Keep the write pending through the handoff so reentrant saves
    // cannot start on a retiring editor, and publish only after the host has handled the request.
    try {
      pending.prompt().reload().run();
    } catch (RuntimeException | LinkageError failure) {
      finishConflict(pending, "Studio couldn’t reload " + shownPath + " from disk.");
      return;
    }
    pendingWrite = null;
    if (!released) updateStatus();
    pending.done().complete(Optional.of("Reloaded " + shownPath + " from disk."));
  }

  private void finishConflict(SaveWrite pending, String reason) {
    pendingWrite = null;
    pending.done().complete(released ? Optional.of(reason) : failed(reason));
  }

  private Optional<String> failed(String reason) {
    updateStatus();
    status.setText(reason);
    status.setVisible(true);
    StudioTheme.fg(status, "danger-text");
    return Optional.of(reason);
  }

  /// Chooses the fill to paint with by its id, or the empty string for an empty cell.
  public void chooseFill(String id) {
    for (int i = 0; i < fills.size(); i++)
      if (fills.get(i).id().equals(id)) {
        choose(i);
        return;
      }
    if (id.isEmpty()) choose(fills.size());
    else throw new IllegalArgumentException("No fill " + id);
  }

  /// Chooses the palette row at `index` and brings it into view, also when it was chosen already
  /// and has since been scrolled away.
  private void choose(int index) {
    palette.setSelectedIndex(index);
    palette.ensureIndexIsVisible(index);
  }

  /// Moves the cursor to a cell, counted from the top left.
  public void moveTo(int column, int row) {
    var current = sections.get(section);
    this.column = Math.clamp(column, 0, current.width() - 1);
    this.row = Math.clamp(row, 0, current.height() - 1);
    showCursor();
  }

  /// Paints the cell under the cursor with the chosen fill.
  public void paintCell() {
    int index = palette.getSelectedIndex();
    setCell(index < 0 || index >= fills.size() ? "" : fills.get(index).id());
  }

  private void setCell(String id) {
    if (readOnly != null || released) return;
    var locked = text == null ? null : text.paintLocked();
    if (locked != null) {
      failed(locked);
      return;
    }
    var current = sections.get(section);
    var target = cells.get(section);
    int at = row * current.width() + column;
    var before = target[at];
    if (before.equals(id)) return;
    target[at] = id;
    if (noLetterFor(id)) {
      target[at] = before;
      failed(noLetterReason(id));
      return;
    }
    if (text == null) {
      changed = true;
      revision++;
      updateStatus();
    } else {
      if (gesture == null) gesture = new Gesture(current.name(), current.width(), current.height());
      gesture.add(at, before, id);
    }
    followLetters();
    sayCursor();
    grid.repaint();
    followPreview();
    onChange.run();
    if (!pressed) commit();
  }

  /// Gives the cells painted by one press to the text, as one stroke.
  private void commit() {
    if (gesture == null) return;
    var stroke = gesture.stroke();
    gesture = null;
    if (!stroke.cells().isEmpty()) text.paint(stroke);
  }

  /// Keeps the cells of a press still down painted over a new reading.
  private void applyGesture() {
    if (gesture == null) return;
    for (int i = 0; i < sections.size(); i++) {
      var each = sections.get(i);
      if (!gesture.fits(each)) continue;
      for (var cell : gesture.cells.entrySet()) cells.get(i)[cell.getKey()] = cell.getValue().to();
    }
  }

  /// What the press now down has painted. A cell painted twice keeps the paint it first had.
  private static final class Gesture {
    private final String section;
    private final int width;
    private final int height;
    private final Map<Integer, KitDocument.Change> cells = new LinkedHashMap<>();

    Gesture(String section, int width, int height) {
      this.section = section;
      this.width = width;
      this.height = height;
    }

    void add(int at, String from, String to) {
      var first = cells.containsKey(at) ? cells.get(at).from() : from;
      if (first.equals(to)) cells.remove(at);
      else cells.put(at, new KitDocument.Change(first, to));
    }

    boolean fits(Contributions.Section each) {
      return each.name().equals(section) && each.width() == width && each.height() == height;
    }

    KitDocument.Stroke stroke() {
      return new KitDocument.Stroke(section, width, height, cells);
    }
  }

  /// Whether `id`, just put in a cell, has no letter and the painting now needs more letters than
  /// the legend has left, which no save could give. A paint with a letter is always taken: after a
  /// save uses the last letters, painting with one is how the others are painted over.
  private boolean noLetterFor(String id) {
    return details != null
        && !id.isEmpty()
        && details.letter(id).isEmpty()
        && details.unlettered(kit()).size() > details.free();
  }

  private String noLetterReason(String paint) {
    var why =
        details.free() == 0
            ? "The legend already uses all 26 letters"
            : "Your new paints take the last of the 26 letters";
    return why + ", so " + label(paint) + " can’t have one.";
  }

  private void showSection(int index) {
    section = index;
    if (sectionList.getSelectedIndex() != index) sectionList.setSelectedIndex(index);
    moveTo(column, row);
    var current = sections.get(index);
    int drawn = repeatsDrawn(current);
    bayNote.setText(
        String.format("The preview shows %,d of this bay’s %,d cells.", drawn, current.bay()));
    bayNote.setVisible(drawn < current.bay());
    if (details != null) {
      var spot = details.spots().get(index);
      path.setText("Column " + (spot.column() + 1) + ", row " + (spot.row() + 1));
      bay.setText(
          String.format("%,d %s long", current.bay(), current.bay() == 1 ? "block" : "blocks"));
    }
    grid.revalidate();
    grid.repaint();
    followPreview();
  }

  private void showCursor() {
    grid.showCell(column, row);
    sayCursor();
    grid.repaint();
    if (preview != null) preview.repaint();
  }

  /// Names the cell under the cursor and what is in it, in the header and to assistive technology.
  /// Painting changes it as surely as moving does.
  private void sayCursor() {
    var current = sections.get(section);
    var id = cells.get(section)[row * current.width() + column];
    String fill = id.isEmpty() ? EMPTY_LABEL : label(id);
    cursorText.setText("Column " + (column + 1) + ", row " + (row + 1) + ": " + fill);
    describeCursor();
  }

  /// Says what is under the cursor to assistive technology, with its letter and whether the cell is
  /// the one on the path.
  private void describeCursor() {
    var current = sections.get(section);
    var id = cells.get(section)[row * current.width() + column];
    var said = new StringBuilder(current.name());
    said.append(", column ").append(column + 1).append(", row ").append(row + 1);
    said.append(", ").append(id.isEmpty() ? EMPTY_LABEL : label(id));
    if (details != null) {
      if (!id.isEmpty())
        letters
            .letter(id)
            .ifPresent(letter -> {
              boolean added = letters.standing(id) == KitLetters.Standing.PAINTING;
              said.append(added ? ", new letter " : ", letter ").append(letter);
            });
      var spot = details.spots().get(section);
      if (spot.column() == column && spot.row() == row) said.append(", on the path");
    }
    grid.getAccessibleContext().setAccessibleDescription(said.toString());
  }

  private String label(String id) {
    return fills.stream()
        .filter(fill -> fill.id().equals(id))
        .map(Contributions.Fill::label)
        .findFirst()
        .orElse(id);
  }

  private void updateStatus() {
    var warning = text == null ? null : warning();
    status.setText(warning != null ? warning : standing());
    status.setVisible(!status.getText().isEmpty());
    StudioTheme.fg(status, warning != null ? "danger-text" : "text-secondary");
    save.setEnabled(!released && changed() && !saving());
  }

  /// What the header warns of: a stroke given up, or the file changed under the text. What the file
  /// did gives way while it is being saved or takes no painting.
  private String warning() {
    var refusal = text.refusal();
    if (refusal != null) return refusal;
    return saving() || text.paintLocked() != null ? null : text.notice();
  }

  /// A file just opened has nothing to report; Saved only follows a save.
  private String standing() {
    if (readOnly != null) return "Read-only";
    var locked = text == null ? null : text.paintLocked();
    if (locked != null) return locked;
    if (saving()) return "Saving…";
    return changed() ? "Not saved" : savedHere ? "Saved" : "";
  }

  private Color fillColor(String id) {
    for (var fill : fills) if (fill.id().equals(id)) return StudioTheme.color(fill.colorToken());
    return null;
  }

  private final class Grid extends StudioPanel {
    Grid() {
      setOpaque(false);
      setName("kitGrid");
      setFocusable(true);
      getAccessibleContext().setAccessibleName("Section grid");
      bind("LEFT", () -> moveTo(column - 1, row));
      bind("RIGHT", () -> moveTo(column + 1, row));
      bind("UP", () -> moveTo(column, row - 1));
      bind("DOWN", () -> moveTo(column, row + 1));
      bind("shift LEFT", () -> paintAfter(-1, 0));
      bind("shift RIGHT", () -> paintAfter(1, 0));
      bind("shift UP", () -> paintAfter(0, -1));
      bind("shift DOWN", () -> paintAfter(0, 1));
      bind("SPACE", KitEditor.this::paintCell);
      bind("ENTER", KitEditor.this::paintCell);
      bind("DELETE", () -> setCell(""));
      bind("BACK_SPACE", () -> setCell(""));
      for (int digit = 0; digit <= 9; digit++) {
        int key = digit;
        bind(
            KeyStroke.getKeyStroke(KeyEvent.VK_0 + digit, 0),
            "fill" + digit,
            () -> chooseDigit(key));
      }
      var mouse =
          new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
              requestFocusInWindow();
              pressed = true;
              paintAt(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
              pressed = false;
              commit();
            }

            @Override
            public void mouseDragged(MouseEvent event) {
              paintAt(event);
            }
          };
      addMouseListener(mouse);
      addMouseMotionListener(mouse);
      addFocusListener(
          new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
              repaint();
              preview.repaint();
            }

            @Override
            public void focusLost(FocusEvent event) {
              pressed = false;
              commit();
              repaint();
              preview.repaint();
            }
          });
    }

    // A key past the last fill does nothing, so a digit never paints an unexpected fill.
    private void chooseDigit(int digit) {
      int index = digit == 0 ? fills.size() : digit - 1;
      if (digit == 0 || index < fills.size()) choose(index);
    }

    private void paintAfter(int dx, int dy) {
      moveTo(column + dx, row + dy);
      paintCell();
    }

    private void paintAt(MouseEvent event) {
      int size = cellSize();
      var current = sections.get(section);
      int x = (event.getX() - left()) / size;
      int y = (event.getY() - top()) / size;
      if (x < 0 || y < 0 || x >= current.width() || y >= current.height()) return;
      moveTo(x, y);
      if ((event.getModifiersEx() & InputEvent.BUTTON3_DOWN_MASK) != 0) setCell("");
      else paintCell();
    }

    private void bind(String key, Runnable action) {
      bind(KeyStroke.getKeyStroke(key), key, action);
    }

    private void bind(KeyStroke stroke, String key, Runnable action) {
      getInputMap().put(stroke, key);
      getActionMap()
          .put(
              key,
              new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                  action.run();
                }
              });
    }

    private int cellSize() {
      return StudioTheme.px("row-height-compact");
    }

    /// Scrolls a cell into view, with the outline of the cursor around it.
    private void showCell(int x, int y) {
      int size = cellSize();
      int edge = 2 * StudioTheme.px("stroke-focus");
      scrollRectToVisible(new Rectangle(x * size, y * size, size + edge, size + edge));
    }

    private int left() {
      return StudioTheme.px("stroke-focus");
    }

    private int top() {
      return StudioTheme.px("stroke-focus");
    }

    @Override
    public Dimension getPreferredSize() {
      var current = sections.get(section);
      int edge = 2 * StudioTheme.px("stroke-focus");
      return new Dimension(
          current.width() * cellSize() + edge, current.height() * cellSize() + edge);
    }

    @Override
    public Dimension getMaximumSize() {
      return getPreferredSize();
    }

    /// The letter of each painted cell, so its paint never rests on color alone, and the corner of
    /// the cell on the path.
    private void paintMarks(Graphics2D g, int size) {
      var current = sections.get(section);
      var target = cells.get(section);
      for (int y = 0; y < current.height(); y++) {
        for (int x = 0; x < current.width(); x++) {
          var id = target[y * current.width() + x];
          if (id.isEmpty()) continue;
          var color = fillColor(id);
          int px = left() + x * size;
          int py = top() + y * size;
          letters.letter(id).ifPresent(letter -> PaintRows.letter(g, letter, color, px, py, size));
        }
      }
      var spot = details.spots().get(section);
      var id = target[spot.row() * current.width() + spot.column()];
      var ink = id.isEmpty() ? StudioTheme.color("text-primary") : KitColors.ink(fillColor(id));
      int mark = StudioTheme.px("space-8");
      PathMark.paint(
          g,
          ink,
          left() + (spot.column() + 1) * size - mark - 1,
          top() + (spot.row() + 1) * size - mark - 1,
          mark);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      var g = (Graphics2D) graphics.create();
      try {
        var current = sections.get(section);
        var target = cells.get(section);
        int size = cellSize();
        int hairline = StudioTheme.px("stroke-hairline");
        for (int y = 0; y < current.height(); y++) {
          for (int x = 0; x < current.width(); x++) {
            var color = fillColor(target[y * current.width() + x]);
            int px = left() + x * size;
            int py = top() + y * size;
            g.setColor(color == null ? StudioTheme.color("surface-base") : color);
            g.fillRect(px, py, size, size);
            g.setColor(StudioTheme.color("border-subtle"));
            g.setStroke(new BasicStroke(hairline));
            g.drawRect(px, py, size, size);
          }
        }
        if (details != null) paintMarks(g, size);
        int focus = StudioTheme.px("stroke-focus");
        g.setColor(StudioTheme.color(hasFocus() ? "focus-ring" : "accent"));
        g.setStroke(new BasicStroke(focus));
        g.drawRect(left() + column * size, top() + row * size, size, size);
        // Some of the 26 paints are as blue as the cursor, so a line of the ground sets it off.
        if (details != null) {
          g.setColor(StudioTheme.color("surface-base"));
          g.setStroke(new BasicStroke(hairline));
          g.drawRect(
              left() + column * size + focus,
              top() + row * size + focus,
              size - 2 * focus,
              size - 2 * focus);
        }
      } finally {
        g.dispose();
      }
    }
  }

  /// How many cells of the section's bay the preview draws.
  static int repeatsDrawn(Contributions.Section section) {
    int affordable = Math.max(1, PREVIEW_BLOCKS / (section.width() * section.height()));
    return Math.min(section.bay(), Math.min(PREVIEW_REPEATS, affordable));
  }

  // Faces turned from the viewer lean toward the canvas behind them, so the shading reads in every
  // theme: a light fill never washes out to white, and a dark one never sinks into black.
  static final double TOP_SHADE = 0.25;
  static final double SIDE_SHADE = 0.5;

  /// `fill` moved `amount` of the way toward `canvas`.
  static Color shade(Color fill, Color canvas, double amount) {
    return new Color(
        (int) Math.round(fill.getRed() + (canvas.getRed() - fill.getRed()) * amount),
        (int) Math.round(fill.getGreen() + (canvas.getGreen() - fill.getGreen()) * amount),
        (int) Math.round(fill.getBlue() + (canvas.getBlue() - fill.getBlue()) * amount));
  }

  /// One bay of the section, drawn as blocks seen from above and to one side.
  private final class Preview extends StudioPanel {
    Preview() {
      setOpaque(false);
      setName("kitPreview");
      getAccessibleContext().setAccessibleName("Preview of one bay");
    }

    @Override
    public Dimension getPreferredSize() {
      int size = StudioTheme.px("row-height-compact");
      var current = sections.get(section);
      // It takes the room the columns leave, so a long bay asks for no more than a short one.
      int deep = Math.min(current.bay(), 8);
      return new Dimension((current.width() + deep) * size, (current.height() + deep) * size);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      var g = (Graphics2D) graphics.create();
      try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        var canvas = StudioTheme.color("surface-canvas");
        g.setColor(canvas);
        g.fillRect(0, 0, getWidth(), getHeight());
        var current = sections.get(section);
        var target = cells.get(section);
        int bay = repeatsDrawn(current);
        // Each depth step goes up and to the right by half a block, so a block shows its front,
        // its top and its right side.
        double size =
            Math.min(
                getWidth() / (current.width() + bay / 2.0 + 1),
                getHeight() / (current.height() + bay / 2.0 + 1));
        double depth = size / 2;
        double originX = (getWidth() - (current.width() * size + bay * depth)) / 2;
        double originY = (getHeight() - (current.height() * size + bay * depth)) / 2 + bay * depth;
        g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
        for (int z = bay - 1; z >= 0; z--) {
          for (int y = current.height() - 1; y >= 0; y--) {
            for (int x = 0; x < current.width(); x++) {
              var color = fillColor(target[y * current.width() + x]);
              if (color == null) continue;
              double fx = originX + x * size + z * depth;
              double fy = originY + y * size - z * depth;
              boolean openAbove = y == 0 || target[(y - 1) * current.width() + x].isEmpty();
              boolean openRight =
                  x == current.width() - 1 || target[y * current.width() + x + 1].isEmpty();
              if (openAbove)
                face(
                    g,
                    shade(color, canvas, TOP_SHADE),
                    fx,
                    fy,
                    fx + size,
                    fy,
                    fx + size + depth,
                    fy - depth,
                    fx + depth,
                    fy - depth);
              if (openRight)
                face(
                    g,
                    shade(color, canvas, SIDE_SHADE),
                    fx + size,
                    fy,
                    fx + size,
                    fy + size,
                    fx + size + depth,
                    fy + size - depth,
                    fx + size + depth,
                    fy - depth);
              face(g, color, fx, fy, fx + size, fy, fx + size, fy + size, fx, fy + size);
            }
          }
        }
        // The grid's cursor, on the front of the bay, so the preview shows where painting lands.
        int focus = StudioTheme.px("stroke-focus");
        g.setColor(StudioTheme.color(grid.hasFocus() ? "focus-ring" : "accent"));
        g.setStroke(new BasicStroke(focus));
        g.drawRect(
            (int) Math.round(originX + column * size),
            (int) Math.round(originY + row * size),
            (int) Math.round(size),
            (int) Math.round(size));
      } finally {
        g.dispose();
      }
    }

    private void face(Graphics2D g, Color color, double... corners) {
      var polygon = new Polygon();
      for (int i = 0; i < corners.length; i += 2)
        polygon.addPoint((int) Math.round(corners[i]), (int) Math.round(corners[i + 1]));
      g.setColor(color);
      g.fillPolygon(polygon);
      g.setColor(StudioTheme.color("border-subtle"));
      g.drawPolygon(polygon);
    }
  }

  private final class Swatches extends DefaultListCellRenderer {
    @Override
    public Component getListCellRendererComponent(
        JList<?> list, Object value, int index, boolean selected, boolean focused) {
      var label =
          (JLabel) super.getListCellRendererComponent(list, value, index, selected, focused);
      int size = StudioTheme.px("icon-sm");
      var color = index < fills.size() ? StudioTheme.color(fills.get(index).colorToken()) : null;
      label.setIcon(
          new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
              g.setColor(color == null ? StudioTheme.color("surface-base") : color);
              g.fillRect(x, y, size, size);
              g.setColor(StudioTheme.color("border-control"));
              g.drawRect(x, y, size - 1, size - 1);
            }

            @Override
            public int getIconWidth() {
              return size;
            }

            @Override
            public int getIconHeight() {
              return size;
            }
          });
      // The colors are the key to the grid, so a palette that can't paint keeps them.
      label.setDisabledIcon(label.getIcon());
      label.setIconTextGap(StudioTheme.px("space-8"));
      // Empty is always 0; only the first nine fills have a digit.
      String key = index == fills.size() ? "  0" : index < 9 ? "  " + (index + 1) : "";
      label.setText(readOnly == null ? value + key : String.valueOf(value));
      return label;
    }
  }
}
