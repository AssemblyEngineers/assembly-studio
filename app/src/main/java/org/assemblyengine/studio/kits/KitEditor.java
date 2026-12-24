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
import java.util.List;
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
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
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
/// the fill colors. The kit file is read and painted either through the Engine ([KitPainting]) or,
/// for a format of an extension, through that extension alone. A kit read through the Engine also
/// shows the blocks and legend letters of its paints, and where each section stands on its path.
/// Saving writes the kit file as a local document, through the same [StudioDocument] check as a
/// design file, so a file changed on disk since it was opened is never overwritten unasked. Nothing
/// here reaches a world or a server.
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

  private final StudioDocument document;
  private final Path file;
  private final String shownPath;
  private Contributions.KitFormat format;
  private KitPainting painting;
  // Why this kit takes no painting, or null.
  private final String readOnly;
  private final boolean extensionKit;
  // Set once the host has closed the editor, after which it takes no painting and starts no save.
  private boolean released;
  // Why painting and saving wait for now, or null.
  private String held;
  // Told of each save, or null for a kit whose saves the Engine does not hear of from here.
  private LanguageServer language;
  private final List<Contributions.Fill> fills;
  private final List<String[]> cells = new ArrayList<>();
  private final List<Contributions.Section> sections;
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
  private final JButton save = Buttons.primary("Save kit");
  private final StudioPanel commands =
      new StudioPanel(new FlowLayout(FlowLayout.TRAILING, StudioTheme.px("space-8"), 0));
  private String original;
  private int section;
  private int column;
  private int row;
  private boolean changed;
  private SaveWrite pendingWrite;
  // A format can trigger unload from inside serialization, before there is a pending disk write.
  private boolean serializing;
  private boolean savedHere;
  // What has become of the file outside Studio since it was last read or written, as the host says
  // it, or null while they agree.
  private String outside;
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
      Contributions.KitFormat format, KitDetails details, KitPainting painting, String readOnly) {}

  /// Opens the kit file `document`, read away from the event thread, shown as `shownPath`, through
  /// an extension's format.
  public KitEditor(StudioDocument document, String shownPath, Contributions.KitFormat format) {
    this(
        document,
        shownPath,
        Objects.requireNonNull(format).read(document.text()),
        new Backing(format, null, null, null));
  }

  /// Opens the kit of `grids`, which the text of `document` reads as, and saves it through
  /// `painting`.
  public KitEditor(
      StudioDocument document, String shownPath, EngineKits.Grids grids, KitPainting painting) {
    this(
        document,
        shownPath,
        grids.kit(),
        new Backing(null, grids.details(), Objects.requireNonNull(painting), null));
  }

  /// Shows the kit of `grids` with no way to paint or save it, and says why.
  public static KitEditor readOnly(
      StudioDocument document, String shownPath, EngineKits.Grids grids, String reason) {
    return new KitEditor(
        document,
        shownPath,
        grids.kit(),
        new Backing(null, grids.details(), null, Objects.requireNonNull(reason)));
  }

  private KitEditor(
      StudioDocument document, String shownPath, Contributions.Kit kit, Backing backing) {
    super(new BorderLayout(StudioTheme.px("space-12"), StudioTheme.px("space-8")));
    this.document = Objects.requireNonNull(document);
    this.file = document.path();
    this.shownPath = Objects.requireNonNull(shownPath);
    this.format = backing.format();
    this.painting = backing.painting();
    this.readOnly = backing.readOnly();
    this.extensionKit = backing.format() != null;
    this.details = backing.details();
    this.letters = details == null ? null : new KitLetters(painting, details, this::showLetters);
    this.original = document.text();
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
    blocks.draw3d(world, blockList, engine, painting, builds);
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
          new KitStates.Question(original, changed, new EngineKits.Grids(kit(), details), section));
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
      if (!event.getValueIsAdjusting() && sectionList.getSelectedIndex() >= 0)
        showSection(sectionList.getSelectedIndex());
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
    var sectionColumn = column(new StudioPanel(), "Sections", sectionList);
    var paletteColumn =
        column(
            details == null ? new StudioPanel() : new NavigationWidth(),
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
    var scroll = new JScrollPane(column);
    scroll.setBorder(null);
    scroll.setOpaque(false);
    scroll.getViewport().setOpaque(false);
    int step = StudioTheme.px("row-height-compact");
    scroll.getVerticalScrollBar().setUnitIncrement(step);
    scroll.getHorizontalScrollBar().setUnitIncrement(step);
    // Room for the bar is kept, so that its coming never costs the column its width.
    int width =
        column.getPreferredSize().width + scroll.getVerticalScrollBar().getPreferredSize().width;
    scroll.setPreferredSize(new Dimension(width, column.getPreferredSize().height));
    scroll.setMaximumSize(new Dimension(width, Integer.MAX_VALUE));
    scroll.setMinimumSize(new Dimension(0, 0));
    return scroll;
  }

  private static StudioPanel column(StudioPanel column, String heading, JComponent list) {
    column.setOpaque(false);
    column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
    var label = Ui.small(heading, "text-secondary");
    label.setAlignmentX(LEFT_ALIGNMENT);
    label.setLabelFor(list);
    list.setAlignmentX(LEFT_ALIGNMENT);
    StudioTheme.bg(list, "surface-panel");
    column.add(label);
    column.add(Box.createVerticalStrut(StudioTheme.px("space-4")));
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

  /// Records each save and tells `engine` of it, as the editor does for a text tab, so it checks
  /// the file again.
  public void reportSavesTo(LanguageServer engine) {
    language = Objects.requireNonNull(engine);
  }

  /// Why this kit takes no painting, or null when it does.
  public String readOnlyReason() {
    return readOnly;
  }

  /// Makes painting and saving wait, for the reason given, or lets them go on with null.
  public void hold(String reason) {
    held = reason;
    updateStatus();
    onChange.run();
  }

  /// Why painting and saving wait for now, or null when they don't.
  public String holdReason() {
    return held;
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
    return pendingWrite != null;
  }

  /// The file's text as last read or written. A save that was refused or failed leaves it as it
  /// was.
  public String text() {
    return original;
  }

  /// Says in the header what became of the file outside Studio, until a save replaces the file, or
  /// stops saying it with null.
  public void outsideChange(String notice) {
    if (Objects.equals(outside, notice)) return;
    outside = notice;
    updateStatus();
  }

  /// What the header says became of the file outside Studio, or null.
  public String outsideChange() {
    return outside;
  }

  /// Where the builder is in a grid, by name, for a grid read again from disk to take over.
  ///
  /// @param paint the id of the chosen fill, or the empty string for Empty
  record Place(String section, int column, int row, String paint) {}

  Place place() {
    int index = palette.getSelectedIndex();
    var paint = index >= 0 && index < fills.size() ? fills.get(index).id() : "";
    return new Place(sections.get(section).name(), column, row, paint);
  }

  /// Returns to `place` as far as this grid has it: a section or fill that is gone leaves the first
  /// one, and the cursor stays inside the section shown.
  void goTo(Place place) {
    for (int i = 0; i < sections.size(); i++)
      if (sections.get(i).name().equals(place.section())) showSection(i);
    moveTo(place.column(), place.row());
    if (place.paint().isEmpty() || fills.stream().anyMatch(f -> f.id().equals(place.paint())))
      chooseFill(place.paint());
  }

  public Path file() {
    return file;
  }

  public boolean changed() {
    return changed;
  }

  /// Identifies the painting the user reviewed when Studio began preparing to quit.
  public long editRevision() {
    return revision;
  }

  /// The grid, which takes the keyboard for painting.
  public JComponent grid() {
    return grid;
  }

  public JList<String> sections() {
    return sectionList;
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

  /// Paints the kit's text and saves the file away from the event thread. Completes on the event
  /// thread with why it couldn't, or empty once the file holds a kit that reads back as painted. On
  /// reload, completion follows the host's request to reopen.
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
    if (readOnly != null) return CompletableFuture.completedFuture(Optional.of(readOnly));
    if (held != null) return CompletableFuture.completedFuture(Optional.of(held));
    return painting == null ? saveAfter(null, prompt) : savePainted(prompt);
  }

  /// The painting is asked for off the event thread, so the save is pending from here on, and more
  /// cells painted meanwhile leave the kit unsaved.
  private CompletableFuture<Optional<String>> savePainted(ConflictPrompt prompt) {
    var pending = new SaveWrite(null, null, revision, prompt, new CompletableFuture<>());
    pendingWrite = pending;
    updateStatus();
    CompletableFuture<KitPainting.Painted> asked;
    try {
      asked = painting.paint(original, new EngineKits.Grids(kit(), details));
    } catch (RuntimeException | Error failure) {
      // Left pending, every later save would answer that the kit is still saving.
      notAsked(pending, failure);
      return pending.done();
    }
    asked.thenAccept(painted -> painted(pending, painted));
    return pending.done();
  }

  private void notAsked(SaveWrite pending, Throwable failure) {
    StudioDiagnostics.record("kit paint not asked error=" + failure.getClass().getSimpleName());
    finishConflict(
        pending,
        (failure instanceof OutOfMemoryError
                ? "Studio ran out of memory asking the engine to paint."
                : "Studio couldn’t ask the engine to paint.")
            + " Nothing saved.");
  }

  private void painted(SaveWrite pending, KitPainting.Painted painted) {
    if (released) finishConflict(pending, "The kit is closed.");
    else if (painted.refusal() != null) finishConflict(pending, painted.refusal());
    else
      startWrite(
          new SaveWrite(
              painted.text(),
              painted.details(),
              pending.revision(),
              pending.prompt(),
              pending.done()));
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
    painting = null;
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
    var next = new SaveWrite(text, null, revision, prompt, new CompletableFuture<>());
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
      KitDetails details,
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
    var writes = language == null ? null : language.savedDocumentWrites();
    synchronized (document) {
      document.setText(text);
      // The record keeps the site watcher from reporting a write Studio reports itself.
      try (var recording = writes == null ? null : writes.beginWrite(file)) {
        var blocked =
            approved == null
                ? document.trySaveRemakingFolder()
                : document.tryOverwriteRemakingFolder(approved);
        if (recording != null && blocked.isEmpty()) recording.saved(text);
        return blocked;
      }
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
    outside = null;
    if (revision == pending.revision()) changed = false;
    if (language != null) language.publishDocumentSave(file, pending.text());
    updateStatus();
    if (pending.details() != null) {
      details = pending.details();
      if (!released) {
        followLetters();
        followPreview();
      }
    }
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
      finishConflict(
          pending,
          "Reopen "
              + shownPath
              + (extensionKit ? " once its extension is on." : " to read it from disk."));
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
    if (readOnly != null || released || held != null) return;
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
    changed = true;
    revision++;
    updateStatus();
    followLetters();
    sayCursor();
    grid.repaint();
    followPreview();
    onChange.run();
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
              boolean added = letters.standing(id) == KitLetters.Standing.ON_SAVE;
              said.append(added ? ", new letter " : ", letter ").append(letter);
              if (added) said.append(" on save");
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
    boolean warn = outside != null && held == null && !saving();
    status.setText(warn ? outside : standing());
    status.setVisible(!status.getText().isEmpty());
    StudioTheme.fg(status, warn ? "danger-text" : "text-secondary");
    save.setEnabled(!released && held == null && changed && !saving());
  }

  /// A file just opened has nothing to report; Saved only follows a save.
  private String standing() {
    if (readOnly != null) return "Read-only";
    if (held != null) return held;
    if (saving()) return "Saving…";
    return changed ? "Not saved" : savedHere ? "Saved" : "";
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
        int index = digit == 0 ? fills.size() : digit - 1;
        // A key past the last fill does nothing, so a digit never paints an unexpected fill.
        if (digit == 0 || index < fills.size())
          bind(
              KeyStroke.getKeyStroke(KeyEvent.VK_0 + digit, 0),
              "fill" + digit,
              () -> choose(index));
      }
      var mouse =
          new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
              requestFocusInWindow();
              paintAt(event);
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
              repaint();
              preview.repaint();
            }
          });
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
