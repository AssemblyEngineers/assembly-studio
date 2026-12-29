package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.function.Consumer;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPopupMenu;
import javax.swing.ListCellRenderer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// A choice menu whose popup describes the effect of each option.
public final class DescribedMenu<T> extends StudioPanel implements Refusable {
  public record Option<T>(@Nullable T value, String label, String description) {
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
  private Consumer<@Nullable T> commit = value -> {};
  private boolean updating;
  private boolean pending;
  private @Nullable String disabledReason;
  private @Nullable String invalidMessage;
  private @Nullable String sourceDescription;
  private String guidance = "";
  private @Nullable Option<T> beforeMixed;
  private boolean searchable;
  private @Nullable ChoicePopup<Option<T>> activePopup;

  public DescribedMenu(String name, List<Option<T>> options, T value) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setOpaque(false);
    var model = new DefaultComboBoxModel<Option<T>>();
    options.forEach(model::addElement);
    combo =
        new JComboBox<>(model) {
          @Override
          public void setSelectedItem(Object item) {
            if (updating || isEnabled()) super.setSelectedItem(item);
          }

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
    combo.addActionListener(e -> selectionChanged());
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

  public void onCommit(Consumer<@Nullable T> listener) {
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

  public void setDisabledReason(@Nullable String reason) {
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
        setDescription("Mixed values. Choosing sets all.");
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
  }

  /// Adds guidance about the choice as a whole to the description of its current value.
  public void setGuidance(String text) {
    guidance = text;
    updateTooltip();
    updateAccessibleDescription();
  }

  private void updateEnabled() {
    combo.setEnabled(disabledReason == null && !pending);
    if (!combo.isEnabled()) combo.setPopupVisible(false);
    updateTooltip();
    status.setText(disabledReason != null ? disabledReason : pending ? "Saving…" : "");
    status.setVisible(disabledReason != null || pending);
    revalidate();
  }

  private void updateTooltip() {
    if (guidance.isEmpty()) combo.setToolTipText(disabledReason);
    else
      combo.setToolTipText(
          Html.literal(disabledReason == null ? guidance : disabledReason + " " + guidance));
  }

  private void selectionChanged() {
    showDescription();
    int index = combo.getSelectedIndex();
    if (updating || !combo.isEnabled() || index < 0) return;
    @Nullable T next = combo.getItemAt(index).value();
    firePropertyChange("kit.edit", false, true);
    beforeMixed = null;
    commit.accept(next);
  }

  @Override
  public @Nullable String invalidMessage() {
    return invalidMessage;
  }

  public void setInvalidMessage(@Nullable String message) {
    var previous = invalidMessage;
    invalidMessage = message;
    error.setText(message == null ? "" : org.assemblyengine.studio.ui.Html.literal(message));
    error.getAccessibleContext().setAccessibleName(message);
    error.setVisible(message != null && !message.isEmpty());
    revalidate();
    combo.putClientProperty("JComponent.outline", message == null ? null : "error");
    updateAccessibleDescription();
    firePropertyChange("kit.invalidMessage", previous, message);
  }

  void setSourceDescription(@Nullable String sourceDescription) {
    this.sourceDescription = sourceDescription;
    updateAccessibleDescription();
  }

  private void showDescription() {
    if (combo.getSelectedItem() instanceof Option<?> option) setDescription(option.description());
  }

  private void setDescription(String text) {
    description.setText(text);
    description.setVisible(!text.isEmpty());
    description.getAccessibleContext().setAccessibleName(text);
    updateAccessibleDescription();
  }

  private void updateAccessibleDescription() {
    var spoken = new StringJoiner(" ");
    if (!guidance.isEmpty()) spoken.add(guidance);
    if (!description.getText().isEmpty()) spoken.add(description.getText());
    if (sourceDescription != null) spoken.add(sourceDescription);
    if (invalidMessage != null) spoken.add(invalidMessage);
    combo.getAccessibleContext().setAccessibleDescription(spoken.toString());
  }

  private void openOptions() {
    var popup = createOptionsPopup();
    popup.show(combo, 0, combo.getHeight());
    ((javax.swing.JComponent) popup.getClientProperty("kit.focus")).requestFocusInWindow();
  }

  JPopupMenu createOptionsPopup() {
    combo.setPopupVisible(false);
    var lines = new ArrayList<String>();
    for (int i = 0; i < combo.getItemCount(); i++) {
      lines.add(combo.getItemAt(i).label());
      lines.add(combo.getItemAt(i).description());
    }
    int width = PopupText.width(combo, lines);
    var popup = new ChoicePopup<Option<T>>(width, searchable, new JLabel("No options match."));
    activePopup = popup;
    var search = popup.search();
    var choices = popup.choices();
    search.getAccessibleContext().setAccessibleName("Find an option");
    search.putClientProperty("JTextField.placeholderText", "Find an option");
    choices
        .getAccessibleContext()
        .setAccessibleName(combo.getAccessibleContext().getAccessibleName() + " options");
    choices.setCellRenderer(new Renderer<>(popup.textWidth()));
    popup.putClientProperty("kit.focus", searchable ? search : choices);
    popup.onQuery(query -> filterOptions(popup, query));
    Runnable accept = () -> acceptOption(popup);
    Runnable close =
        () -> {
          if (popup.dismissed()) return;
          popup.setVisible(false);
          combo.requestFocusInWindow();
        };
    bind(search, "ENTER", accept);
    bind(choices, "ENTER", accept);
    bind(search, "ESCAPE", close);
    bind(choices, "ESCAPE", close);
    bind(search, "DOWN", () -> popup.moveSelection(1));
    bind(search, "UP", () -> popup.moveSelection(-1));
    popup.acceptOnRowClick(accept);
    filterOptions(popup, "");
    popup.setPopupSize(width, popup.getPreferredSize().height);
    return popup;
  }

  private void filterOptions(ChoicePopup<Option<T>> popup, String query) {
    var found = new ArrayList<Option<T>>();
    for (int i = 0; i < combo.getItemCount(); i++) {
      var option = combo.getItemAt(i);
      if ((option.label() + " " + option.description()).toLowerCase(Locale.ROOT).contains(query))
        found.add(option);
    }
    popup.showMatches(found, combo.getSelectedItem());
  }

  private void acceptOption(ChoicePopup<Option<T>> popup) {
    if (popup.dismissed() || !combo.isEnabled()) return;
    var selected = popup.choices().getSelectedValue();
    if (selected == null) return;
    popup.setVisible(false);
    combo.setSelectedItem(selected);
    combo.requestFocusInWindow();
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
        @Nullable Option<T> value,
        int index,
        boolean selected,
        boolean focus) {
      String label = value == null ? "Mixed" : value.label();
      String text = org.assemblyengine.studio.ui.Html.literal(label);
      if (index >= 0 && value != null) {
        text =
            "<html>"
                + PopupText.wrap(label, list.getFontMetrics(StudioTheme.font("ui-body")), textWidth)
                + (value.description().isEmpty() ? "" : describe(list, value, selected))
                + "</html>";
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

    private String describe(JList<? extends Option<T>> list, Option<T> value, boolean selected) {
      return "<br><font color=\""
          + StudioTheme.hex(selected ? "text-secondary" : "text-muted")
          + "\">"
          + PopupText.wrap(value.description(), list.getFontMetrics(list.getFont()), textWidth)
          + "</font>";
    }
  }
}
