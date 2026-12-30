package org.assemblyengine.studio.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.LayoutManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// The one form grid: a label above its field, a hint line under it when there is one, and the same
/// two gaps everywhere.
///
/// - The label to field gap is `space-4`, measured from the label to the field's outline.
/// - The gap between rows is `space-12`, measured from the outline of one field to the next label.
/// - A label, a hint and the outline of its field start at the same left edge.
/// - A row is one field across the form, or two fields side by side in equal columns with the row
///   gap between them.
///
/// Fields are the controls of Studio's look and feel; the layout reads each one's focus ring and
/// places it so its outline, not its bounds, lines up (see [Focus]).
public final class FormLayout {
  private FormLayout() {}

  /// The gap between a label and its field, in pixels.
  public static int labelGap() {
    return StudioTheme.px("space-4");
  }

  /// The gap between rows, and between the two columns of a row, in pixels. It is also the gap a
  /// layout leaves between a form and what is above or below it.
  public static int rowGap() {
    return StudioTheme.px("space-12");
  }

  /// An empty form.
  public static Form form() {
    return new Form();
  }

  /// A field with controls beside it, such as a path field and its Choose button.
  ///
  /// The field takes the width the buttons leave. The buttons keep their own size and the same
  /// vertical alignment as the field.
  public static Inline inline(JComponent field, JComponent... beside) {
    return new Inline(field, beside);
  }

  /// A cell whose control can be swapped after the form is built, such as a text field that becomes
  /// a combo box once its choices are known.
  ///
  /// The slot is aligned like any field: its content fills it and its outline, not its bounds,
  /// lines up with the column.
  public static Slot slot(JComponent initial) {
    return new Slot(initial);
  }

  /// A panel of labelled fields.
  public static final class Form extends StudioPanel implements WidthAware, Focus.Bleeding {
    private final List<Row> rows = new ArrayList<>();
    private int widthHint;

    private Form() {
      setOpaque(false);
      setLayout(new Grid());
    }

    /// Adds a row of one labelled field across the form.
    ///
    /// @return the form, for chaining
    public Form field(String label, JComponent field) {
      return field(label, field, null);
    }

    /// Adds a row of one labelled field with a hint line under it.
    ///
    /// @param hint explanatory text, or null for none
    public Form field(String label, JComponent field, @Nullable String hint) {
      rows.add(new Row(List.of(cell(label, field, hint))));
      return this;
    }

    /// Adds a row of two labelled fields in equal columns.
    public Form pair(
        @Nullable String leftLabel,
        JComponent left,
        @Nullable String rightLabel,
        JComponent right) {
      rows.add(new Row(List.of(cell(leftLabel, left, null), cell(rightLabel, right, null))));
      return this;
    }

    /// Adds a row for something with no label, such as a checkbox, a note or a command block.
    public Form full(JComponent component) {
      rows.add(new Row(List.of(cell(null, component, null))));
      return this;
    }

    /// The gap between a label and its field, in pixels. See [FormLayout#labelGap].
    public static int labelGap() {
      return FormLayout.labelGap();
    }

    /// The gap between rows, and between the two columns of a row, in pixels. See
    /// [FormLayout#rowGap].
    public static int rowGap() {
      return FormLayout.rowGap();
    }

    @Override
    public int bleed() {
      return Focus.width();
    }

    @Override
    public void setWidthHint(int width) {
      widthHint = width;
    }

    /// The label of the row's cell, or null for a row with none. For tests.
    public @Nullable JLabel labelAt(int row, int column) {
      return rows.get(row).cells().get(column).label();
    }

    /// The field of the row's cell. For tests.
    public JComponent fieldAt(int row, int column) {
      return rows.get(row).cells().get(column).field();
    }

    /// The hint under the row's cell, or null. For tests.
    public @Nullable Prose hintAt(int row, int column) {
      return rows.get(row).cells().get(column).hint();
    }

    private Cell cell(@Nullable String label, JComponent field, @Nullable String hint) {
      JLabel caption = null;
      if (label != null) {
        caption = Ui.small(label, "text-secondary");
        var target = field instanceof Inline inline ? inline.field() : field;
        if (target instanceof Slot slot) {
          slot.caption(caption);
          target = slot.content();
        }
        caption.setLabelFor(target);
        add(caption);
      }
      Prose note = null;
      JPanel hintBox = null;
      if (hint != null) {
        note = Prose.small(hint, "text-muted");
        hintBox = new StudioPanel(new BorderLayout());
        hintBox.setOpaque(false);
        hintBox.add(note);
        add(hintBox);
      }
      add(field);
      return new Cell(caption, field, note, hintBox);
    }

    private int innerWidth(Container parent) {
      int width = widthHint > 0 ? widthHint : Focus.available(this, 0);
      if (parent.getWidth() > 0) {
        width = parent.getWidth();
      }
      return width;
    }

    /// The layout of [Form]: rows stacked inside a content box that is the form's bounds inset by
    /// its bleed.
    private final class Grid implements LayoutManager {
      @Override
      public void addLayoutComponent(String name, Component component) {}

      @Override
      public void removeLayoutComponent(Component component) {}

      @Override
      public Dimension preferredLayoutSize(Container parent) {
        int bleed = bleed();
        int width = innerWidth(parent);
        int natural = 0;
        for (var row : rows) {
          int columns = row.cells().size();
          int sum = 0;
          for (var cell : row.cells()) {
            sum += cell.field().getPreferredSize().width - 2 * Focus.bleed(cell.field());
          }
          natural = Math.max(natural, sum + (columns - 1) * rowGap());
        }
        int content = width > 0 ? width - 2 * bleed : natural;
        return new Dimension(
            (width > 0 ? width : natural + 2 * bleed), measure(content) + 2 * bleed);
      }

      @Override
      public Dimension minimumLayoutSize(Container parent) {
        return new Dimension(0, preferredLayoutSize(parent).height);
      }

      @Override
      public void layoutContainer(Container parent) {
        int bleed = bleed();
        int content = Math.max(1, parent.getWidth() - 2 * bleed);
        int y = bleed;
        for (var row : rows) {
          if (!shown(row)) {
            // A hidden row takes no space and no gap, and its label and hint go with it.
            for (var cell : row.cells()) {
              follow(cell);
            }
            continue;
          }
          int columns = row.cells().size();
          int columnWidth = (content - (columns - 1) * rowGap()) / columns;
          int rowHeight = 0;
          for (int column = 0; column < columns; column++) {
            var cell = row.cells().get(column);
            follow(cell);
            if (cell.field().isVisible()) {
              int x = bleed + column * (columnWidth + rowGap());
              rowHeight = Math.max(rowHeight, place(cell, x, y, columnWidth));
            }
          }
          y += rowHeight + rowGap();
        }
      }

      /// Whether any field of the row is visible.
      private boolean shown(Row row) {
        for (var cell : row.cells()) {
          if (cell.field().isVisible()) {
            return true;
          }
        }
        return false;
      }

      /// Hides a cell's label and hint with its field.
      private void follow(Cell cell) {
        boolean visible = cell.field().isVisible();
        if (cell.label() != null) {
          cell.label().setVisible(visible);
        }
        // A cell has a hint box when it has a hint.
        if (cell.hintBox() != null) {
          cell.hintBox().setVisible(visible && Objects.requireNonNull(cell.hint()).isVisible());
        }
      }

      private int measure(int content) {
        int height = 0;
        boolean first = true;
        for (var row : rows) {
          if (!shown(row)) {
            continue;
          }
          int columns = row.cells().size();
          int columnWidth = (content - (columns - 1) * rowGap()) / columns;
          int rowHeight = 0;
          for (var cell : row.cells()) {
            if (cell.field().isVisible()) {
              rowHeight = Math.max(rowHeight, height(cell, columnWidth));
            }
          }
          height += rowHeight + (first ? 0 : rowGap());
          first = false;
        }
        return height;
      }

      /// The visible height of a cell: label, gap, the field's outline, and the hint with its gap.
      private int height(Cell cell, int columnWidth) {
        int bleed = Focus.bleed(cell.field());
        int total = cell.field().getPreferredSize().height - 2 * bleed;
        if (cell.label() != null) {
          total += cell.label().getPreferredSize().height + labelGap();
        }
        if (cell.hint() != null && cell.hint().isVisible()) {
          cell.hint().setWidthHint(columnWidth);
          total += labelGap() + cell.hint().getPreferredSize().height;
        }
        return total;
      }

      /// Places a cell with its visible box at (x, y) and returns its visible height.
      private int place(Cell cell, int x, int y, int columnWidth) {
        int bleed = Focus.bleed(cell.field());
        int top = y;
        if (cell.label() != null) {
          int labelHeight = cell.label().getPreferredSize().height;
          cell.label().setBounds(x, top, columnWidth, labelHeight);
          top += labelHeight + labelGap();
        }
        int visible = cell.field().getPreferredSize().height - 2 * bleed;
        cell.field()
            .setBounds(x - bleed, top - bleed, columnWidth + 2 * bleed, visible + 2 * bleed);
        top += visible;
        if (cell.hint() != null && cell.hint().isVisible()) {
          cell.hint().setWidthHint(columnWidth);
          int hintHeight = cell.hint().getPreferredSize().height;
          top += labelGap();
          Objects.requireNonNull(cell.hintBox()).setBounds(x, top, columnWidth, hintHeight);
          top += hintHeight;
        }
        return top - y;
      }
    }
  }

  /// A field with its companions beside it. See [FormLayout#inline].
  public static final class Inline extends StudioPanel implements Focus.Bleeding {
    private final JComponent field;
    private final List<JComponent> beside;

    private Inline(JComponent field, JComponent... beside) {
      this.field = field;
      this.beside = List.of(beside);
      setOpaque(false);
      setLayout(new Strip());
      add(field);
      for (var component : beside) {
        add(component);
      }
    }

    /// The main field, the one a label belongs to.
    public JComponent field() {
      return field;
    }

    @Override
    public int bleed() {
      int bleed = Focus.bleed(field);
      for (var component : beside) {
        bleed = Math.max(bleed, Focus.bleed(component));
      }
      return bleed;
    }

    /// The field fills the strip; the controls beside it keep their size, right aligned, and all
    /// share the field's vertical position.
    private final class Strip implements LayoutManager {
      @Override
      public void addLayoutComponent(String name, Component component) {}

      @Override
      public void removeLayoutComponent(Component component) {}

      @Override
      public Dimension preferredLayoutSize(Container parent) {
        int width = field.getPreferredSize().width;
        int height = field.getPreferredSize().height;
        for (var component : beside) {
          if (!component.isVisible()) {
            continue;
          }
          width += gap(field, component) + component.getPreferredSize().width;
          height = Math.max(height, component.getPreferredSize().height);
        }
        return new Dimension(width, height);
      }

      @Override
      public Dimension minimumLayoutSize(Container parent) {
        return new Dimension(0, preferredLayoutSize(parent).height);
      }

      @Override
      public void layoutContainer(Container parent) {
        int right = parent.getWidth();
        int height = parent.getHeight();
        Component previous = null;
        for (int index = beside.size() - 1; index >= 0; index--) {
          var component = beside.get(index);
          if (!component.isVisible()) {
            continue;
          }
          int width = component.getPreferredSize().width;
          if (previous != null) {
            right -= gap(component, previous);
          }
          int pad = Focus.bleed(component);
          int visibleHeight = component.getPreferredSize().height - 2 * pad;
          int top = (height - visibleHeight) / 2 - pad;
          component.setBounds(right - width, top, width, visibleHeight + 2 * pad);
          right -= width;
          previous = component;
        }
        if (previous != null) {
          right -= gap(field, previous);
        }
        int pad = Focus.bleed(field);
        int visibleHeight = field.getPreferredSize().height - 2 * pad;
        field.setBounds(
            0, (height - visibleHeight) / 2 - pad, Math.max(1, right), visibleHeight + 2 * pad);
      }

      /// The bounds gap that leaves the controls' outlines `space-8` apart.
      private int gap(Component left, Component right) {
        return Math.max(0, StudioTheme.px("space-8") - Focus.bleed(left) - Focus.bleed(right));
      }
    }
  }

  /// A swappable control. See [FormLayout#slot].
  public static final class Slot extends StudioPanel implements Focus.Bleeding {
    private JComponent content;
    private @Nullable JLabel caption;

    private Slot(JComponent initial) {
      setOpaque(false);
      setLayout(new Fill());
      content = initial;
      add(initial);
    }

    /// The control in the slot.
    public JComponent content() {
      return content;
    }

    /// Replaces the control. The label of the cell follows it, and the dialog fits again.
    public void set(JComponent replacement) {
      if (replacement == content) {
        return;
      }
      remove(content);
      content = replacement;
      add(replacement);
      if (caption != null) {
        caption.setLabelFor(replacement);
      }
      revalidate();
      repaint();
      DialogScaffold.refit(this);
    }

    private void caption(JLabel label) {
      caption = label;
    }

    @Override
    public int bleed() {
      return Focus.bleed(content);
    }

    private final class Fill implements LayoutManager {
      @Override
      public void addLayoutComponent(String name, Component component) {}

      @Override
      public void removeLayoutComponent(Component component) {}

      @Override
      public Dimension preferredLayoutSize(Container parent) {
        return content.getPreferredSize();
      }

      @Override
      public Dimension minimumLayoutSize(Container parent) {
        return new Dimension(0, content.getPreferredSize().height);
      }

      @Override
      public void layoutContainer(Container parent) {
        content.setBounds(0, 0, parent.getWidth(), parent.getHeight());
      }
    }
  }

  // cell() makes the hint and its box together.
  private record Cell(
      @Nullable JLabel label, JComponent field, @Nullable Prose hint, @Nullable JPanel hintBox) {}

  private record Row(List<Cell> cells) {}
}
