package org.assemblyengine.studio.review;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeCellRenderer;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import org.assemblyengine.studio.review.DesignChanges.CellChange;
import org.assemblyengine.studio.review.DesignChanges.CellState;
import org.assemblyengine.studio.review.DesignChanges.ElementChange;
import org.assemblyengine.studio.review.DesignChanges.Kind;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.AccessibleRowTree;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The design changes of a review as a tree: a row for each element that changed, with how many
/// cells it gained, lost and changed, and under it the cells that differ, with what each held
/// before and holds now.
///
/// Up and down move between rows, right and left open and close an element, and Enter on a row
/// activates it, as a double click does. Selecting a row tells [#onSelect] listeners, so the 3D
/// view can show it; activating it tells [#onActivate] listeners, so the editor can open its
/// source. The review pane decides what either does and registers the commands for it; the keys
/// here are the tree's own navigation.
///
/// Every method runs on the event dispatch thread.
public final class ChangeTree extends StudioPanel {
  /// A row the user picked: an element, or cells of one.
  public sealed interface Target {
    /// The element the row belongs to.
    String element();

    /// A row for an element.
    record OfElement(String element) implements Target {}

    /// A row for cells of an element that changed in the same way.
    record OfCells(String element, CellChange cells) implements Target {}
  }

  private static final String TREE = "tree";
  private static final String MESSAGE = "message";
  private static final String ACTIVATE = "activateChange";
  private static final float TEXT_SIZE = 13f;
  private static final float MONO_SIZE = 12f;
  private static final float NOTE_SIZE = 12f;

  private final DefaultMutableTreeNode root = new DefaultMutableTreeNode();
  private final DefaultTreeModel model = new DefaultTreeModel(root);
  private final JTree tree = new AccessibleRowTree(model);
  // Wraps: the counts outrun the pane at its narrowest.
  private final Prose summary = Prose.small("", "text-secondary");
  // The padding is on a holder: a text area's own border goes back to its look's when the theme
  // changes.
  private final JPanel summaryRow = new StudioPanel(new BorderLayout());
  private final JTextArea message = new JTextArea();
  private final JPanel body = new StudioPanel(new CardLayout());
  private final List<Consumer<Target>> selectListeners = new ArrayList<>();
  private final List<Consumer<Target>> activateListeners = new ArrayList<>();

  public ChangeTree() {
    super(new BorderLayout());
    StudioTheme.bg(this, "surface-panel");
    int edge = StudioTheme.px("space-12");
    summaryRow.setOpaque(false);
    summaryRow.setBorder(Ui.pad(StudioTheme.px("space-8"), edge, StudioTheme.px("space-8"), edge));
    summaryRow.add(summary);
    summary.setName("changeTreeSummary");

    tree.setName("changeTree");
    tree.getAccessibleContext().setAccessibleName("Changes since the checkpoint");
    tree.setRootVisible(false);
    tree.setShowsRootHandles(true);
    tree.setCellRenderer(new Renderer());
    tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
    tree.setRowHeight(StudioTheme.px("row-height"));
    tree.addTreeSelectionListener(event -> {
      var target = selected();
      if (target.isPresent()) for (var l : List.copyOf(selectListeners)) l.accept(target.get());
    });
    // A tree with no selection ignores the arrow keys, so the first row is taken on arrival.
    tree.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            if (tree.isSelectionEmpty() && tree.getRowCount() > 0) tree.setSelectionRow(0);
          }
        });
    tree.getInputMap(JComponent.WHEN_FOCUSED)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), ACTIVATE);
    tree.getActionMap()
        .put(
            ACTIVATE,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                activate();
              }
            });
    tree.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)) {
              var path = tree.getPathForLocation(event.getX(), event.getY());
              if (path != null) {
                tree.setSelectionPath(path);
                activate();
              }
            }
          }
        });
    // A double click also toggles a row by default, which would shut the element it just opened.
    tree.setToggleClickCount(0);

    var scroll = new JScrollPane(tree);
    scroll.setBorder(Ui.line(1, 0, 0, 0));
    StudioTheme.bg(scroll.getViewport(), "surface-panel");
    message.setName("changeTreeMessage");
    message.setBorder(Ui.pad(edge, edge, edge, edge));
    message.setEditable(false);
    message.setFocusable(false);
    message.setLineWrap(true);
    message.setWrapStyleWord(true);
    message.setOpaque(false);
    message.setFont(StudioTheme.ui(Font.PLAIN, TEXT_SIZE));
    StudioTheme.fg(message, "text-secondary");
    var messagePanel = new StudioPanel(new BorderLayout());
    StudioTheme.bg(messagePanel, "surface-panel");
    messagePanel.add(message, BorderLayout.NORTH);
    body.add(scroll, TREE);
    body.add(messagePanel, MESSAGE);
    add(summaryRow, BorderLayout.NORTH);
    add(body, BorderLayout.CENTER);
    setPreferredSize(new Dimension(360, 480));
    setChanges(null);
  }

  /// Calls the listener whenever the selected row becomes an element or cells.
  public void onSelect(Consumer<Target> listener) {
    selectListeners.add(listener);
  }

  /// Calls the listener when the user presses Enter on a row or double clicks it.
  public void onActivate(Consumer<Target> listener) {
    activateListeners.add(listener);
  }

  /// The selected row, or empty when none is.
  public Optional<Target> selected() {
    var path = tree.getSelectionPath();
    if (path == null) return Optional.empty();
    return Optional.of(targetOf((DefaultMutableTreeNode) path.getLastPathComponent()));
  }

  /// Selects the row of an element and scrolls to it, as when a click in the 3D view picks it. It
  /// tells [#onSelect] listeners like a click would. Nothing happens when the element has no row.
  public void select(String element) {
    for (int i = 0; i < root.getChildCount(); i++) {
      var node = (DefaultMutableTreeNode) root.getChildAt(i);
      if (((ElementChange) node.getUserObject()).name().equals(element)) {
        var path = new TreePath(node.getPath());
        tree.setSelectionPath(path);
        // Only the row's vertical place: scrolling to the whole of a long row would hide the left
        // edge, and with it the handles that open the element.
        var bounds = tree.getPathBounds(path);
        if (bounds != null) tree.scrollRectToVisible(new Rectangle(0, bounds.y, 1, bounds.height));
        return;
      }
    }
  }

  /// Selects the row of cells of an element, opening the element, as when a click in the 3D view
  /// picks those cells. It tells [#onSelect] listeners like a click would. When the element has no
  /// row for these cells, nothing happens.
  public void select(String element, CellChange cells) {
    for (int i = 0; i < root.getChildCount(); i++) {
      var node = (DefaultMutableTreeNode) root.getChildAt(i);
      if (!((ElementChange) node.getUserObject()).name().equals(element)) continue;
      for (int j = 0; j < node.getChildCount(); j++) {
        var child = (DefaultMutableTreeNode) node.getChildAt(j);
        if (!((CellsRow) child.getUserObject()).cells().equals(cells)) continue;
        var path = new TreePath(child.getPath());
        tree.expandPath(new TreePath(node.getPath()));
        tree.setSelectionPath(path);
        var bounds = tree.getPathBounds(path);
        if (bounds != null) tree.scrollRectToVisible(new Rectangle(0, bounds.y, 1, bounds.height));
        return;
      }
    }
  }

  /// Opens the row of an element to show its cells. Nothing happens when it has no row.
  public void expand(String element) {
    for (int i = 0; i < root.getChildCount(); i++) {
      var node = (DefaultMutableTreeNode) root.getChildAt(i);
      if (((ElementChange) node.getUserObject()).name().equals(element))
        tree.expandPath(new TreePath(node.getPath()));
    }
  }

  /// Shows a comparison, or what stops one when `changes` is null or says nothing was compared.
  /// Rows that were open stay open for an element that is still listed.
  public void setChanges(@Nullable DesignChanges changes) {
    var open = new ArrayList<String>();
    for (int i = 0; i < root.getChildCount(); i++) {
      var node = (DefaultMutableTreeNode) root.getChildAt(i);
      if (tree.isExpanded(new TreePath(node.getPath())))
        open.add(((ElementChange) node.getUserObject()).name());
    }
    var previous = selected();
    root.removeAllChildren();
    if (changes == null) {
      show("", "Waiting for the comparison.");
    } else if (changes.outcome() == DesignChanges.Outcome.NO_CHECKPOINT_CELLS) {
      show(
          "Not compared",
          "The checkpoint has no cells to compare." + " Review the file changes instead.");
    } else if (changes.outcome() == DesignChanges.Outcome.NO_COMMON_REGION) {
      show(
          "Not compared",
          "The design has moved outside the area saved in the checkpoint."
              + " Review the file changes instead.");
    } else if (changes.isEmpty()) {
      show(summaryText(changes), "No cell has changed since the checkpoint.");
    } else {
      for (var element : changes.elements()) {
        var node = new DefaultMutableTreeNode(element);
        for (var cells : element.cells())
          node.add(new DefaultMutableTreeNode(new CellsRow(element.name(), cells)));
        root.add(node);
      }
      setSummary(summaryText(changes));
      ((CardLayout) body.getLayout()).show(body, TREE);
    }
    model.reload();
    for (int i = 0; i < root.getChildCount(); i++) {
      var node = (DefaultMutableTreeNode) root.getChildAt(i);
      if (open.contains(((ElementChange) node.getUserObject()).name()))
        tree.expandPath(new TreePath(node.getPath()));
    }
    previous.ifPresent(target -> select(target.element()));
  }

  /// Shows words in place of the list, such as why there is nothing to compare.
  public void showMessage(String summaryText, String text) {
    root.removeAllChildren();
    show(summaryText, text);
    model.reload();
  }

  private void setSummary(String text) {
    summary.setText(text);
    // An empty line keeps no band of space above the list, as an empty label did not.
    summaryRow.setVisible(!text.isEmpty());
  }

  private void show(String summaryText, String text) {
    setSummary(summaryText);
    message.setText(text);
    ((CardLayout) body.getLayout()).show(body, MESSAGE);
  }

  private void activate() {
    var target = selected();
    if (target.isPresent()) for (var l : List.copyOf(activateListeners)) l.accept(target.get());
  }

  /// A cells row of the tree: the cells and the element they belong to.
  private record CellsRow(String element, CellChange cells) {}

  private static Target targetOf(DefaultMutableTreeNode node) {
    var item = node.getUserObject();
    if (item instanceof ElementChange element) return new Target.OfElement(element.name());
    var row = (CellsRow) item;
    return new Target.OfCells(row.element(), row.cells());
  }

  /// The line above the tree: how many elements changed, and in what way.
  static String summaryText(DesignChanges changes) {
    int total = changes.elements().size();
    if (total == 0)
      return changes.unchangedElements() == 0
          ? "No elements with changed cells"
          : plural(changes.unchangedElements(), "element", "elements") + " with unchanged cells";
    var parts = new ArrayList<String>();
    for (var kind : Kind.values()) {
      long count = changes.count(kind);
      if (count > 0) parts.add(count + " " + word(kind).toLowerCase(Locale.ROOT));
    }
    if (changes.unchangedElements() > 0) parts.add(changes.unchangedElements() + " unchanged");
    return plural(total, "element", "elements") + " changed: " + String.join(", ", parts);
  }

  /// The counts of an element row: `36 cells added, 2 removed, 64 changed`, leaving out a zero.
  static String countsText(ElementChange element) {
    if (element.kind() == Kind.CHANGED
        && element.cellsAdded() == 0
        && element.cellsRemoved() == 0
        && element.cellsChanged() == 0) return "Not solved since the change";
    var parts = new ArrayList<String>();
    var counts = new long[] {element.cellsAdded(), element.cellsRemoved(), element.cellsChanged()};
    var words = new String[] {"added", "removed", "changed"};
    for (int i = 0; i < counts.length; i++) {
      if (counts[i] == 0) continue;
      parts.add(
          parts.isEmpty()
              ? plural(counts[i], "cell", "cells") + " " + words[i]
              : counts[i] + " " + words[i]);
    }
    return String.join(", ", parts);
  }

  /// Where cells lie, as `x 112 to 115, y 64, z -40 to -38`.
  static String placeText(CellChange cells) {
    var x =
        cells.length() == 1
            ? "x " + cells.x()
            : "x " + cells.x() + " to " + (cells.x() + cells.length() - 1);
    var z =
        cells.depth() == 1
            ? "z " + cells.z()
            : "z " + cells.z() + " to " + (cells.z() + cells.depth() - 1);
    return x + ", y " + cells.y() + ", " + z;
  }

  /// What cells held: the block with its properties in brackets, the word held when the element is
  /// held out of the plan, and the contenders of a conflict.
  static String stateText(CellState state) {
    if (state.role() == Role.CONFLICT)
      return "conflict between " + String.join(", ", state.contenders());
    var text = new StringBuilder(state.block());
    if (!state.properties().isEmpty()) {
      var names = new ArrayList<>(state.properties().keySet());
      Collections.sort(names);
      var pairs = new ArrayList<String>();
      for (var name : names) pairs.add(name + "=" + state.properties().get(name));
      text.append('[').append(String.join(",", pairs)).append(']');
    }
    if (state.role() == Role.CLEAR) text.append(" (clear)");
    if (state.held()) text.append(" (held)");
    return text.toString();
  }

  /// What a cells row says after its place: the state added or removed, or both of a change.
  static String changeText(CellChange cells) {
    var before = cells.before().map(ChangeTree::stateText).orElse("");
    var after = cells.after().map(ChangeTree::stateText).orElse("");
    return switch (cells.kind()) {
      case ADDED -> after;
      case REMOVED -> before;
      case CHANGED -> before + " to " + after;
    };
  }

  private static String word(Kind kind) {
    return switch (kind) {
      case ADDED -> "Added";
      case REMOVED -> "Removed";
      case CHANGED -> "Changed";
    };
  }

  private static String plural(long count, String one, String many) {
    return count + " " + (count == 1 ? one : many);
  }

  /// The ground and text tokens of a kind's word. The two diff grounds are the text diff's, so a
  /// kind has the same color in both views.
  private static String[] tokens(Kind kind) {
    return switch (kind) {
      case ADDED -> new String[] {"diff-added-bg", "success-text"};
      case REMOVED -> new String[] {"diff-removed-bg", "danger-text"};
      case CHANGED -> new String[] {"warning-bg", "warning-text"};
    };
  }

  /// Paints a row: the kind as a word on a tinted ground, then the element or place, then a note.
  /// The kind is always a word, never color alone.
  ///
  /// One component paints the whole row, so the tree needs no layout inside it.
  private static final class Renderer extends JComponent implements TreeCellRenderer {
    private static final int BADGE_PAD = 6;
    private static final int GAP = 8;

    private Kind kind = Kind.CHANGED;
    private String word = "";
    private String text = "";
    private String note = "";

    @Override
    public Component getTreeCellRendererComponent(
        JTree tree,
        Object value,
        boolean selected,
        boolean expanded,
        boolean leaf,
        int row,
        boolean hasFocus) {
      var item = ((DefaultMutableTreeNode) value).getUserObject();
      if (item instanceof ElementChange element) {
        kind = element.kind();
        word = word(kind);
        text = element.name();
        note = countsText(element);
      } else if (item instanceof CellsRow cellsRow) {
        kind = cellsRow.cells().kind();
        word = word(kind);
        text = placeText(cellsRow.cells());
        note = changeText(cellsRow.cells());
      } else {
        // The root has no row, but the tree measures it.
        word = "";
        text = "";
        note = "";
      }
      return this;
    }

    private static Font wordFont() {
      return StudioTheme.ui(Font.BOLD, NOTE_SIZE);
    }

    private static Font textFont() {
      return StudioTheme.mono(MONO_SIZE);
    }

    private static Font noteFont() {
      return StudioTheme.ui(Font.PLAIN, NOTE_SIZE);
    }

    @Override
    public Dimension getPreferredSize() {
      int width = 0;
      if (!word.isEmpty()) width += getFontMetrics(wordFont()).stringWidth(word) + 2 * BADGE_PAD;
      if (!text.isEmpty()) width += GAP + getFontMetrics(textFont()).stringWidth(text);
      if (!note.isEmpty()) width += GAP + getFontMetrics(noteFont()).stringWidth(note);
      return new Dimension(width + GAP, StudioTheme.px("row-height"));
    }

    @Override
    protected void paintComponent(Graphics g) {
      if (word.isEmpty()) return;
      var g2 = (Graphics2D) g.create();
      g2.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      var tokens = tokens(kind);
      g2.setFont(wordFont());
      var metrics = g2.getFontMetrics();
      int badge = metrics.stringWidth(word) + 2 * BADGE_PAD;
      int badgeHeight = metrics.getHeight() + 2;
      int top = (getHeight() - badgeHeight) / 2;
      int arc = StudioTheme.px("radius-sm");
      g2.setColor(StudioTheme.color(tokens[0]));
      g2.fillRoundRect(0, top, badge, badgeHeight, arc, arc);
      int x = 0;
      g2.setColor(StudioTheme.color(tokens[1]));
      g2.drawString(word, BADGE_PAD, top + 1 + metrics.getAscent());
      x += badge + GAP;
      x = draw(g2, text, textFont(), "text-primary", x);
      draw(g2, note, noteFont(), "text-secondary", x);
      g2.dispose();
    }

    private int draw(Graphics2D g2, String string, Font font, String token, int x) {
      if (string.isEmpty()) return x;
      g2.setFont(font);
      g2.setColor(StudioTheme.color(token));
      var metrics = g2.getFontMetrics();
      g2.drawString(string, x, (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
      return x + metrics.stringWidth(string) + GAP;
    }
  }

  /// The text of each row that is showing, in the order of the tree, for tests that read what is
  /// listed.
  List<String> rowTexts() {
    var rows = new ArrayList<String>();
    for (int i = 0; i < tree.getRowCount(); i++) {
      var node = (DefaultMutableTreeNode) tree.getPathForRow(i).getLastPathComponent();
      if (node.getUserObject() instanceof ElementChange change) {
        rows.add(word(change.kind()) + " " + change.name() + " " + countsText(change));
      } else {
        var cells = ((CellsRow) node.getUserObject()).cells();
        rows.add("  " + word(cells.kind()) + " " + placeText(cells) + " " + changeText(cells));
      }
    }
    return rows;
  }

  /// The tree, for tests that drive its keys.
  JTree tree() {
    return tree;
  }
}
