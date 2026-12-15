package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class QuickPickerPopupTest {
  private static final List<String> ITEMS =
      List.of("Copper block", "Copper stairs", "Granite", "Diorite", "Stone");

  @Test
  void attachmentRefreshesTheRowsBeforeMeasuringPreferredHeight() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var candidates = new ArrayList<>(ITEMS.subList(0, 1));
      var picker = picker(candidates, new ArrayList<>());
      var oneRow = picker.getPreferredSize();
      picker.whileShowing(() -> {
        candidates.addAll(ITEMS.subList(1, ITEMS.size()));
        return () -> {};
      });
      var host = new JPanel();
      host.setVisible(false);
      host.add(picker);
      host.addNotify();
      try {
        assertEquals(ITEMS, picker.rows());
        assertTrue(picker.getPreferredSize().height > oneRow.height);
        picker.search().setText("stone");
        assertEquals(List.of("Stone"), picker.rows());
        assertEquals(oneRow, picker.getPreferredSize());
      } finally {
        host.removeNotify();
      }
    });
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void initialPackUsesCurrentRowsAndSearchFitsToTheFinalQuery() throws Exception {
    var owner = onEdt(QuickPickerPopupTest::showOwner);
    try {
      var candidates = new ArrayList<>(ITEMS.subList(0, 1));
      var session =
          onEdt(() -> {
            var picker = picker(candidates, new ArrayList<>());
            picker.whileShowing(() -> {
              candidates.addAll(ITEMS.subList(1, ITEMS.size()));
              return () -> {};
            });
            var opened = new Session(picker, picker.show(owner));
            narrowSearch(opened);
            return opened;
          });
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(session.window().isShowing());
        assertEquals(session.window().getPreferredSize(), session.window().getSize());
        assertEquals(
            2 * StudioTheme.px("row-height"), session.picker().scroll().getViewport().getHeight());
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  private static void narrowSearch(Session session) {
    var window = session.window();
    var picker = session.picker();
    assertEquals(ITEMS, picker.rows());
    assertEquals(window.getPreferredSize(), window.getSize());
    assertEquals(
        ITEMS.size() * StudioTheme.px("row-height"), picker.scroll().getViewport().getHeight());
    var initial = window.getSize();
    picker.search().setText("stone");
    assertTrue(window.getPreferredSize().height < initial.height);
    assertEquals(initial, window.getSize());
    picker.search().setText("copper");
    assertEquals(ITEMS.subList(0, 2), picker.rows());
    assertEquals(initial, window.getSize());
  }

  enum Dismissal {
    ENTER,
    DISPOSE
  }

  @ParameterizedTest
  @EnumSource(Dismissal.class)
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void pendingFitDoesNotResizeOrReopenADismissedPopup(Dismissal dismissal) throws Exception {
    var owner = onEdt(QuickPickerPopupTest::showOwner);
    try {
      var chosen = new ArrayList<String>();
      var session =
          onEdt(() -> {
            var picker = picker(ITEMS, chosen);
            return new Session(picker, picker.show(owner));
          });
      var initialSize = onEdt(() -> dismissAfterTyping(session, dismissal));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(session.window().isDisplayable());
        assertEquals(initialSize, session.window().getSize());
        assertEquals(dismissal == Dismissal.ENTER ? List.of("Stone") : List.of(), chosen);
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  private static Dimension dismissAfterTyping(Session session, Dismissal dismissal) {
    var window = session.window();
    var initialSize = window.getSize();
    var search = session.picker().search();
    search.setText("stone");
    assertTrue(window.getPreferredSize().height < initialSize.height);
    if (dismissal == Dismissal.ENTER) {
      search.getActionMap().get("choose").actionPerformed(new ActionEvent(search, 0, ""));
    } else {
      window.dispose();
    }
    assertFalse(window.isDisplayable());
    return initialSize;
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void embeddingThePickerLeavesTheHostsSizeAndLifetimeAlone() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var chosen = new ArrayList<String>();
      var picker = picker(ITEMS, chosen);
      var commands = new ArrayList<String>();
      var refresh = Buttons.secondary("Refresh");
      picker.emptyAction(refresh, () -> true, () -> commands.add("refresh"));
      var host = new JFrame();
      try {
        host.setContentPane(picker);
        host.pack();
        var initialSize = host.getSize();
        picker.search().setText("stone");
        assertEquals(initialSize, host.getSize());
        picker.getActionMap().get("close").actionPerformed(new ActionEvent(picker, 0, ""));
        assertTrue(host.isDisplayable());
        picker.chooseSelected();
        assertTrue(host.isDisplayable());
        assertEquals(List.of("Stone"), chosen);
        picker.search().setText("missing");
        assertTrue(picker.rows().isEmpty());
        refresh.doClick(0);
        assertEquals(List.of("refresh"), commands);
        assertTrue(host.isDisplayable());
        assertEquals(initialSize, host.getSize());
      } finally {
        host.dispose();
      }
    });
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void emptyActionClosesThePopupBeforeRunningTheCommand() throws Exception {
    var owner = onEdt(QuickPickerPopupTest::showOwner);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var picker = picker(List.of(), new ArrayList<>());
        var events = new ArrayList<String>();
        picker.whileShowing(() -> () -> events.add("detached"));
        var refresh = Buttons.secondary("Refresh");
        picker.emptyAction(refresh, () -> true, () -> events.add("refresh"));
        var popup = picker.show(owner);
        assertTrue(popup.isDisplayable());
        refresh.doClick(0);
        assertFalse(popup.isDisplayable());
        assertTrue(owner.isDisplayable());
        assertEquals(List.of("detached", "refresh"), events);
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  private record Session(QuickPicker<String> picker, JDialog window) {}

  private static QuickPicker<String> picker(List<String> candidates, List<String> chosen) {
    return new QuickPicker<>(
        "test",
        "Search blocks",
        () -> List.copyOf(candidates),
        name -> name,
        name -> "",
        name -> name,
        name -> new ListRows.Cell(name, null, null, false, null),
        new QuickPicker.Recents(3),
        blank -> "No blocks match your search.",
        chosen::add);
  }

  private static JFrame showOwner() {
    StudioTheme.install(Theme.DARK);
    var owner = new JFrame();
    owner.setSize(DialogScaffold.Width.WIDE.pixels(), DialogScaffold.Width.WIDE.pixels());
    owner.setVisible(true);
    return owner;
  }

  private static <T> T onEdt(Callable<T> action) throws Exception {
    var result = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(result);
    return result.get();
  }
}
