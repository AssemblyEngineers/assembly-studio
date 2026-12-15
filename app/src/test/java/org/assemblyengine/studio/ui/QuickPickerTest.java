package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class QuickPickerTest {
  private record Item(String name, String id, String shortcut, String reason) {}

  private static final List<Item> ITEMS =
      List.of(
          new Item("Save", "file.save", "⌘S", null),
          new Item("Save all", "file.save-all", "⌥⌘S", null),
          new Item("Close tab", "file.close-tab", "⌘W", null),
          new Item("Undo", "edit.undo", "⌘Z", "No edit is available to undo."),
          new Item("Reload file…", "file.reload", "⌥⌘R", null),
          new Item("Format site…", "edit.format", null, null),
          new Item("Check formatting", "edit.check-format", null, null),
          new Item("Fetch world…", "server.fetch-world", null, null));

  private static List<String> ranked(String query, List<String> recents) {
    return QuickPicker.rank(ITEMS, Item::name, Item::id, Item::id, query, recents).stream()
        .map(Item::id)
        .toList();
  }

  @Test
  void recentChoicesComeFirstThenMatchQualityThenSourceOrder() {
    assertEquals(
        ITEMS.stream().map(Item::id).toList(), ranked("", List.of()), "no query, no recents");
    var empty = ranked("", List.of("server.fetch-world", "edit.format"));
    assertEquals(List.of("server.fetch-world", "edit.format", "file.save"), empty.subList(0, 3));

    // Quality: the whole text, then its start, then a word start, then inside, then the alias.
    var quality = ranked("save", List.of());
    assertEquals(List.of("file.save", "file.save-all"), quality);
    assertEquals(List.of("edit.format", "edit.check-format"), ranked("format", List.of()));
    assertEquals(List.of("file.reload"), ranked("reload", List.of()));
    assertEquals(List.of("edit.undo"), ranked("edit.undo", List.of()), "an alias matches last");
    assertEquals(List.of(), ranked("zzz", List.of()));

    // Recent matches lead the other matches of the same query.
    assertEquals(List.of("file.save-all", "file.save"), ranked("save", List.of("file.save-all")));
    // A recent choice that does not match the query stays out.
    assertEquals(List.of("file.save", "file.save-all"), ranked("save", List.of("edit.format")));
  }

  @Test
  void exactDialogVerbBeatsPrefixAndTiesKeepRegistryOrder() {
    var names = List.of("Plan settings", "Plan costs", "Plan…");
    assertEquals(
        List.of("Plan…", "Plan settings", "Plan costs"),
        QuickPicker.rank(names, s -> s, s -> "", s -> s, "Plan", List.of()));
  }

  @Test
  void aWordStartBeatsALetterInsideAWord() {
    var items = List.of("Close tab", "Disclose");
    var ranked = QuickPicker.rank(items, s -> s, s -> "", s -> s, "close", List.of());
    assertEquals(List.of("Close tab", "Disclose"), ranked);
    var inside =
        QuickPicker.rank(
            List.of("Disclose", "Go close"), s -> s, s -> "", s -> s, "close", List.of());
    assertEquals(List.of("Go close", "Disclose"), inside);
  }

  @Test
  void rowsThatCannotRunListAfterEveryRowThatCanWhateverTheirMatch() {
    var names = List.of("Set height", "Change height", "Pick pad level", "Raise box height");
    var blocked = List.of("Set height", "Raise box height");
    var ranked =
        QuickPicker.rank(
            names,
            s -> s,
            s -> s.equals("Pick pad level") ? "height" : "",
            s -> s,
            "height",
            List.of(),
            blocked::contains);
    assertEquals(
        List.of("Change height", "Pick pad level", "Set height", "Raise box height"), ranked);
  }

  private static QuickPicker<Item> picker(List<String> chosen) {
    return new QuickPicker<>(
        "test",
        "Search actions",
        () -> ITEMS,
        Item::name,
        Item::id,
        Item::id,
        item ->
            new ListRows.Cell(
                item.name(),
                item.reason() != null ? item.reason() : item.shortcut(),
                null,
                item.reason() != null,
                item.reason()),
        new QuickPicker.Recents(3),
        blank -> "No actions match your search.",
        item -> {
          chosen.add(item.id());
          return item.reason() == null;
        });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void layoutIsOneWideColumnWithRightAlignedDetailAndNoSidewaysScroll(Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var picker = picker(new ArrayList<>());
      var size = picker.getPreferredSize();
      assertEquals(DialogScaffold.Width.WIDE.pixels(), size.width);
      Layouts.settle(picker);
      JScrollPane scroll = picker.scroll();
      assertEquals(
          javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
          scroll.getHorizontalScrollBarPolicy());
      assertFalse(scroll.getHorizontalScrollBar().isVisible());
      assertEquals(StudioTheme.px("row-height"), picker.results().getFixedCellHeight());
      // Ten rows at most; the eight items all fit.
      assertEquals(8, picker.results().getModel().getSize());
      assertEquals(8 * StudioTheme.px("row-height"), scroll.getViewport().getHeight());
      // The detail is right aligned: the renderer puts it at the east edge of the row.
      var row =
          picker
              .results()
              .getCellRenderer()
              .getListCellRendererComponent(picker.results(), ITEMS.get(0), 0, true, false);
      row.setSize(picker.results().getWidth(), StudioTheme.px("row-height"));
      Layouts.layout(row);
      var detail = ((java.awt.Container) row).getComponent(1);
      assertEquals("⌘S", ((javax.swing.JLabel) detail).getText());
      assertTrue(
          detail.getX() + detail.getWidth() >= row.getWidth() - 2 * StudioTheme.px("space-12"));
      assertTrue(detail.getX() > row.getWidth() / 2);
      Layouts.paint(picker, "quick-picker-" + theme.id());
    });
  }

  @Test
  void selectionTypingEnterAndUnavailableRowsBehave() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var chosen = new ArrayList<String>();
      var picker = picker(chosen);
      assertEquals(0, picker.results().getSelectedIndex());
      picker.search().setText("undo");
      assertEquals(List.of("edit.undo"), picker.rows().stream().map(Item::id).toList());
      var list = picker.results().getAccessibleContext();
      var row = list.getAccessibleChild(0).getAccessibleContext();
      assertEquals("Undo, No edit is available to undo.", row.getAccessibleName());
      assertEquals("No edit is available to undo.", row.getAccessibleDescription());
      picker.chooseSelected();
      assertEquals(List.of("edit.undo"), chosen);
      assertEquals(
          0, picker.results().getSelectedIndex(), "the picker stays open for a refused row");
      picker.search().setText("save");
      assertEquals(
          "Save, ⌘S", list.getAccessibleChild(0).getAccessibleContext().getAccessibleName());
      picker.chooseSelected();
      assertEquals(List.of("edit.undo", "file.save"), chosen);
      picker.search().setText("nothing like it");
      assertTrue(picker.message().getParent().isVisible());
      assertEquals("No actions match your search.", picker.message().getText());
      var down = picker.search().getActionMap().get("next");
      picker.search().setText("");
      down.actionPerformed(new ActionEvent(picker.search(), 0, ""));
      assertEquals(1, picker.results().getSelectedIndex());
      // Recents rank the chosen row first the next time.
      assertEquals("file.save", picker.rows().get(0).id());
    });
  }

  @Test
  void recentsKeepTheLimitNewestFirst() {
    var recents = new QuickPicker.Recents(3);
    for (var key : List.of("a", "b", "c", "a", "d")) recents.touch(key);
    assertEquals(List.of("d", "a", "c"), recents.keys());
  }
}
