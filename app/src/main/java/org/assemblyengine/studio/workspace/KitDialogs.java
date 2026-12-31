package org.assemblyengine.studio.workspace;

import java.awt.event.ActionEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.AbstractAction;
import javax.swing.DefaultListModel;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.documents.NewKitFile;
import org.assemblyengine.studio.kits.Kit;
import org.assemblyengine.studio.kits.KitChanges;
import org.assemblyengine.studio.kits.KitDetails;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.jspecify.annotations.Nullable;

/// What the kit commands ask: each builds the dialog and hands its answer to the change it is
/// given.
final class KitDialogs {
  static final String NAME = "kitName";

  /// The most cells across or down a section Studio makes, past which a grid is of no use to paint.
  static final int MAX_SIDE = 64;

  /// The longest bay Studio asks for.
  static final int MAX_BAY = 1024;

  private static final String BAD_NAME =
      "A name starts with a lowercase letter and holds lowercase letters, digits and underscores.";

  private KitDialogs() {}

  /// A section as its dialog asks for it.
  record NewSection(String name, int width, int height, KitDetails.Spot at, int bay) {}

  /// A copy of a section as its dialog asks for it.
  record Copy(String name, int width, int height) {}

  /// A kit as its dialog asks for it.
  ///
  /// @param from the index of the kit to copy, or -1 for an empty one
  record NewKit(String folder, String name, int from) {}

  /// `base`, or with the first number from 2 that no other has.
  static String unused(String base, Set<String> taken) {
    var name = base;
    for (int next = 2; taken.contains(name); next++) name = base + "_" + next;
    return name;
  }

  /// A role name made from a block's id, such as `stone` of `minecraft:stone`.
  static String roleName(String block, Set<String> taken) {
    var path = block.substring(block.indexOf(':') + 1).toLowerCase(Locale.ROOT);
    var name = path.replaceAll("[^a-z0-9_]", "_");
    if (!KitChanges.isName(name)) name = "role_" + name;
    return unused(KitChanges.isName(name) ? name : "role", taken);
  }

  static KitForm newSection(
      String kit, Set<String> names, Function<NewSection, KitForm.Change> change, Runnable made) {
    var name = field(NAME, unused("section", names));
    var width = field("kitWidth", "5");
    var height = field("kitHeight", "2");
    var column = field("kitColumn", "");
    var row = field("kitRow", "");
    var bay = field("kitBayLength", "1");
    followMiddle(width, column, size -> size / 2 + 1);
    followMiddle(height, row, size -> size);
    var form =
        FormLayout.form()
            .field("Name", name)
            .pair("Width", width, "Height", height)
            .pair("Path column", column, "Path row", row)
            .full(
                Prose.small(
                    "The path runs through one cell, counted from 1 at the top left.",
                    "text-muted"))
            .field(
                "Bay length",
                bay,
                "How many blocks a preview repeats the section over. It changes nothing that is"
                    + " built.");
    var dialog =
        new KitForm("Add a section to " + kit, "Add section", DialogScaffold.Risk.ORDINARY, form);
    dialog.dialog().initialFocus(name);
    dialog.onSubmit(
        () -> {
          var wrong = nameProblem(name.getText(), names, "section");
          if (wrong != null) return wrong;
          wrong = numberProblem("Width", width, 1, MAX_SIDE);
          if (wrong == null) wrong = numberProblem("Height", height, 1, MAX_SIDE);
          if (wrong == null) wrong = numberProblem("Path column", column, 1, number(width));
          if (wrong == null) wrong = numberProblem("Path row", row, 1, number(height));
          return wrong != null ? wrong : numberProblem("Bay length", bay, 1, MAX_BAY);
        },
        () ->
            change.apply(
                new NewSection(
                    name.getText().strip(),
                    number(width),
                    number(height),
                    new KitDetails.Spot(number(column) - 1, number(row) - 1),
                    number(bay))),
        made);
    return dialog;
  }

  /// @param kit the name of the kit's file, for the heading
  /// @param at the cell of `section` on the path
  static KitForm duplicate(
      String kit,
      Kit.Section section,
      KitDetails.Spot at,
      Set<String> names,
      Function<Copy, KitForm.Change> change,
      Runnable made) {
    var name = field(NAME, unused(section.name() + "_2", names));
    var width = field("kitWidth", String.valueOf(section.width()));
    var height = field("kitHeight", String.valueOf(section.height()));
    var lost = Prose.small("", "warning-text");
    lost.setName("kitLost");
    lost.setVisible(false);
    var form =
        FormLayout.form()
            .field("Name", name)
            .pair("Width", width, "Height", height)
            .full(
                Prose.small(
                    "Added columns go half to each side, the odd one to the right, and added rows"
                        + " go to the bottom. A smaller size drops cells from the same sides.",
                    "text-muted"))
            .full(lost);
    var dialog =
        new KitForm(
            "Copy the section " + section.name() + " of " + kit,
            "Duplicate",
            DialogScaffold.Risk.ORDINARY,
            form);
    dialog.dialog().initialFocus(name);
    Runnable say =
        () -> {
          var said = lostCells(section, at, number(width), number(height));
          lost.setText(said);
          lost.getAccessibleContext().setAccessibleName(said);
          lost.setVisible(!said.isEmpty());
          dialog.dialog().fit();
        };
    onEdit(width, say);
    onEdit(height, say);
    dialog.onSubmit(
        () -> {
          var wrong = nameProblem(name.getText(), names, "section");
          if (wrong == null) wrong = sideProblem("Width", width, section.width(), section.name());
          if (wrong == null)
            wrong = sideProblem("Height", height, section.height(), section.name());
          if (wrong != null) return wrong;
          return KitChanges.moved(section, at, number(width), number(height)).isEmpty()
              ? KitChanges.cutOff(section.name(), at)
              : null;
        },
        () -> change.apply(new Copy(name.getText().strip(), number(width), number(height))),
        made);
    return dialog;
  }

  /// What a copy of this size leaves out, or nothing when it keeps every painted cell or can't be
  /// made.
  private static String lostCells(Kit.Section section, KitDetails.Spot at, int width, int height) {
    if (!aSide(width, section.width()) || !aSide(height, section.height())) return "";
    if (KitChanges.moved(section, at, width, height).isEmpty()) return "";
    long lost = KitChanges.lost(section, width, height);
    if (lost == 0) return "";
    var cells = lost == 1 ? "1 painted cell of " : lost + " painted cells of ";
    var are = lost == 1 ? " is" : " are";
    return cells + section.name() + are + " outside this size and won’t be in the copy.";
  }

  /// Its button stays unavailable until `uses` has said what names the section.
  static KitForm rename(
      String kit,
      String section,
      Set<String> names,
      KitUsesPanel uses,
      Function<String, KitForm.Change> change,
      Runnable made) {
    var name = field(NAME, section);
    var form = FormLayout.form().field("Name", name).full(uses);
    var dialog =
        new KitForm(
            "Rename the section " + section + " of " + kit,
            "Rename",
            DialogScaffold.Risk.ORDINARY,
            form);
    dialog.dialog().initialFocus(name);
    holdFor(dialog, uses);
    dialog.onSubmit(
        () ->
            name.getText().strip().equals(section)
                ? "Type a different name."
                : nameProblem(name.getText(), names, "section"),
        () -> change.apply(name.getText().strip()),
        made);
    return dialog;
  }

  /// The button stays unavailable until `uses` has said what names the section.
  static KitForm delete(
      String kit, String section, KitUsesPanel uses, KitForm.Change change, Runnable made) {
    var form = FormLayout.form().full(uses);
    var dialog =
        new KitForm(
            "Delete the section " + section + " of " + kit + "?",
            "Delete",
            DialogScaffold.Risk.LOCAL_DESTRUCTIVE,
            form);
    holdFor(dialog, uses);
    dialog.onSubmit(() -> null, () -> change, made);
    return dialog;
  }

  private static void holdFor(KitForm dialog, KitUsesPanel uses) {
    dialog.action().setEnabled(false);
    uses.onShown(() -> {
      dialog.action().setEnabled(true);
      // What it lists arrives after the dialog has taken its size.
      dialog.dialog().fit();
    });
  }

  /// @param taken the names of the kit's roles and braces
  /// @param blocks the ids of the site's block list, or empty when it has none
  static KitForm addRole(
      String kit,
      Set<String> taken,
      List<String> blocks,
      BiFunction<String, String, KitForm.Change> change,
      Runnable made) {
    var picker = new BlockPicker(blocks);
    var name = field(NAME, "");
    picker.onChoose(block -> follow(name, block, taken));
    var form = FormLayout.form();
    if (blocks.isEmpty())
      form.field(
          "Block",
          picker.search(),
          "This site has no block list, so type the block’s id, such as minecraft:stone.");
    else
      form.field("Block", picker.search(), "Type to narrow the site’s block list.")
          .full(picker.listed());
    form.field("Role name", name);
    var dialog =
        new KitForm("Add a role to " + kit, "Add role", DialogScaffold.Risk.ORDINARY, form);
    dialog.dialog().initialFocus(picker.search());
    dialog.onSubmit(
        () -> {
          var block = picker.chosen();
          if (block == null) return "Choose a block.";
          if (!KitChanges.isBlock(block))
            return "A block is written as namespace:name, such as minecraft:stone.";
          return nameProblem(name.getText(), taken, "role or brace");
        },
        () -> change.apply(name.getText().strip(), picker.chosen()),
        made);
    return dialog;
  }

  /// @param kits how Studio names each kit that can be copied
  /// @param taken the names of the kit files already in the default folder
  /// @param from the index of the kit chosen to copy, or -1 for an empty one
  static KitForm newKit(
      Path owner,
      List<String> kits,
      Set<String> taken,
      int from,
      Function<NewKit, KitForm.Change> change,
      Runnable made) {
    var name = field(NAME, unused("new_kit", taken));
    var folder = field("kitFolder", "kits");
    var sources = new JComboBox<String>();
    sources.setName("kitCopyFrom");
    sources.addItem("An empty kit");
    kits.forEach(sources::addItem);
    sources.setSelectedIndex(from + 1);
    var target = Prose.small("", "text-muted");
    target.setName("kitTarget");
    Runnable say =
        () ->
            target.setText(
                NewKitFile.spelled(folder.getText(), name.getText())
                        instanceof NewKitFile.Accepted accepted
                    ? "Creates "
                        + owner.resolve(accepted.file()).toString().replace('\\', '/')
                        + "."
                    : "");
    onEdit(name, say);
    onEdit(folder, say);
    say.run();
    var form =
        FormLayout.form()
            .field("Name", name)
            .field("Folder in data", folder)
            .field("Copy from", sources)
            .full(target);
    var dialog =
        new KitForm("Add a kit to this site", "Create", DialogScaffold.Risk.ORDINARY, form);
    dialog.dialog().initialFocus(name);
    dialog.onSubmit(
        () ->
            NewKitFile.spelled(folder.getText(), name.getText())
                    instanceof NewKitFile.Refused refused
                ? refused.reason()
                : null,
        () ->
            change.apply(
                new NewKit(folder.getText(), name.getText(), sources.getSelectedIndex() - 1)),
        made);
    return dialog;
  }

  private static JTextField field(String name, String text) {
    var field = new JTextField(text);
    field.setName(name);
    field.selectAll();
    return field;
  }

  private static @Nullable String nameProblem(String typed, Set<String> taken, String kind) {
    var name = typed.strip();
    if (!KitChanges.isName(name)) return BAD_NAME;
    return taken.contains(name) ? "The kit already has a " + kind + " called " + name + "." : null;
  }

  /// Whether a copy may be `cells` across or down: within the limit, or what the section it copies
  /// already is.
  private static boolean aSide(int cells, int own) {
    return cells == own || cells >= 1 && cells <= MAX_SIDE;
  }

  private static @Nullable String sideProblem(
      String label, JTextField field, int own, String section) {
    if (aSide(number(field), own)) return null;
    var wrong = label + " must be a whole number from 1 to " + MAX_SIDE;
    return own > MAX_SIDE ? wrong + ", or " + own + " as in " + section + "." : wrong + ".";
  }

  private static @Nullable String numberProblem(
      String label, JTextField field, int least, int most) {
    var value = number(field);
    return value >= least && value <= most
        ? null
        : label + " must be a whole number from " + least + " to " + most + ".";
  }

  /// The whole number in `field`, or -1 when it holds none.
  private static int number(JTextField field) {
    try {
      return Integer.parseInt(field.getText().strip());
    } catch (NumberFormatException none) {
      return -1;
    }
  }

  private interface Middle {
    int of(int size);
  }

  /// Keeps `spot` in its default place as `size` changes, until the builder gives it another.
  private static void followMiddle(JTextField size, JTextField spot, Middle middle) {
    var followed = new String[1];
    Runnable follow =
        () -> {
          int cells = number(size);
          if (cells < 1 || followed[0] != null && !spot.getText().equals(followed[0])) return;
          followed[0] = String.valueOf(middle.of(cells));
          spot.setText(followed[0]);
        };
    onEdit(size, follow);
    follow.run();
  }

  /// Suggests a role name for `block`, unless the builder has given one.
  private static void follow(JTextField name, @Nullable String block, Set<String> taken) {
    var suggested = (String) name.getClientProperty("suggested");
    if (!name.getText().isEmpty() && !name.getText().equals(suggested)) return;
    var next = block == null || !KitChanges.isBlock(block) ? "" : roleName(block, taken);
    name.putClientProperty("suggested", next);
    name.setText(next);
  }

  private static void onEdit(JTextField field, Runnable then) {
    field
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                then.run();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                then.run();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                then.run();
              }
            });
  }

  /// A field that narrows the block list below it. The arrows move the choice from the field. With
  /// no block list the field holds the block itself.
  private static final class BlockPicker {
    private static final int ROWS = 8;
    private static final String PREFERRED = "minecraft:stone";

    private final List<String> blocks;
    private final JTextField search;
    private final DefaultListModel<String> shown = new DefaultListModel<>();
    private final JList<String> list = new JList<>(shown);
    private Consumer<@Nullable String> chosen = block -> {};

    BlockPicker(List<String> blocks) {
      this.blocks = blocks;
      search = field("kitBlockSearch", blocks.isEmpty() ? PREFERRED : "");
      list.setName("kitBlocks");
      list.getAccessibleContext().setAccessibleName("Blocks");
      ListRows.install(list, block -> new ListRows.Cell(block, null), search::hasFocus);
      list.setVisibleRowCount(ROWS);
      list.addListSelectionListener(event -> {
        if (!event.getValueIsAdjusting()) chosen.accept(chosen());
      });
      onEdit(search, this::narrow);
      if (!blocks.isEmpty()) {
        move("DOWN", 1);
        move("UP", -1);
      }
    }

    JTextField search() {
      return search;
    }

    JComponent listed() {
      var scroll = new JScrollPane(list);
      scroll.setName("kitBlockScroll");
      return scroll;
    }

    /// Runs `then` with the block chosen now and each one chosen after.
    void onChoose(Consumer<@Nullable String> then) {
      chosen = then;
      narrow();
      if (blocks.contains(PREFERRED)) list.setSelectedValue(PREFERRED, true);
      then.accept(chosen());
    }

    /// The chosen block, or null when there is none.
    @Nullable String chosen() {
      if (!blocks.isEmpty()) return list.getSelectedValue();
      var typed = search.getText().strip();
      return typed.isEmpty() ? null : typed;
    }

    private void narrow() {
      if (blocks.isEmpty()) {
        chosen.accept(chosen());
        return;
      }
      var wanted = search.getText().strip().toLowerCase(Locale.ROOT);
      var kept = list.getSelectedValue();
      var matching = new ArrayList<String>();
      for (var block : blocks) if (block.contains(wanted)) matching.add(block);
      shown.clear();
      shown.addAll(matching);
      if (shown.isEmpty()) chosen.accept(null);
      else if (kept != null && matching.contains(kept)) list.setSelectedValue(kept, true);
      else {
        list.setSelectedIndex(0);
        list.ensureIndexIsVisible(0);
      }
    }

    private void move(String key, int by) {
      search.getInputMap().put(KeyStroke.getKeyStroke(key), "kit.block." + key);
      search
          .getActionMap()
          .put(
              "kit.block." + key,
              new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent event) {
                  if (shown.isEmpty()) return;
                  int next = Math.clamp(list.getSelectedIndex() + by, 0, shown.size() - 1);
                  list.setSelectedIndex(next);
                  list.ensureIndexIsVisible(next);
                }
              });
    }
  }
}
