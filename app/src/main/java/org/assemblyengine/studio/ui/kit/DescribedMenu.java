package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.Component;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.ListCellRenderer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;

/// A choice menu whose popup describes the effect of each option.
public final class DescribedMenu<T> extends StudioPanel {
  public record Option<T>(T value, String label, String description) {
    @Override
    public String toString() {
      return label;
    }
  }

  private final JComboBox<Option<T>> combo;
  private final Prose description = Prose.small("", "text-muted");
  private final JLabel error = StudioTheme.fg(new JLabel(), "danger-text");
  private final JLabel status = StudioTheme.fg(new JLabel(), "text-secondary");
  private final PendingStrip strip = new PendingStrip();
  private Consumer<T> commit = value -> {};
  private boolean updating;
  private boolean pending;
  private String disabledReason;
  private String invalidMessage;
  private String sourceDescription;
  private Option<T> beforeMixed;
  private boolean searchable;
  private javax.swing.JPopupMenu activePopup;

  public DescribedMenu(String name, List<Option<T>> options, T value) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setOpaque(false);
    var model = new DefaultComboBoxModel<Option<T>>();
    options.forEach(model::addElement);
    combo =
        new JComboBox<>(model) {
          @Override
          public java.awt.Dimension getPreferredSize() {
            var size = super.getPreferredSize();
            size.height = Math.max(size.height, StudioTheme.px("control-height"));
            return size;
          }

          @Override
          public void setPopupVisible(boolean visible) {
            if (visible) {
              if (isShowing() && isEnabled() && !isPopupVisible()) openOptions();
            } else if (activePopup != null) activePopup.setVisible(false);
          }

          @Override
          public boolean isPopupVisible() {
            return activePopup != null && activePopup.isVisible();
          }
        };
    combo.getAccessibleContext().setAccessibleName(name);
    combo.setRenderer(new Renderer<>(Integer.MAX_VALUE));
    bind(combo, "DOWN", () -> combo.setPopupVisible(true));
    bind(combo, "SPACE", () -> combo.setPopupVisible(true));
    bind(combo, "ENTER", () -> combo.setPopupVisible(true));
    description.setFont(StudioTheme.font("ui-small"));
    description.setFocusable(false);
    combo.addActionListener(e -> {
      showDescription();
      if (!updating && combo.getSelectedItem() instanceof Option<?> option) {
        firePropertyChange("kit.edit", false, true);
        beforeMixed = null;
        @SuppressWarnings("unchecked")
        T next = (T) option.value();
        commit.accept(next);
      }
    });
    add(combo, BorderLayout.NORTH);
    error.setFont(StudioTheme.font("ui-small"));
    error.setIcon(
        org.assemblyengine.studio.ui.Icons.get("error", StudioTheme.px("icon-sm"), "danger-text"));
    error.setIconTextGap(StudioTheme.px("space-4"));
    error.setVisible(false);
    status.setFont(StudioTheme.font("ui-small"));
    status.setVisible(false);
    var notes = new StudioPanel();
    notes.setOpaque(false);
    notes.setLayout(new javax.swing.BoxLayout(notes, javax.swing.BoxLayout.Y_AXIS));
    notes.add(strip);
    notes.add(description);
    notes.add(error);
    notes.add(status);
    add(notes, BorderLayout.CENTER);
    setValue(value);
  }

  @Override
  public java.awt.Dimension getMaximumSize() {
    return new java.awt.Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  @Override
  public java.awt.Dimension getMinimumSize() {
    var minimum = super.getMinimumSize();
    minimum.height = getPreferredSize().height;
    return minimum;
  }

  public JComboBox<Option<T>> combo() {
    return combo;
  }

  public void onCommit(Consumer<T> listener) {
    commit = listener;
  }

  public void setSearchable(boolean searchable) {
    this.searchable = searchable;
  }

  public void setInherited(boolean inherited) {
    StudioTheme.fg(combo, inherited ? "text-secondary" : "text-primary");
  }

  public void setValue(T value) {
    updating = true;
    try {
      for (int i = 0; i < combo.getItemCount(); i++)
        if (java.util.Objects.equals(combo.getItemAt(i).value(), value)) {
          beforeMixed = null;
          combo.setSelectedIndex(i);
          showDescription();
          return;
        }
      throw new IllegalArgumentException("Unknown choice");
    } finally {
      updating = false;
    }
  }

  public void setDisabledReason(String reason) {
    disabledReason = reason;
    updateEnabled();
  }

  public void setPending(boolean pending) {
    this.pending = pending;
    strip.setRunning(pending);
    updateEnabled();
  }

  public void setMixed(boolean mixed) {
    updating = true;
    try {
      if (mixed) {
        if (combo.getSelectedIndex() >= 0) beforeMixed = combo.getItemAt(combo.getSelectedIndex());
        combo.setSelectedIndex(-1);
        description.setText("Mixed values. Choosing sets all.");
      } else if (beforeMixed != null) {
        combo.setSelectedItem(beforeMixed);
        beforeMixed = null;
        showDescription();
      }
    } finally {
      updating = false;
    }
  }

  public void setUnset() {
    setMixed(true);
    setDescription("Not set.");
    combo.getAccessibleContext().setAccessibleDescription("Not set.");
  }

  private void updateEnabled() {
    combo.setEnabled(disabledReason == null && !pending);
    combo.setToolTipText(disabledReason);
    status.setText(disabledReason != null ? disabledReason : pending ? "Saving…" : "");
    status.setVisible(disabledReason != null || pending);
    revalidate();
  }

  public void setInvalidMessage(String message) {
    invalidMessage = message;
    error.setText(message == null ? "" : org.assemblyengine.studio.ui.Html.literal(message));
    error.getAccessibleContext().setAccessibleName(message);
    error.setVisible(message != null && !message.isEmpty());
    revalidate();
    combo.putClientProperty("JComponent.outline", message == null ? null : "error");
    showDescription();
  }

  void setSourceDescription(String sourceDescription) {
    this.sourceDescription = sourceDescription;
    showDescription();
  }

  private void showDescription() {
    if (combo.getSelectedItem() instanceof Option<?> option) {
      setDescription(option.description());
      String spoken = option.description();
      if (sourceDescription != null) spoken += " " + sourceDescription;
      if (invalidMessage != null) spoken += " " + invalidMessage;
      combo.getAccessibleContext().setAccessibleDescription(spoken);
    }
  }

  private void setDescription(String text) {
    description.setText(text);
    description.getAccessibleContext().setAccessibleName(text);
  }

  private void openOptions() {
    var popup = createOptionsPopup();
    activePopup = popup;
    popup.addPopupMenuListener(
        new javax.swing.event.PopupMenuListener() {
          public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) {}

          public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) {
            activePopup = null;
          }

          public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) {
            activePopup = null;
          }
        });
    popup.show(combo, 0, combo.getHeight());
    ((javax.swing.JComponent) popup.getClientProperty("kit.focus")).requestFocusInWindow();
  }

  javax.swing.JPopupMenu createOptionsPopup() {
    var lines = new java.util.ArrayList<String>();
    for (int i = 0; i < combo.getItemCount(); i++) {
      lines.add(combo.getItemAt(i).label());
      lines.add(combo.getItemAt(i).description());
    }
    int width = PopupText.width(combo, lines);
    int cellWidth = Math.max(1, width - StudioTheme.px("space-24"));
    int textWidth = Math.max(1, cellWidth - StudioTheme.px("space-12"));
    var popup = new javax.swing.JPopupMenu();
    var panel = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-4")));
    var search = new javax.swing.JTextField();
    search.getAccessibleContext().setAccessibleName("Find an option");
    search.putClientProperty("JTextField.placeholderText", "Find an option");
    var model = new javax.swing.DefaultListModel<Option<T>>();
    var choices = new JList<>(model);
    choices
        .getAccessibleContext()
        .setAccessibleName(combo.getAccessibleContext().getAccessibleName() + " options");
    choices.setFixedCellWidth(cellWidth);
    choices.setCellRenderer(new Renderer<>(textWidth));
    popup.putClientProperty("kit.focus", searchable ? search : choices);
    var empty = new JLabel("No options match.");
    Runnable filter =
        () -> {
          String query = search.getText().strip().toLowerCase(java.util.Locale.ROOT);
          model.clear();
          for (int i = 0; i < combo.getItemCount(); i++) {
            var option = combo.getItemAt(i);
            if ((option.label() + " " + option.description())
                .toLowerCase(java.util.Locale.ROOT)
                .contains(query)) model.addElement(option);
          }
          if (!model.isEmpty()) {
            choices.setSelectedValue(combo.getSelectedItem(), true);
            if (choices.getSelectedIndex() < 0) choices.setSelectedIndex(0);
          }
          choices.setVisibleRowCount(Math.max(1, Math.min(5, model.size())));
          empty.setVisible(model.isEmpty());
        };
    search
        .getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              public void insertUpdate(javax.swing.event.DocumentEvent e) {
                filter.run();
              }

              public void removeUpdate(javax.swing.event.DocumentEvent e) {
                filter.run();
              }

              public void changedUpdate(javax.swing.event.DocumentEvent e) {
                filter.run();
              }
            });
    Runnable accept =
        () -> {
          var selected = choices.getSelectedValue();
          if (selected == null) return;
          popup.setVisible(false);
          combo.setSelectedItem(selected);
          combo.requestFocusInWindow();
        };
    Runnable close =
        () -> {
          popup.setVisible(false);
          combo.requestFocusInWindow();
        };
    bind(search, "ENTER", accept);
    bind(choices, "ENTER", accept);
    bind(search, "ESCAPE", close);
    bind(choices, "ESCAPE", close);
    bind(
        search,
        "DOWN",
        () -> {
          if (!model.isEmpty())
            choices.setSelectedIndex(Math.min(model.size() - 1, choices.getSelectedIndex() + 1));
        });
    bind(
        search,
        "UP",
        () -> {
          if (!model.isEmpty())
            choices.setSelectedIndex(Math.max(0, choices.getSelectedIndex() - 1));
        });
    choices.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            int index = choices.locationToIndex(e.getPoint());
            if (index >= 0 && choices.getCellBounds(index, index).contains(e.getPoint()))
              accept.run();
          }
        });
    filter.run();
    if (searchable) panel.add(search, BorderLayout.NORTH);
    panel.add(new javax.swing.JScrollPane(choices), BorderLayout.CENTER);
    panel.add(empty, BorderLayout.SOUTH);
    popup.add(panel);
    popup.setPopupSize(width, popup.getPreferredSize().height);
    return popup;
  }

  private static void bind(javax.swing.JComponent component, String key, Runnable action) {
    component.getInputMap().put(javax.swing.KeyStroke.getKeyStroke(key), key);
    component
        .getActionMap()
        .put(
            key,
            new javax.swing.AbstractAction() {
              @Override
              public void actionPerformed(java.awt.event.ActionEvent e) {
                action.run();
              }
            });
  }

  private static final class Renderer<T> implements ListCellRenderer<Option<T>> {
    private final javax.swing.DefaultListCellRenderer renderer =
        new javax.swing.DefaultListCellRenderer();
    private final int textWidth;

    Renderer(int textWidth) {
      this.textWidth = textWidth;
    }

    @Override
    public Component getListCellRendererComponent(
        JList<? extends Option<T>> list,
        Option<T> value,
        int index,
        boolean selected,
        boolean focus) {
      String label = value == null ? "Mixed" : value.label();
      String text = org.assemblyengine.studio.ui.Html.literal(label);
      if (index >= 0 && value != null) {
        text =
            "<html>"
                + PopupText.wrap(label, list.getFontMetrics(StudioTheme.font("ui-body")), textWidth)
                + "<br><font color=\""
                + StudioTheme.hex(selected ? "text-secondary" : "text-muted")
                + "\">"
                + PopupText.wrap(
                    value.description(), list.getFontMetrics(list.getFont()), textWidth)
                + "</font></html>";
      }
      var component = renderer.getListCellRendererComponent(list, text, index, selected, focus);
      if (index >= 0 && selected) {
        component.setBackground(StudioTheme.color("surface-selected-focus"));
        component.setForeground(StudioTheme.color("text-primary"));
      }
      component.getAccessibleContext().setAccessibleName(label);
      component
          .getAccessibleContext()
          .setAccessibleDescription(value == null ? null : value.description());
      return component;
    }
  }
}
