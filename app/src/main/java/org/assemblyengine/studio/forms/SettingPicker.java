package org.assemblyengine.studio.forms;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

final class SettingPicker extends StudioPanel {
  final JTextField search = new JTextField(18);
  private final DefaultListModel<Member> model = new DefaultListModel<>();
  private final JList<Member> list =
      new JList<>(model) {
        @Override
        public boolean getScrollableTracksViewportWidth() {
          return true;
        }
      };
  private final JScrollPane scroll = new JScrollPane(list);
  private final PickerRow row = new PickerRow();
  private final Prose outcomeLine = Prose.small("", "text-secondary");
  private @Nullable SettingChoice shown;
  private final Function<Member, SettingChoice> outcomeOf;
  private int measuredWidth;

  record State(String query, @Nullable String selectedMember) {}

  State state() {
    var selected = list.getSelectedValue();
    return new State(search.getText(), selected == null ? null : selected.name());
  }

  SettingPicker(
      List<Member> unset,
      MemberPresentation.Provider presentation,
      Function<Member, SettingChoice> outcome,
      Consumer<SettingChoice> choose,
      Runnable close) {
    this(unset, presentation, outcome, null, choose, close);
  }

  SettingPicker(
      List<Member> unset,
      MemberPresentation.Provider presentation,
      Function<Member, SettingChoice> outcome,
      @Nullable State state,
      Consumer<SettingChoice> choose,
      Runnable close) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setOpaque(false);
    outcomeOf = outcome;
    search.setName("settingSearch");
    search.getAccessibleContext().setAccessibleName("Find a setting");
    search.putClientProperty("JTextField.placeholderText", "Find a setting");
    var dismiss = Buttons.quiet(Icons.get("close"), "Close settings list", Buttons.Height.COMPACT);
    dismiss.setName("closeSettingPicker");
    dismiss.setFocusable(true);
    dismiss.addActionListener(e -> close.run());
    add(Ui.row(StudioTheme.px("space-4"), search, dismiss), BorderLayout.NORTH);
    list.setName("unsetSettings");
    list.getAccessibleContext().setAccessibleName("Settings to add");
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setCellRenderer((items, member, index, selected, focus) -> {
      var p = presentation.member(member);
      return row.show(
          p.label(), description(member, p), outcome.apply(member), selected, focus, measuredWidth);
    });
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setBorder(BorderFactory.createEmptyBorder());
    measure();
    var noMatch = Ui.small("No settings match.", "text-secondary");
    noMatch.setVisible(false);
    add(scroll, BorderLayout.CENTER);
    outcomeLine.setName("settingOutcome");
    outcomeLine.setFocusable(false);
    var foot = new OutcomeFoot(outcomeLine, noMatch);
    add(foot, BorderLayout.SOUTH);
    list.addListSelectionListener(e -> showOutcome());
    Runnable filter =
        () -> {
          var q = search.getText().strip().toLowerCase(Locale.ROOT);
          model.clear();
          for (var m : unset) {
            var p = presentation.member(m);
            var searchable = p.label() + " " + description(m, p) + " " + outcome.apply(m).label();
            if (searchable.toLowerCase(Locale.ROOT).contains(q)) model.addElement(m);
          }
          if (!model.isEmpty()) list.setSelectedIndex(0);
          list.setVisibleRowCount(Math.min(3, model.size()));
          scroll.setVisible(!model.isEmpty());
          noMatch.setVisible(model.isEmpty());
        };
    if (state != null) search.setText(state.query());
    filter.run();
    if (state != null && state.selectedMember() != null) select(state.selectedMember());
    search
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent e) {
                filter.run();
              }

              public void removeUpdate(DocumentEvent e) {
                filter.run();
              }

              public void changedUpdate(DocumentEvent e) {
                filter.run();
              }
            });
    Runnable accept = () -> acceptSelected(choose, false);
    for (var component : List.<JComponent>of(search, list)) {
      bind(component, "ENTER", accept);
      bind(component, "ESCAPE", close);
    }
    bind(search, "DOWN", () -> move(1));
    bind(search, "UP", () -> move(-1));
    bind(dismiss, "ESCAPE", close);
    list.addMouseListener(clickToChoose(() -> acceptSelected(choose, true)));
  }

  private MouseAdapter clickToChoose(Runnable accept) {
    return new MouseAdapter() {
      @Override
      public void mouseClicked(MouseEvent e) {
        int i = list.locationToIndex(e.getPoint());
        if (SwingUtilities.isLeftMouseButton(e)
            && i >= 0
            && list.getCellBounds(i, i).contains(e.getPoint())) {
          list.setSelectedIndex(i);
          accept.run();
        }
      }
    };
  }

  /// `clicked` words the confirmation for how the person chose: they press the same way again.
  private void acceptSelected(Consumer<SettingChoice> choose, boolean clicked) {
    var member = list.getSelectedValue();
    if (member == null) return;
    var now = outcomeOf.apply(member);
    // The line below the list is what the person read. Refuse a choice whose kind of outcome
    // changed since, so Enter never does something other than what was announced.
    if (shown == null || shown.getClass() != now.getClass()) {
      outcomeLine.setText(
          "This setting changed while the list was open. "
              + now.description()
              + (clicked ? " Click it again to choose it." : " Press Enter again to choose it."));
      shown = now;
      return;
    }
    choose.accept(now);
  }

  /// Announces, in reserved space, what the selected row will do.
  private void showOutcome() {
    var member = list.getSelectedValue();
    shown = member == null ? null : outcomeOf.apply(member);
    outcomeLine.setText(shown == null ? "" : shown.description());
  }

  private void select(String member) {
    for (int i = 0; i < model.size(); i++) {
      if (!model.get(i).name().equals(member)) continue;
      list.setSelectedIndex(i);
      list.ensureIndexIsVisible(i);
      return;
    }
  }

  private int listWidth() {
    int width = getWidth();
    if (width == 0) width = StudioTheme.px("editor-soft-wrap-width");
    int gutter =
        model.size() > list.getVisibleRowCount()
            ? scroll.getVerticalScrollBar().getPreferredSize().width
            : 0;
    return Math.max(1, width - gutter);
  }

  @Override
  public void doLayout() {
    measure();
    super.doLayout();
  }

  private void measure() {
    int width = listWidth();
    if (width == measuredWidth) return;
    measuredWidth = width;
    list.setFixedCellWidth(width);
  }

  /// Holds the selected row's sentence at two lines high, so a longer sentence never moves the list
  /// or the controls below it.
  private static final class OutcomeFoot extends StudioPanel {
    private final Prose line;

    OutcomeFoot(Prose line, Component noMatch) {
      super(new BorderLayout(0, StudioTheme.px("space-4")));
      this.line = line;
      setOpaque(false);
      add(line, BorderLayout.CENTER);
      add(noMatch, BorderLayout.NORTH);
    }

    @Override
    public Dimension getPreferredSize() {
      var size = super.getPreferredSize();
      int reserved = 2 * line.getFontMetrics(line.getFont()).getHeight();
      return new Dimension(size.width, Math.max(size.height, reserved));
    }
  }

  private static final class PickerRow extends StudioPanel {
    private final JLabel title = Ui.label("", "text-primary");
    private final JLabel edit = Ui.small("", "accent-text");
    private final Prose detail = Prose.small("", "text-secondary");
    private boolean selected;
    private boolean focused;

    PickerRow() {
      super(new BorderLayout());
      setOpaque(false);
      int vertical = StudioTheme.px("space-4");
      setBorder(Ui.pad(vertical, StudioTheme.px("space-8"), vertical, StudioTheme.px("space-2")));
      detail.setFocusable(false);
      detail.setName("settingDescription");
      var heading = new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0));
      heading.setOpaque(false);
      edit.setName("settingOutcomeTag");
      // Only the tag keeps clear of the scroll bar. The description needs the full width to fit.
      edit.setBorder(Ui.pad(0, 0, 0, StudioTheme.px("space-6")));
      heading.add(title, BorderLayout.CENTER);
      heading.add(edit, BorderLayout.EAST);
      add(heading, BorderLayout.NORTH);
      add(detail, BorderLayout.CENTER);
    }

    Component show(
        String label,
        String text,
        SettingChoice outcome,
        boolean selected,
        boolean focused,
        int width) {
      this.selected = selected;
      this.focused = focused;
      title.setText(Html.literal(label));
      edit.setText(outcome.label());
      detail.setText(text);
      setToolTipText(outcome.description());
      var insets = getInsets();
      detail.setWidthHint(Math.max(1, width - insets.left - insets.right));
      getAccessibleContext().setAccessibleName(label + ", " + outcome.label() + ": " + text);
      getAccessibleContext().setAccessibleDescription(outcome.description());
      return this;
    }

    @Override
    protected void paintComponent(Graphics g) {
      if (selected) ListRows.paintSelection(g, getWidth(), getHeight(), focused);
    }
  }

  private static String description(Member member, MemberPresentation p) {
    var help = p.help(member.type());
    if (!help.isEmpty()) return help;
    return switch (member.type()) {
      case NUMBER -> "A number or fraction.";
      case INTEGER -> "A whole number.";
      case BOX -> "A box in the view.";
      case POSITIONS -> "A list of points in the view.";
      case ELEMENT -> "An element in the design.";
      case ELEMENTS -> "A list of elements.";
      case RECORDS -> "A list of rows.";
      case INTEGERS -> "A list of whole numbers.";
      case PROPERTIES -> "Block state properties, such as facing=north.";
      case UNSUPPORTED -> "A kind of setting this version of Studio cannot edit.";
      case SLOT -> "A slot name.";
      case RESOURCE_ID -> "A resource identifier.";
      case DATA_FILE -> "A data file.";
      case CHOICE -> "Choose from " + member.words().size() + " options.";
    };
  }

  private void move(int delta) {
    if (model.isEmpty()) return;
    int index = Math.clamp(list.getSelectedIndex() + delta, 0, model.size() - 1);
    list.setSelectedIndex(index);
    list.ensureIndexIsVisible(index);
  }

  private static void bind(JComponent c, String key, Runnable run) {
    c.getInputMap().put(KeyStroke.getKeyStroke(key), key);
    c.getActionMap()
        .put(
            key,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                run.run();
              }
            });
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(StudioTheme.px("dialog-width-compact"), getPreferredSize().height);
  }
}
