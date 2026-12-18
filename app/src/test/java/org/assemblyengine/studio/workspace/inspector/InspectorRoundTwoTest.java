package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.awt.event.FocusEvent.Cause;
import java.awt.event.HierarchyEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JRootPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.forms.EarthworkFixture;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.ValueSource;
import org.assemblyengine.studio.workspace.ExtensionUiFixture;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class InspectorRoundTwoTest {
  private static final String SNAPSHOT = "f".repeat(64);
  private static final LanguageServer.Element ELEMENT =
      new LanguageServer.Element(
          "grade",
          "a_very_long_earthwork_kind_for_this_dock",
          "earthworks",
          "a_long_source_filename_for_the_earthworks_fixture.ae",
          0,
          2,
          null);

  @ParameterizedTest
  @EnumSource(Theme.class)
  void inheritedSettingOpensItsDefaultAndAnEditCreatesTheBlock(Theme theme, @TempDir Path site)
      throws Exception {
    var channel = new Recording(site);
    var outcomes = new LinkedBlockingQueue<WorkspaceEditApplier.Outcome>();
    var inspector =
        edt(() -> {
          StudioTheme.install(theme);
          var panel =
              inspector(
                  channel,
                  (edit, done) ->
                      CompletableFuture.supplyAsync(() ->
                              new WorkspaceEditApplier(site, file -> Optional.empty()).apply(edit))
                          .thenAccept(outcome ->
                              SwingUtilities.invokeLater(() -> {
                                done.accept(outcome);
                                outcomes.add(outcome);
                              })));
          return panel;
        });
    try {
      SwingUtilities.invokeAndWait(() -> openInheritedSiteSetting(inspector));
      capture(inspector, theme, "defaults");
      SwingUtilities.invokeAndWait(() -> {
        var field = setting(inspector);
        field.setText("12");
        field.postActionEvent();
      });
      assertInstanceOf(WorkspaceEditApplier.Applied.class, outcomes.poll(5, TimeUnit.SECONDS));
      assertEquals(
          "settings earthworks {\n  bench_every = 12\n}\n", Files.readString(channel.file));
      assertEquals(Map.of("group", "earthworks"), channel.prints.getFirst().get("target"));
      assertEquals("bench_every", channel.prints.getFirst().get("member"));
      assertEquals(12L, channel.prints.getFirst().get("value"));
      SwingUtilities.invokeAndWait(inspector::refresh);
      capture(inspector, theme, "written");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("12", setting(inspector).getText());
        channel.presentation = false;
        inspector.refresh();
      });
      capture(inspector, theme, "fallback");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Bench every", setting(inspector).getAccessibleContext().getAccessibleName());
        channel.presentation = true;
        inspector.refresh();
      });
      SwingUtilities.invokeAndWait(() -> {
        dock(inspector);
        click(inspector, "remove-bench_every--1");
      });
      assertInstanceOf(WorkspaceEditApplier.Applied.class, outcomes.poll(5, TimeUnit.SECONDS));
      assertNull(channel.prints.getLast().get("value"));
      assertEquals("settings earthworks {\n}\n", Files.readString(channel.file));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            "6", setting(inspector).getText(), "Removing the override shows its inherited value.");
        assertNull(ExtensionUiFixture.named(inspector, "remove-bench_every--1"));
      });
    } finally {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }
  }

  private static void openInheritedSiteSetting(ElementInspector inspector) {
    dock(inspector);
    var name = (JLabel) named(inspector, "inspectorElementName");
    var source = named(inspector, "inspectorElementSource");
    assertEquals("grade", name.getText());
    assertEquals(name.getPreferredSize().width, name.getWidth(), "Long facts never cut the name");
    assertTrue(source.getWidth() < source.getPreferredSize().width, "Facts shorten first");
    var elementField = (JTextField) named(inspector, "field-interval");
    assertEquals("6", elementField.getText());
    var valueSource = (ValueSource) named(inspector, "source-interval--1-null");
    assertEquals(ValueSource.Source.SITE, valueSource.source());

    var tabs = (JTabbedPane) named(inspector, "inspectorTabs");
    tabs.setSelectedIndex(1);
    layout(inspector);
    assertEquals("Site settings", tabs.getTitleAt(tabs.getSelectedIndex()));
    assertEquals("6", setting(inspector).getText());
  }

  @Test
  void requiredSiteSettingsAreStagedAndWrittenAsOneUndoableBlock(@TempDir Path site)
      throws Exception {
    var channel = new Recording(site);
    channel.requiresSetup = true;
    var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var inspector =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return inspector(
              channel,
              (edit, done) ->
                  CompletableFuture.supplyAsync(() ->
                          new WorkspaceEditApplier(site, file -> Optional.empty()).apply(edit))
                      .thenAccept(outcome ->
                          SwingUtilities.invokeLater(() -> {
                            done.accept(outcome);
                            applied.complete(outcome);
                          })));
        });
    try {
      SwingUtilities.invokeAndWait(() -> {
        var tabs = (JTabbedPane) named(inspector, "inspectorTabs");
        tabs.setSelectedIndex(1);
        dock(inspector);
        var existing = assertInstanceOf(JTextField.class, named(inspector, "field-bench_every"));
        assertFalse(existing.isEnabled());
        click(inspector, "addSiteSetting");
        dock(inspector);
        var first = (JTextField) named(inspector, "field-north_height");
        var second = (JTextField) named(inspector, "field-south_grade");
        var save = (JButton) named(inspector, "saveRequiredSiteSettings");
        assertEquals("", first.getText());
        assertEquals("", second.getText());
        assertFalse(save.isEnabled());
        first.setText("64");
        assertFalse(save.isEnabled());
        second.setText("not a grade");
        assertFalse(save.isEnabled());
        assertTrue(channel.prints.isEmpty());
        second.setText("3/2");
        assertTrue(save.isEnabled());
        assertTrue(channel.prints.isEmpty());
      });
      ReviewScreenshotTest.shoot(
          "inspector-site-required-420", Theme.DARK, inspector, new Dimension(420, 280));
      SwingUtilities.invokeAndWait(() -> {
        scrollTo(inspector, "saveRequiredSiteSettings");
        click(inspector, "saveRequiredSiteSettings");
      });
      var edit =
          assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(5, TimeUnit.SECONDS));
      assertEquals(1, channel.prints.size());
      assertEquals(
          Map.of(
              "target", Map.of("group", "earthworks"),
              "members", Map.of("north_height", 64L, "south_grade", "3/2"),
              "snapshot", SNAPSHOT),
          channel.prints.getFirst());
      assertEquals(Recording.REQUIRED_TEXT, Files.readString(channel.file));
      assertTrue(edit.undo().isEmpty());
      assertFalse(Files.exists(channel.file));
    } finally {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }
  }

  private enum FocusDelivery {
    BEFORE_REFRESH,
    AFTER_REFRESH
  }

  @ParameterizedTest
  @EnumSource(FocusDelivery.class)
  void selectingAnInheritedEntryWritesTheSiteValueAndSelectsTheNewField(
      FocusDelivery delivery, @TempDir Path site) throws Exception {
    var scenario = openOverride(site);
    try {
      var write = scenario.chooseWithReturn();
      SwingUtilities.invokeAndWait(() -> scenario.searchObservation.assertReleased());
      scenario.write(write, 6L);
      var requested = scenario.focus.requested.get(5, TimeUnit.SECONDS);
      if (delivery == FocusDelivery.BEFORE_REFRESH)
        SwingUtilities.invokeAndWait(scenario.focus::deliver);
      scenario.replaceWrittenField(requested);
      scenario.typeAsFocusArrives();
      SwingUtilities.invokeAndWait(() -> scenario.fallbackObservation.assertReleased());
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @Test
  void clickingTheAlreadyFocusedFallbackSupersedesTheHandoff(@TempDir Path site) throws Exception {
    var scenario = openOverride(site);
    try {
      var write = scenario.chooseWithReturn();
      SwingUtilities.invokeAndWait(() -> {
        assertSame(scenario.siteButton, scenario.focus.getFocusOwner());
        scenario.siteButton.dispatchEvent(
            new MouseEvent(
                scenario.siteButton,
                MouseEvent.MOUSE_PRESSED,
                0,
                MouseEvent.BUTTON1_DOWN_MASK,
                2,
                2,
                1,
                false,
                MouseEvent.BUTTON1));
      });
      scenario.write(write, 6L);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(scenario.focus.requested.isDone());
        assertSame(scenario.siteButton, scenario.focus.getFocusOwner());
        scenario.fallbackObservation.assertReleased();
      });
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  private enum HandoffExit {
    NEW_SELECTION,
    REFUSAL,
    DISPOSAL
  }

  @ParameterizedTest
  @EnumSource(HandoffExit.class)
  void abandoningTheHandoffDetachesItsListeners(HandoffExit exit, @TempDir Path site)
      throws Exception {
    var scenario = openOverride(site);
    try {
      var write = scenario.chooseWithReturn();
      SwingUtilities.invokeAndWait(() -> {
        scenario.fallbackObservation.assertWatching();
        switch (exit) {
          case NEW_SELECTION -> scenario.inspector.show(null);
          case REFUSAL -> write.done().accept(new WorkspaceEditApplier.Refused("Write refused."));
          case DISPOSAL -> scenario.inspector.dispose();
        }
        scenario.fallbackObservation.assertReleased();
        scenario.searchObservation.assertReleased();
        assertFalse(scenario.focus.requested.isDone());
      });
      scenario.assertDesign(null);
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @Test
  void aRemovedPickerWithoutATraversalReleasesItsListenersOnDelivery(@TempDir Path site)
      throws Exception {
    var scenario = openOverride(site);
    try {
      var write = scenario.chooseOverride();
      SwingUtilities.invokeAndWait(() -> {
        var search = scenario.searchObservation.component();
        assertFalse(SwingUtilities.isDescendingFrom(search, scenario.inspector));
        assertSame(search, scenario.focus.getFocusOwner());
        scenario.focus.clearDisplacedOwner();
      });
      scenario.write(write, 6L);
      scenario.typeAsFocusArrives();
      SwingUtilities.invokeAndWait(() -> scenario.searchObservation.assertReleased());
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @Test
  void aDeclinedFocusRequestRestoresTheFieldsNormalCaretPolicy(@TempDir Path site)
      throws Exception {
    Files.writeString(site.resolve(ELEMENT.path()), "earthwork grade {\n}\n");
    var scenario = edt(() -> new InheritedSettingScenario(site, false));
    try {
      scenario.write(scenario.chooseOverride(), 6L);
      SwingUtilities.invokeAndWait(() -> {
        var field = scenario.interval();
        assertEquals("6", field.getSelectedText());
        assertFalse(field.isFocusOwner());
        assertNull(field.getClientProperty(FlatClientProperties.SELECT_ALL_ON_FOCUS_POLICY));
      });
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @Test
  void savingAnOverrideKeepsFocusWhereTheBuilderMovedIt(@TempDir Path site) throws Exception {
    var scenario = openOverride(site);
    var elsewhere = edt(RSyntaxTextArea::new);
    try {
      var write = scenario.chooseWithReturn();
      SwingUtilities.invokeAndWait(() -> scenario.focus.grant(elsewhere));
      scenario.write(write, 6L);
      SwingUtilities.invokeAndWait(() -> {
        scenario.focus.deliver();
        assertSame(elsewhere, scenario.focus.getFocusOwner());
        assertNull(scenario.interval().getSelectedText());
        scenario.fallbackObservation.assertReleased();
      });
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @Test
  void switchingTabsSupersedesTheHandoffBeforeAwtMovesFocus(@TempDir Path site) throws Exception {
    var scenario = openOverride(site);
    try {
      var write = scenario.chooseOverride();
      SwingUtilities.invokeAndWait(() -> {
        var tabs = (JTabbedPane) named(scenario.inspector, "inspectorTabs");
        tabs.setSelectedIndex(1);
        tabs.setSelectedIndex(0);
      });
      scenario.write(write, 6L);
      SwingUtilities.invokeAndWait(() -> assertFalse(scenario.focus.requested.isDone()));
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  private enum Navigation {
    STAYS_IN_INSPECTOR,
    MOVES_AWAY
  }

  @ParameterizedTest
  @EnumSource(Navigation.class)
  void savingAnOverrideKeepsNewerInputInTheField(Navigation navigation, @TempDir Path site)
      throws Exception {
    var scenario = openOverride(site);
    var elsewhere = edt(JTextField::new);
    boolean movedAway = navigation == Navigation.MOVES_AWAY;
    try {
      var write = scenario.chooseOverride();
      SwingUtilities.invokeAndWait(() -> scenario.focus.grant(scenario.interval()));
      SwingUtilities.invokeAndWait(() -> {
        var field = scenario.interval();
        field.setCaretPosition(0);
        scenario.focus.type('8');
        assertEquals("86", field.getText());
        if (movedAway) scenario.focus.grant(elsewhere);
      });
      scenario.write(write, 6L);
      SwingUtilities.invokeAndWait(scenario.focus::deliver);
      var written = edt(scenario::interval);
      scenario.changeGroup();
      SwingUtilities.invokeAndWait(scenario.focus::deliver);
      SwingUtilities.invokeAndWait(() -> {
        var field = scenario.interval();
        assertNotSame(written, field);
        assertSame(movedAway ? elsewhere : field, scenario.focus.getFocusOwner());
        assertEquals("86", field.getText());
        assertEquals(1, field.getCaretPosition());
        assertNull(field.getSelectedText());
      });
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @Test
  void undoingANewerOverrideKeepsItsValueFromSavingOnBlur(@TempDir Path site) throws Exception {
    var scenario = openOverride(site);
    try {
      scenario.write(scenario.chooseOverride(), 6L);
      SwingUtilities.invokeAndWait(scenario.focus::deliver);
      var original = edt(scenario::interval);
      SwingUtilities.invokeAndWait(() -> {
        scenario.focus.type('8');
        original.postActionEvent();
      });
      var saved = scenario.write(scenario.awaitWrite(), 8L);
      scenario.assertInterval("8", 2);
      assertSame(original, edt(scenario::interval), "A compatible reply keeps the edited field");

      assertTrue(saved.undo().isEmpty());
      scenario.assertDesign(6L);
      scenario.refreshInterval(6L);
      SwingUtilities.invokeAndWait(scenario.focus::deliver);
      var restored = edt(scenario::interval);
      var source = edt(RSyntaxTextArea::new);
      SwingUtilities.invokeAndWait(() -> {
        assertSame(restored, scenario.focus.getFocusOwner());
        scenario.focus.grant(source);
      });
      scenario.assertInterval("6", 2);

      assertTrue(saved.redo().isEmpty());
      scenario.assertDesign(8L);
      scenario.refreshInterval(8L);
      scenario.assertInterval("8", 2);
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @Test
  void redoingThePickerWriteDoesNotCarryAnInheritedDraft(@TempDir Path site) throws Exception {
    var scenario = openOverride(site);
    try {
      var saved = scenario.write(scenario.chooseOverride(), 6L);
      SwingUtilities.invokeAndWait(scenario.focus::deliver);
      assertTrue(saved.undo().isEmpty());
      scenario.refreshInterval(null);
      SwingUtilities.invokeAndWait(() -> {
        scenario.focus.deliver();
        var field = scenario.interval();
        assertSame(field, scenario.focus.getFocusOwner());
        field.selectAll();
        scenario.focus.type('8');
        assertEquals("8", field.getText());
      });

      assertTrue(saved.redo().isEmpty());
      scenario.refreshInterval(6L);
      SwingUtilities.invokeAndWait(() -> {
        scenario.focus.deliver();
        scenario.focus.grant(new RSyntaxTextArea());
      });
      scenario.assertInterval("6", 1);
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Navigation.class)
  void delayedResetReturnsFocusOnlyWithinTheInspector(Navigation navigation, @TempDir Path site)
      throws Exception {
    var scenario = openOverride(site);
    try {
      scenario.write(scenario.chooseOverride(), 6L);
      SwingUtilities.invokeAndWait(scenario.focus::deliver);
      var source = edt(RSyntaxTextArea::new);
      var reset = scenario.resetOverride();
      boolean movedAway = navigation == Navigation.MOVES_AWAY;
      if (movedAway) SwingUtilities.invokeAndWait(() -> scenario.focus.grant(source));
      scenario.write(reset, null);
      scenario.assertDesign(null);
      scenario.assertInterval("6", 2);
      SwingUtilities.invokeAndWait(() -> {
        if (movedAway) assertNull(scenario.focus.pending, "Reset requested focus after leaving");
        scenario.focus.deliver();
        assertSame(movedAway ? source : scenario.interval(), scenario.focus.getFocusOwner());
      });
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  private static InheritedSettingScenario openOverride(Path site) throws Exception {
    Files.writeString(site.resolve(ELEMENT.path()), "earthwork grade {\n}\n");
    return edt(() -> new InheritedSettingScenario(site, true));
  }

  private record PendingWrite(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {}

  private record FocusObservation(Component component, int focusListeners, int mouseListeners) {
    FocusObservation(Component component) {
      this(component, component.getFocusListeners().length, component.getMouseListeners().length);
    }

    void assertReleased() {
      assertEquals(focusListeners, component.getFocusListeners().length);
      assertEquals(mouseListeners, component.getMouseListeners().length);
    }

    void assertWatching() {
      assertEquals(focusListeners + 1, component.getFocusListeners().length);
      assertEquals(mouseListeners + 1, component.getMouseListeners().length);
    }
  }

  private static final class InheritedSettingScenario {
    private final Path site;
    private final Recording channel;
    private final LinkedBlockingQueue<PendingWrite> writes = new LinkedBlockingQueue<>();
    private final ElementInspector inspector;
    private final InspectorFocus focus;
    private final JButton siteButton = new JButton("Site");
    private final FocusObservation fallbackObservation = new FocusObservation(siteButton);
    private FocusObservation searchObservation;

    InheritedSettingScenario(Path site, boolean deliverFocus) {
      this.site = site;
      StudioTheme.install(Theme.DARK);
      channel = new Recording(site);
      inspector = inspector(channel, (edit, done) -> writes.add(new PendingWrite(edit, done)));
      var root = new JRootPane();
      root.getContentPane().add(siteButton, java.awt.BorderLayout.NORTH);
      root.getContentPane().add(inspector, java.awt.BorderLayout.CENTER);
      focus = new InspectorFocus(inspector);
      if (deliverFocus) inspector.focusRequest(focus::request);
    }

    JTextField interval() {
      return (JTextField) named(inspector, "field-interval");
    }

    PendingWrite chooseOverride() throws Exception {
      return chooseOverride(false);
    }

    PendingWrite chooseWithReturn() throws Exception {
      return chooseOverride(true);
    }

    private PendingWrite chooseOverride(boolean withReturn) throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        dock(inspector);
        assertEquals("6", interval().getText());
        click(inspector, "addSetting");
        dock(inspector);
      });
      // The picker is focused on its own turn before the next input event chooses an entry.
      SwingUtilities.invokeAndWait(focus::deliver);
      SwingUtilities.invokeAndWait(() -> {
        var search = (JTextField) named(inspector, "settingSearch");
        search.setText("interval");
        searchObservation = new FocusObservation(search);
        if (withReturn) {
          focus.traverseOnRemoval(search, siteButton);
          focus.pressReturn(search);
          return;
        }
        var list = (JList<?>) named(inspector, "unsetSettings");
        var cell = list.getCellBounds(0, 0);
        clickAt(
            inspector,
            list,
            SwingUtilities.convertPoint(list, 16, cell.y + cell.height / 2, inspector));
      });
      return awaitWrite();
    }

    PendingWrite awaitWrite() throws InterruptedException {
      var write = writes.poll(5, TimeUnit.SECONDS);
      assertNotNull(write, "The Inspector submitted a design edit");
      return write;
    }

    PendingWrite resetOverride() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        var control = (ValueSource) named(inspector, "source-interval--1-null");
        for (var child : control.getComponents()) {
          if (child instanceof AbstractButton reset) {
            assertEquals("inspector.resetToSite", reset.getActionCommand());
            focus.grant(reset);
            reset.doClick(0);
            return;
          }
        }
        fail("The written setting offers Reset to site value");
      });
      return awaitWrite();
    }

    WorkspaceEditApplier.Applied write(PendingWrite write, Long interval) throws Exception {
      var outcome =
          assertInstanceOf(
              WorkspaceEditApplier.Applied.class,
              new WorkspaceEditApplier(site, path -> Optional.empty()).applyPrinted(write.edit()));
      SwingUtilities.invokeAndWait(() -> {
        publishInterval(interval);
        write.done().accept(outcome);
      });
      return outcome;
    }

    void refreshInterval(Long interval) throws Exception {
      SwingUtilities.invokeAndWait(() -> publishInterval(interval));
      // Installing the reply queues any focus request for the next turn.
      SwingUtilities.invokeAndWait(() -> {});
    }

    private void publishInterval(Long interval) {
      channel.override = interval;
      inspector.refresh();
    }

    void assertInterval(String text, int prints) throws Exception {
      SwingUtilities.invokeAndWait(() ->
          assertAll(
              () -> assertEquals(text, interval().getText()),
              () -> assertEquals(prints, channel.prints.size(), "Number of print requests")));
    }

    void changeGroup() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        channel.newGroup = true;
        inspector.refresh();
      });
      SwingUtilities.invokeAndWait(() -> {});
    }

    void replaceWrittenField(JComponent requested) throws Exception {
      var oldField =
          edt(() -> {
            focus.traverseOnRemoval(requested, siteButton);
            return new FocusObservation(requested);
          });
      changeGroup();
      SwingUtilities.invokeAndWait(() -> {
        assertNotSame(requested, interval());
        focus.grantIfMounted(requested);
        assertNull(requested.getClientProperty(FlatClientProperties.SELECT_ALL_ON_FOCUS_POLICY));
        oldField.assertReleased();
        dock(inspector);
      });
    }

    void typeAsFocusArrives() throws Exception {
      var firstKey =
          new FutureTask<Void>(
              () -> {
                var field = interval();
                assertEquals("6", field.getText());
                assertEquals("6", field.getSelectedText(), "Typing replaces the inherited value");
                assertNull(field.getClientProperty("JTextField.placeholderText"));
                assertSame(field, focus.getFocusOwner());
                focus.type('8');
                assertEquals("8", field.getText());
              },
              null);
      // The key is already queued when AWT grants focus. FlatLaf's deferred work, if any,
      // runs after it and before the next keystroke.
      SwingUtilities.invokeAndWait(() -> {
        SwingUtilities.invokeLater(focus::deliver);
        SwingUtilities.invokeLater(firstKey);
      });
      firstKey.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        focus.type('9');
        assertEquals("89", interval().getText());
      });
    }

    void assertDesign(Long interval) throws Exception {
      var setting = interval == null ? "" : "  interval = " + interval + "\n";
      assertEquals(
          "earthwork grade {\n" + setting + "}\n", Files.readString(site.resolve(ELEMENT.path())));
    }

    void assertWritten() throws Exception {
      assertDesign(6L);
      assertEquals(1, channel.prints.size());
      assertEquals("interval", channel.prints.getFirst().get("member"));
      assertEquals(6L, channel.prints.getFirst().get("value"));
    }

    void dispose() {
      inspector.dispose();
      focus.close();
    }
  }

  /// A focus request and its AWT delivery are distinct turns, even without a native window.
  private static final class InspectorFocus extends DefaultKeyboardFocusManager {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();
    private final ElementInspector inspector;
    private final CompletableFuture<JComponent> requested = new CompletableFuture<>();
    private JComponent pending;
    private Component owner;
    private Component permanentOwner;

    InspectorFocus(ElementInspector inspector) {
      this.inspector = inspector;
      setCurrentKeyboardFocusManager(this);
    }

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return permanentOwner;
    }

    void request(JComponent target) {
      pending = target;
      if ("field-interval".equals(target.getName())) requested.complete(target);
    }

    void deliver() {
      var target = pending;
      pending = null;
      grantIfMounted(target);
    }

    void grantIfMounted(JComponent target) {
      if (target != null && SwingUtilities.isDescendingFrom(target, inspector))
        grant(target, false, Cause.UNKNOWN);
    }

    void grant(Component next) {
      grant(next, false, Cause.MOUSE_EVENT);
    }

    void clearDisplacedOwner() {
      grant(null, false, Cause.CLEAR_GLOBAL_FOCUS_OWNER);
    }

    void traverseOnRemoval(Component component, Component next) {
      component.addHierarchyListener(event -> {
        if ((event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0
            && owner == component
            && !SwingUtilities.isDescendingFrom(component, inspector))
          grant(next, true, Cause.TRAVERSAL_FORWARD);
      });
    }

    private void grant(Component next, boolean temporary, Cause cause) {
      var old = owner;
      if (old == next) return;
      owner = null;
      if (!temporary) permanentOwner = null;
      if (old != null)
        redispatchEvent(old, new FocusEvent(old, FocusEvent.FOCUS_LOST, temporary, next, cause));
      owner = next;
      if (!temporary) permanentOwner = next;
      if (next != null)
        redispatchEvent(next, new FocusEvent(next, FocusEvent.FOCUS_GAINED, temporary, old, cause));
    }

    void pressReturn(JTextField field) {
      redispatchEvent(
          field, new KeyEvent(field, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n'));
    }

    void type(char key) {
      redispatchEvent(
          owner, new KeyEvent(owner, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, key));
    }

    void close() {
      grant(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }

  @Test
  void theNewShapeBecomesCurrentAndTheDockRevealsIt(@TempDir Path site) throws Exception {
    var scenario = edt(() -> new ShapeDockScenario(site));
    try {
      SwingUtilities.invokeAndWait(() -> {
        scenario.exercisePadActions();
        scenario.addAreaFromDock();
      });
      SwingUtilities.invokeAndWait(() -> dock(scenario.inspector));
      SwingUtilities.invokeAndWait(scenario::assertNewAreaCanBeRemoved);
    } finally {
      SwingUtilities.invokeAndWait(scenario.inspector::dispose);
    }
  }

  /// A drawing returns refreshed members after asking the dock to reveal the new shape.
  private static final class ShapeDockScenario implements ShapeDrawing {
    private static final ShapeId NEW_AREA = new ShapeId("areas", 11, "box");
    private final Recording channel;
    private final EarthworkFixture fixture = new EarthworkFixture(false);
    private final ElementShapes shapes = new ElementShapes();
    private final ElementInspector inspector;
    private LevelId picked;
    private ShapeId redrawn;
    private ShapeId focused;
    private ShapeId heightEdited;

    ShapeDockScenario(Path site) {
      StudioTheme.install(Theme.DARK);
      channel = new Recording(site);
      channel.members = fixture.reply();
      inspector =
          inspector(
              channel,
              (edit, done) ->
                  done.accept(new WorkspaceEditApplier.Refused("Keep the test design unchanged.")),
              this::focusShapeWithKeys);
      inspector.configureGripFocus(() -> null);
      inspector.presentationProvider(fixture);
      inspector.onMembers(reply -> {
        if (reply != null) shapes.rebuild(reply.members());
      });
      inspector.configureShapes(shapes, this);
    }

    private boolean focusShapeWithKeys(String id) {
      if (!id.equals("inspector.editWithKeys")) return false;
      focused = shapes.current().orElseThrow();
      return true;
    }

    void exercisePadActions() {
      dock(inspector);
      var pad = new ShapeId("pads", 0, "box");
      var level = new LevelId("pads", 0, "level");
      scrollTo(inspector, "field-pads-0-level");
      assertNull(
          ExtensionUiFixture.named(inspector, "shape-level-pads-0-level"),
          "A pad's level shows in its field, not again in the summary row");
      assertNull(picked);
      dock(inspector);
      assertNull(ExtensionUiFixture.named(inspector, "selection-level-pads-0-level"));
      var strip = (JComponent) named(inspector, "inspectorSelectionStrip");
      assertFalse(strip.isVisible());
      assertTrue(inspector.runAddressAction(pad, "inspector.pickLevel"));
      assertEquals(level, picked);
      dock(inspector);
      assertTrue(inspector.runAddressAction(pad, "inspector.redraw"));
      assertEquals(pad, redrawn);
      dock(inspector);
      assertTrue(inspector.runAddressAction(pad, "inspector.changeHeight"));
      assertEquals(pad, heightEdited);
      assertTrue(inspector.runAddressAction(pad, "inspector.editWithKeys"));
      assertEquals(pad, focused);
      scrollTo(inspector, "field-pads-0-level");
      dock(inspector);
      assertNotNull(named(inspector, "field-pads-0-level"));
    }

    void addAreaFromDock() {
      scrollTo(inspector, "add-areas");
      click(inspector, "add-areas");
    }

    void assertNewAreaCanBeRemoved() {
      var row = named(inspector, "shape-areas-11-box");
      var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, row);
      var bounds =
          SwingUtilities.convertRectangle(row, new Rectangle(row.getSize()), viewport.getView());
      assertTrue(
          viewport.getViewRect().contains(bounds), "The new shape has scrolled fully into view");
      assertTrue(row.isFocusable());
      assertEquals(Optional.of(NEW_AREA), shapes.current());
      click(inspector, "remove-areas-11");
      assertEquals("areas", channel.prints.getLast().get("member"));
      var value = assertInstanceOf(List.class, channel.prints.getLast().get("value"));
      assertEquals(11, value.size());
    }

    @Override
    public void add(String member) {
      assertEquals("areas", member);
      var areas = fixture.members.getFirst();
      var old = (MemberValue.RecordsValue) areas.written().orElseThrow().value();
      // The new area is beyond the visible rows, so merely selecting it cannot satisfy the test.
      var rows = new MemberValue.RecordsValue(Collections.nCopies(12, old.rows().getFirst()));
      fixture.members.set(
          0,
          new Member(
              areas.name(),
              areas.type(),
              areas.required(),
              areas.words(),
              areas.fields(),
              Optional.of(EarthworkFixture.written(rows))));
      channel.members = fixture.reply();
      inspector.revealShape(NEW_AREA);
      inspector.refresh();
    }

    @Override
    public void redraw(ShapeId id) {
      redrawn = id;
    }

    @Override
    public String pickReason(ShapeId id) {
      return null;
    }

    @Override
    public String addReason(String member) {
      return null;
    }

    @Override
    public void pickLevel(LevelId id) {
      picked = id;
    }

    @Override
    public String pickLevelReason(LevelId id) {
      return null;
    }

    @Override
    public void changeHeight(ShapeId id) {
      heightEdited = id;
    }

    @Override
    public String changeHeightReason(ShapeId id) {
      return null;
    }

    @Override
    public void addPoint(ShapeId id) {
      fail("Not a points list");
    }

    @Override
    public String addPointReason(ShapeId id) {
      return "Not a points list";
    }
  }

  @FunctionalInterface
  private interface Apply {
    void apply(
        org.assemblyengine.studio.serve.WorkspaceEdit edit,
        Consumer<WorkspaceEditApplier.Outcome> done);
  }

  private static ElementInspector inspector(Recording channel, Apply apply) {
    return inspector(channel, apply, id -> false);
  }

  private static ElementInspector inspector(
      Recording channel, Apply apply, java.util.function.Predicate<String> handleAction) {
    var fallback = new UnavailableLanguageServer();
    var lsp =
        (LanguageServer)
            java.lang.reflect.Proxy.newProxyInstance(
                InspectorRoundTwoTest.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "elements" -> List.of(ELEMENT);
                      default -> method.invoke(fallback, args);
                    });
    var selected = new ElementSelection();
    var reference = new AtomicReference<ElementInspector>();
    var panel =
        new ElementInspector(
            lsp,
            new SchematicView(),
            selected,
            new WorkspaceClient(channel),
            apply::apply,
            id -> {
              if (!handleAction.test(id)) reference.get().runFormAction(id);
            });
    reference.set(panel);
    selected.select(ELEMENT.name());
    panel.hideTitle();
    return panel;
  }

  private static JTextField setting(ElementInspector inspector) {
    return (JTextField) named(inspector, "field-bench_every");
  }

  private static <T> T edt(java.util.function.Supplier<T> work) throws Exception {
    return ExtensionUiFixture.edt(work::get);
  }

  private static Component named(ElementInspector inspector, String name) {
    var part = ExtensionUiFixture.named(inspector, name);
    assertNotNull(part, name);
    return part;
  }

  private static void dock(ElementInspector inspector) {
    inspector.setSize(420, 280);
    layout(inspector);
    layout(inspector);
  }

  private static void layout(Container parent) {
    parent.invalidate();
    parent.doLayout();
    for (var child : parent.getComponents()) {
      if (child instanceof Container container) layout(container);
    }
  }

  private static void scrollTo(ElementInspector root, String name) {
    var part = (javax.swing.JComponent) named(root, name);
    part.scrollRectToVisible(new Rectangle(part.getSize()));
    layout(root);
  }

  private static void click(ElementInspector root, String name) {
    var part = named(root, name);
    var p = SwingUtilities.convertPoint(part, part.getWidth() / 2, part.getHeight() / 2, root);
    clickAt(root, part, p);
  }

  private static void clickAt(ElementInspector root, Component part, Point p) {
    var hit = SwingUtilities.getDeepestComponentAt(root, p.x, p.y);
    assertEquals(part, hit, part.getName() + " is the visible control at this point");
    var local = SwingUtilities.convertPoint(root, p, hit);
    var events =
        hit instanceof JList<?>
            // The headless toolkit cannot run BasicListUI's native modifier lookup on press.
            ? List.of(MouseEvent.MOUSE_CLICKED)
            : List.of(
                MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED);
    for (int type : events) {
      hit.dispatchEvent(
          new MouseEvent(
              hit,
              type,
              0,
              type == MouseEvent.MOUSE_PRESSED ? MouseEvent.BUTTON1_DOWN_MASK : 0,
              local.x,
              local.y,
              1,
              false,
              MouseEvent.BUTTON1));
    }
  }

  private static void capture(ElementInspector inspector, Theme theme, String state)
      throws Exception {
    for (var size : List.of(new Dimension(420, 280), new Dimension(1540, 820))) {
      ReviewScreenshotTest.shoot(
          "inspector-site-" + state + "-" + size.width, theme, inspector, size);
    }
  }

  private static final class Recording implements ServeChannel {
    static final String REQUIRED_TEXT =
        "settings earthworks {\n  north_height = 64\n  south_grade = 1.5\n}\n";
    final Path file;
    final List<Map<String, Object>> prints = new ArrayList<>();
    boolean presentation = true;
    boolean requiresSetup;
    Long override;
    boolean newGroup;
    Object members =
        Json.parse(
            """
            {"compile":1,"snapshot":"%s","versions":{},"stale":false,
             "members":[{"name":"interval","type":"INTEGER","presence":"optional","words":null,
               "fields":null,"value":null,"range":null,"label":"Bench interval","unit":"blocks",
               "inherits":"bench_every","inheritedValue":6}]}
            """
                .formatted(SNAPSHOT));

    Recording(Path site) {
      file = site.resolve("settings.ae");
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return CompletableFuture.completedFuture(
          switch (method) {
            case "ae/workspace/members" -> memberReply();
            case "ae/workspace/settings" -> settings(Files.exists(file));
            case "ae/workspace/print" -> {
              prints.add(params);
              if ("interval".equals(params.get("member"))) yield printOverride(params.get("value"));
              yield print(params.get("value"), params.containsKey("members"));
            }
            default -> throw new AssertionError(method);
          });
    }

    private Map<String, Object> memberReply() {
      var reply = new LinkedHashMap<>(Json.object(override == null ? members : writtenOverride()));
      if (newGroup) reply.put("groups", List.of(Map.of("id", "slopes", "label", "Slopes")));
      reply.put(
          "element",
          Map.of("name", ELEMENT.name(), "kind", ELEMENT.kind(), "component", ELEMENT.component()));
      return reply;
    }

    private Object writtenOverride() {
      return Json.parse(
          """
          {"compile":1,"snapshot":"%s","versions":{},"stale":false,
           "members":[{"name":"interval","type":"INTEGER","presence":"optional","words":null,
             "fields":null,"value":%d,"range":{"start":{"line":1,"character":13},
             "end":{"line":1,"character":14}},"label":"Bench interval","unit":"blocks",
             "inherits":"bench_every","inheritedValue":6}]}
          """
              .formatted(SNAPSHOT, override));
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }

    private Object settings(boolean written) {
      if (requiresSetup) {
        return Json.parse(
            """
            {"compile":1,"snapshot":"%s","versions":{},"stale":false,
             "groups":[{"group":"earthworks","component":"earthworks","block":null,"members":[
               {"name":"north_height","type":"INTEGER","presence":"required","words":null,
                "fields":null,"value":null,"range":null,"effectiveValue":null,"valueSource":"unset",
                "label":"North height","description":"Height for the north edge.","unit":"blocks"},
               {"name":"south_grade","type":"NUMBER","presence":"required","words":null,
                "fields":null,"value":null,"range":null,"effectiveValue":null,"valueSource":"unset",
                "label":"South grade","description":"Rise for each block of run on the south edge."},
               {"name":"bench_every","type":"INTEGER","presence":"optional","words":null,
                "fields":null,"value":null,"range":null,"default":6,"effectiveValue":6,"valueSource":"default",
                "label":"Bench interval","unit":"blocks"}]}]}
            """
                .formatted(SNAPSHOT));
      }
      String block =
          written
              ? """
              {"path":"settings.ae","range":{"start":{"line":0,"character":0},"end":{"line":3,"character":0}}}
              """
              : "null";
      String range =
          written
              ? """
              {"start":{"line":1,"character":16},"end":{"line":1,"character":18}}
              """
              : "null";
      String facts =
          presentation
              ? """
              ,"label":"Bench interval","description":"Height between benches on a slope.",
              "unit":"blocks","minimum":0,"default":6,"group":"slopes"
              """
              : "";
      String headings =
          presentation ? ",\"groups\":[{\"id\":\"slopes\",\"label\":\"Slopes\"}]" : "";
      return Json.parse(
          """
          {"compile":1,"snapshot":"%s","versions":{},"stale":false,
           "groups":[{"group":"earthworks","component":"earthworks","block":%s,
            "members":[{"name":"bench_every","type":"INTEGER","presence":"optional","words":null,
             "fields":null,"value":%s,"range":%s,"effectiveValue":%d,"valueSource":"%s"%s}]%s}]}
          """
              .formatted(
                  SNAPSHOT,
                  block,
                  written ? "12" : "null",
                  range,
                  written ? 12 : 6,
                  written ? "written" : "default",
                  facts,
                  headings));
    }

    private Object printOverride(Object value) {
      var uri = file.resolveSibling(ELEMENT.path()).toUri().toString();
      var line = value == null ? "" : "  interval = " + value + "\\n";
      int lines = override == null ? 2 : 3;
      return Json.parse(
          """
          {"compile":1,"snapshot":"%s","versions":{},"stale":false,"text":%s,
           "edit":{"documentChanges":[{"textDocument":{"uri":"%s","version":null},
             "edits":[{"range":{"start":{"line":0,"character":0},"end":{"line":%d,"character":0}},
               "newText":"earthwork grade {\\n%s}\\n"}]}]}}
          """
              .formatted(
                  SNAPSHOT,
                  Json.encode(value == null ? null : value.toString()),
                  uri,
                  lines,
                  line));
    }

    private Object print(Object value, boolean batch) {
      String uri = file.toUri().toString();
      var document = new LinkedHashMap<String, Object>();
      document.put("uri", uri);
      document.put("version", null);
      var origin = Map.of("line", 0L, "character", 0L);
      boolean creating = value != null || batch;
      var end = creating ? origin : Map.of("line", 3L, "character", 0L);
      var edit =
          Map.of(
              "textDocument",
              document,
              "edits",
              List.of(
                  Map.of(
                      "range",
                      Map.of("start", origin, "end", end),
                      "newText",
                      batch
                          ? REQUIRED_TEXT
                          : creating
                              ? "settings earthworks {\n  bench_every = 12\n}\n"
                              : "settings earthworks {\n}\n")));
      var result = new LinkedHashMap<String, Object>();
      result.put("compile", 1L);
      result.put("snapshot", SNAPSHOT);
      result.put("versions", Map.of());
      result.put("stale", false);
      result.put("text", value != null ? "12" : null);
      result.put(
          "edit",
          Map.of(
              "documentChanges",
              creating ? List.of(Map.of("kind", "create", "uri", uri), edit) : List.of(edit)));
      return result;
    }
  }
}
