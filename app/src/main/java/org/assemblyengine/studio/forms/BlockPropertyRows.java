package org.assemblyengine.studio.forms;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.artifacts.BlockProperties;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.jspecify.annotations.Nullable;

/// The state properties of a cells element, one row for each.
///
/// A row offers the values the block list allows, and a choice that leaves the property out of the
/// design. A property or value the block does not have, as after a change of block, keeps its row
/// and says so, since that row is where it can be removed.
final class BlockPropertyRows extends StudioPanel {
  // A longer list, such as the notes of a note block, is quicker to search than to scroll.
  private static final int SEARCHABLE = 12;
  private static final String UNSET = "";

  private final Supplier<Map<String, String>> written;
  private final Map<String, DescribedMenu<String>> menus = new LinkedHashMap<>();
  private boolean pending;

  /// Rows that edit the setting.
  ///
  /// @param written the properties the design has now, which an edit changes one of
  /// @param commit takes the properties after an edit, or null when none is left
  BlockPropertyRows(
      BlockProperties block,
      Supplier<Map<String, String>> written,
      Consumer<MemberValue.@Nullable PropertiesValue> commit) {
    super(new GridBagLayout());
    setOpaque(false);
    this.written = written;
    var names = new LinkedHashSet<>(block.values().keySet());
    names.addAll(written.get().keySet());
    for (var name : names) {
      var menu = menu(name, block);
      menu.onCommit(value -> choose(name, value, commit));
      menus.put(name, menu);
      addRow(name, menu);
    }
    showWritten();
  }

  /// Rows that only show what the design sets.
  BlockPropertyRows(Map<String, String> entries) {
    super(new GridBagLayout());
    setOpaque(false);
    written = () -> entries;
    entries.forEach((name, value) -> {
      var shown = StudioTheme.fg(new JLabel(MemberNames.label(value)), "text-primary");
      shown.setToolTipText(name + "=" + value);
      addRow(name, shown);
    });
  }

  /// The first menu, or these rows when there is none.
  JComponent focusTarget() {
    return menus.isEmpty() ? this : menus.values().iterator().next().combo();
  }

  boolean isEmpty() {
    return getComponentCount() == 0;
  }

  /// While a save is in flight a choice is put back. The menus stay enabled, since disabling the
  /// one that has focus would move focus to another row.
  void setPending(boolean pending) {
    this.pending = pending;
    if (!pending) showWritten();
  }

  private void choose(
      String name, String value, Consumer<MemberValue.@Nullable PropertiesValue> commit) {
    var next = new LinkedHashMap<>(written.get());
    if (value.equals(UNSET)) next.remove(name);
    else next.put(name, value);
    // A choice made during a save is sent too, so the form can say why it was not made.
    commit.accept(next.isEmpty() ? null : new MemberValue.PropertiesValue(next));
    // A save that was declined or is already answered leaves the menu at what the design has.
    if (!pending) showWritten();
  }

  private void showWritten() {
    var entries = written.get();
    menus.forEach((name, menu) -> {
      var value = entries.getOrDefault(name, UNSET);
      menu.setValue(value);
      menu.setInherited(value.equals(UNSET));
    });
  }

  private DescribedMenu<String> menu(String name, BlockProperties block) {
    var allowed = block.values().getOrDefault(name, List.of());
    var start = block.defaults().get(name);
    var options = new ArrayList<DescribedMenu.Option<String>>();
    options.add(
        new DescribedMenu.Option<>(
            UNSET, start == null ? "Not set" : "Not set (" + MemberNames.label(start) + ")", ""));
    for (var value : allowed)
      options.add(new DescribedMenu.Option<>(value, MemberNames.label(value), ""));
    var set = written.get().get(name);
    var unknown = set != null && !allowed.contains(set) ? set : null;
    if (unknown != null)
      options.add(new DescribedMenu.Option<>(unknown, MemberNames.label(unknown), ""));
    var menu = new DescribedMenu<>(MemberNames.label(name), options, set == null ? UNSET : set);
    menu.combo().setName(MemberInputs.fieldName(name));
    menu.setSearchable(options.size() > SEARCHABLE);
    if (start != null)
      menu.setGuidance(
          name + " starts as " + start + " when it is not set. Neighboring blocks can change it.");
    if (unknown != null)
      menu.setInvalidMessage(
          allowed.isEmpty() ? "Not a property of this block." : "Not a value this block allows.");
    return menu;
  }

  private void addRow(String name, JComponent value) {
    var label = StudioTheme.fg(new JLabel(Html.literal(MemberNames.label(name))), "text-secondary");
    label.setToolTipText(name);
    label.setLabelFor(value instanceof DescribedMenu<?> menu ? menu.combo() : value);
    // A menu can grow a message under its control, so the label centers on the control's height.
    var size = label.getPreferredSize();
    size.height = Math.max(size.height, StudioTheme.px("control-height"));
    label.setPreferredSize(size);
    // A narrow pane lays out at minimum sizes, which would drop the label off the control's line.
    label.setMinimumSize(size);
    var at = new GridBagConstraints();
    at.gridy = getComponentCount() / 2;
    at.anchor = GridBagConstraints.FIRST_LINE_START;
    at.insets = new Insets(0, 0, 0, StudioTheme.px("space-8"));
    add(label, at);
    at.gridx = 1;
    at.weightx = 1;
    at.fill = GridBagConstraints.HORIZONTAL;
    at.insets = new Insets(0, 0, 0, 0);
    if (!(value instanceof DescribedMenu<?>)) value.setPreferredSize(rowHeight(value));
    add(value, at);
  }

  private static java.awt.Dimension rowHeight(JComponent value) {
    var size = value.getPreferredSize();
    size.height = Math.max(size.height, StudioTheme.px("control-height"));
    return size;
  }
}
