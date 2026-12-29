package org.assemblyengine.studio.review;

import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.accessibility.AccessibleRole;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.shapes.AddressChanges.Change;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The changes of a review, one row for each, said by element and address ("Area 1 moved 1 block
/// east (min 4 → 5, max 10 → 11)"). A row wraps rather than cuts its sentence, shows the element it
/// is in under it, and selects its address when it is clicked or reached with the arrow keys.
///
/// Every method runs on the event thread.
public final class AddressList extends StudioPanel {
  // The width a row measures its wrapped sentence at before it has been laid out.
  private static final int FIRST_WIDTH = 320;

  private final List<Row> rows = new ArrayList<>();
  private Consumer<Change> onSelect = change -> {};
  private int selected = -1;

  public AddressList() {
    setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
    setOpaque(false);
    setName("reviewAddresses");
    getAccessibleContext().setAccessibleName("Changes by address");
  }

  /// Calls the listener with the change of the row the reviewer picks.
  public void onSelect(Consumer<Change> listener) {
    onSelect = listener;
  }

  /// Shows these changes, keeping the selected one when it is still among them.
  public void setChanges(List<Change> changes) {
    var keep = selected < 0 ? null : rows.get(selected).change;
    removeAll();
    rows.clear();
    selected = -1;
    for (var change : changes) {
      var row = new Row(change);
      rows.add(row);
      add(row);
      if (change.equals(keep)) selected = rows.size() - 1;
    }
    setVisible(!changes.isEmpty());
    revalidate();
    repaint();
  }

  /// The change selected, or null.
  public @Nullable Change selected() {
    return selected < 0 ? null : rows.get(selected).change;
  }

  public List<Change> changes() {
    return rows.stream().map(row -> row.change).toList();
  }

  /// Selects the row of this address without telling the listener.
  public void selectQuietly(Change change) {
    selected = -1;
    for (int i = 0; i < rows.size(); i++) if (rows.get(i).change.equals(change)) selected = i;
    repaint();
  }

  /// The row component of a change, for tests.
  public @Nullable JComponent row(Change change) {
    for (var row : rows) if (row.change.equals(change)) return row;
    return null;
  }

  private void pick(int index) {
    if (index < 0 || index >= rows.size()) return;
    selected = index;
    rows.get(index).requestFocusInWindow();
    repaint();
    onSelect.accept(rows.get(index).change);
  }

  /// A sentence and, under it, the element it is in. The row's height follows the width it is laid
  /// out at, so a narrow pane wraps the sentence and never cuts it or the line under it.
  private final class Row extends StudioPanel {
    final Change change;
    private final Prose sentence;
    private final JLabel place;
    // The height the list last asked this row for, to tell when the width it got needs more.
    private int asked = -1;

    Row(Change change) {
      super(null);
      this.change = change;
      setOpaque(false);
      setFocusable(true);
      int gap = StudioTheme.px("space-6");
      setBorder(Ui.pad(gap, StudioTheme.px("space-8"), gap, StudioTheme.px("space-8")));
      sentence = Prose.small(change.sentence(), "text-primary");
      sentence.setFocusable(false);
      place = Ui.small("in " + change.element(), "text-secondary");
      add(sentence);
      add(place);
      getAccessibleContext()
          .setAccessibleName(change.sentence() + ", in element " + change.element());
      setName("reviewAddress");
      var click =
          new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
              pick(rows.indexOf(Row.this));
            }
          };
      addMouseListener(click);
      sentence.addMouseListener(click);
      place.addMouseListener(click);
      addFocusListener(
          new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
              repaint();
            }

            @Override
            public void focusLost(FocusEvent event) {
              repaint();
            }
          });
      var keys = getInputMap(WHEN_FOCUSED);
      keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "next");
      keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "previous");
      keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "pick");
      keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), "pick");
      getActionMap().put("next", action(() -> move(1)));
      getActionMap().put("previous", action(() -> move(-1)));
      getActionMap().put("pick", action(() -> pick(rows.indexOf(this))));
    }

    private void move(int step) {
      int at = rows.indexOf(this) + step;
      if (at >= 0 && at < rows.size()) pick(at);
    }

    private javax.swing.Action action(Runnable run) {
      return new javax.swing.AbstractAction() {
        @Override
        public void actionPerformed(java.awt.event.ActionEvent event) {
          run.run();
        }
      };
    }

    private int widthNow() {
      if (getWidth() > 0) return getWidth();
      // Before the row has a width it takes the nearest container's, less the padding between.
      int padding = 0;
      for (Container up = getParent(); up != null; up = up.getParent()) {
        var insets = up.getInsets();
        padding += insets.left + insets.right;
        if (up.getWidth() > 0) return Math.max(1, up.getWidth() - padding);
      }
      return FIRST_WIDTH;
    }

    @Override
    public Dimension getPreferredSize() {
      var insets = getInsets();
      int width = widthNow();
      int inner = Math.max(1, width - insets.left - insets.right);
      // A sentence measures its height from the width it has, so it is given the row's.
      sentence.setSize(inner, 1);
      asked = height(sentence.getPreferredSize().height);
      return new Dimension(width, asked);
    }

    private int height(int sentenceHeight) {
      var insets = getInsets();
      return insets.top + sentenceHeight + place.getPreferredSize().height + insets.bottom;
    }

    @Override
    public Dimension getMinimumSize() {
      return getPreferredSize();
    }

    @Override
    public void doLayout() {
      var insets = getInsets();
      int inner = Math.max(1, getWidth() - insets.left - insets.right);
      sentence.setSize(inner, 1);
      int above = sentence.getPreferredSize().height;
      sentence.setBounds(insets.left, insets.top, inner, above);
      place.setBounds(insets.left, insets.top + above, inner, place.getPreferredSize().height);
      // The list asked for a height before the row had the width it was given. When the sentence
      // needs another line at that width, ask again rather than draw over the next heading.
      if (height(above) != asked) revalidate();
    }

    @Override
    public Dimension getMaximumSize() {
      return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    @Override
    public javax.accessibility.AccessibleContext getAccessibleContext() {
      if (accessibleContext == null)
        accessibleContext =
            new AccessibleJPanel() {
              @Override
              public AccessibleRole getAccessibleRole() {
                return AccessibleRole.LIST_ITEM;
              }
            };
      return accessibleContext;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      if (rows.indexOf(this) == selected)
        ListRows.paintSelection(graphics, getWidth(), getHeight(), isFocusOwner());
      else if (isFocusOwner()) {
        graphics.setColor(StudioTheme.color("focus-ring"));
        graphics.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
      }
      super.paintComponent(graphics);
    }
  }
}
