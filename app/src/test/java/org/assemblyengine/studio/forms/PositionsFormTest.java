package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.ContainerOrderFocusTraversalPolicy;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.LayoutFocusTraversalPolicy;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.CoordinateField;
import org.junit.jupiter.api.Test;

final class PositionsFormTest {
  private static final String ADD = "inspector.addRow";
  private static final String REMOVE = "inspector.removeRow";
  private static final ShapeId ROUTE = new ShapeId("route", -1, null);
  private static final Point FIRST = new Point(4, -35, 4);
  private static final Point SECOND = new Point(8, 7, 4);
  private static final Point THIRD = new Point(7, 54, 8);
  private static final MemberValue.PositionsValue ROUTE_VALUE = positions(FIRST, SECOND, THIRD);
  private static final Span SITE = new Span(new Point(-50, 1, -100), new Point(50, 9, 100));

  @Test
  void coordinateEditsAndAppendKeepEachAuthoredY() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var writes = new ArrayList<MemberValue>();
      var form = form(reply(ROUTE_VALUE, true), writes, target -> {}, null);
      try {
        var first = WorkspaceTestSupport.component(form, CoordinateField.class);
        assertEquals("-50 to 50", first.axis(0).rangeText());
        assertEquals("-100 to 100", first.axis(2).rangeText());
        var y = first.axis(1).input();
        assertFalse(SwingUtilities.isDescendingFrom(y, form));
        commit(y, "5");
        assertTrue(writes.isEmpty());

        commit(input(form, 1, 'X'), "-4");
        var changedX = new Point(-4, FIRST.y(), FIRST.z());
        assertEquals(positions(changedX, SECOND, THIRD), writes.getLast());
        commit(input(form, 3, 'Z'), "80");
        var changedZ = new Point(THIRD.x(), THIRD.y(), 80);
        assertEquals(positions(changedX, SECOND, changedZ), writes.getLast());

        assertTrue(form.runAddressAction(ROUTE, ADD));
        assertEquals(positions(changedX, SECOND, changedZ, new Point(0, 0, 0)), writes.getLast());
        assertEquals(3, writes.size());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void theSameDeclarationWithoutTheFlagStillEditsY() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var writes = new ArrayList<MemberValue>();
      var form = form(reply(ROUTE_VALUE, false), writes, target -> {}, null);
      try {
        var y = input(form, 1, 'Y');
        assertTrue(y.isVisible() && y.isEnabled() && y.isEditable());
        assertEquals("Route Point 1 Y", y.getAccessibleContext().getAccessibleName());
        assertEquals("-35", y.getText());
        commit(y, "5");
        assertEquals(List.of(positions(new Point(4, 5, 4), SECOND, THIRD)), writes);
        assertEquals("from 4, -35, 4", ShapeNumbers.parts(ROUTE_VALUE).start());
        assertEquals("from 4, 4", ShapeNumbers.parts(ROUTE_VALUE, true).start());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void keyboardTraversalSkipsSourceYAndDeletionExpiresThePointTarget() throws Exception {
    withFocus(focus -> {
      var writes = new ArrayList<MemberValue>();
      var form = form(reply(ROUTE_VALUE, true), writes, focus::grant, null);
      form.setFocusCycleRoot(true);
      var host = new JPanel();
      // An invisible parent gives Swing traversal displayable controls with no screen location.
      host.setVisible(false);
      host.add(form);
      focus.cleanup =
          () -> {
            try {
              form.dispose();
            } finally {
              host.removeNotify();
            }
          };
      host.addNotify();
      var traversal = headlessTraversal();
      var x = input(form, 2, 'X');
      var z = input(form, 2, 'Z');
      var sourceY = named(form, "source-y-route-1", Prose.class);
      var remove = named(form, "remove-point-route-1", JButton.class);
      assertEquals("Y 7 in file", sourceY.getText());
      assertFalse(sourceY.isEditable());
      var accessibleY = sourceY.getAccessibleContext();
      assertEquals("Route Point 2 Y in file, 7", accessibleY.getAccessibleName());
      assertTrue(accessibleY.getAccessibleDescription().contains("X and Z"));
      assertNull(accessibleY.getAccessibleComponent().getLocationOnScreen());
      assertFalse(sourceY.isFocusable());
      assertSame(z, traversal.getComponentAfter(form, x));
      assertSame(x, traversal.getComponentBefore(form, z));
      assertSame(remove, traversal.getComponentAfter(form, z));
      assertSame(input(form, 3, 'X'), traversal.getComponentAfter(form, remove));
      assertFalse(REMOVE.equals(z.getInputMap().get(KeyStroke.getKeyStroke("DELETE"))));

      focus.grant(z);
      assertTrue(form.canRunAction(REMOVE));
      assertEquals("Remove point", form.actionName(REMOVE));
      focus.grant(remove);
      var action = remove.getInputMap().get(KeyStroke.getKeyStroke("DELETE"));
      assertEquals(REMOVE, action);
      remove.getActionMap().get(action).actionPerformed(null);

      assertFalse(form.canRunAction(REMOVE));
      remove.doClick(0);
      form.runAction(REMOVE);
      assertEquals(List.of(positions(FIRST, THIRD)), writes);
      assertEquals("Y 54 in file", named(form, "source-y-route-1", Prose.class).getText());
      focus.check =
          () ->
              assertSame(
                  named(form, "shape-route--1-null", JComponent.class), focus.getFocusOwner());
    });
  }

  @Test
  void rebuiltPathRestoresTheExactDraftAndCaretToTheSameAxis() throws Exception {
    withFocus(focus -> {
      var writes = new ArrayList<MemberValue>();
      var original = form(reply(ROUTE_VALUE, true), writes, focus::grant, null);
      try {
        draftZ(original, focus);
        var successor = form(reply(ROUTE_VALUE, true), writes, focus::grant, original);
        focus.cleanup = successor::dispose;
        var restored = input(successor, 2, 'Z');
        focus.check =
            () -> {
              assertSame(restored, focus.getFocusOwner());
              assertEquals("-004", restored.getText());
              assertEquals(4, restored.getCaret().getMark());
              assertEquals(1, restored.getCaret().getDot());
              assertEquals("4", input(successor, 1, 'Z').getText());
              assertTrue(writes.isEmpty());
            };
      } finally {
        original.dispose();
      }
    });
  }

  @Test
  void savingRestoresFocusWithinTheDeclarationThatOwnedTheInput() throws Exception {
    withFocus(focus -> {
      var reply = reply(ROUTE_VALUE, true);
      var route = reply.members().getFirst();
      var other =
          new Member(
              "guide",
              route.type(),
              route.required(),
              route.words(),
              route.fields(),
              route.written());
      var presentation = reply.presentation().get(route.name());
      var twoPaths =
          new WorkspaceClient.Members(
              reply.retained(),
              reply.element(),
              List.of(other, route),
              reply.solved(),
              Map.of(other.name(), presentation, route.name(), presentation),
              reply.groups());
      var writes = new ArrayList<MemberValue>();
      var form = form(twoPaths, writes, focus::grant, null);
      focus.cleanup = form::dispose;
      var field = input(named(form, "shape-route--1-null", JComponent.class), 2, 'Z');
      focus.grant(field);
      commit(field, "5");
      focus.check =
          () -> {
            var destination = input(named(form, "shape-route--1-null", JComponent.class), 2, 'Z');
            assertSame(destination, focus.getFocusOwner());
            assertEquals("5", destination.getText());
            assertEquals("4", input(form, 2, 'Z').getText());
            assertEquals(List.of(positions(FIRST, new Point(8, 7, 5), THIRD)), writes);
          };
    });
  }

  @Test
  void aChangedAuthoredYExpiresTheDraftAndItsPositionalActionTarget() throws Exception {
    withFocus(focus -> {
      var writes = new ArrayList<MemberValue>();
      var original = form(reply(ROUTE_VALUE, true), writes, focus::grant, null);
      try {
        draftZ(original, focus);
        var changedY = positions(FIRST, new Point(SECOND.x(), -9, SECOND.z()), THIRD);
        var successor = form(reply(changedY, true), writes, focus::grant, original);
        focus.cleanup = successor::dispose;
        assertEquals("4", input(successor, 2, 'Z').getText());
        assertEquals("Y -9 in file", named(successor, "source-y-route-1", Prose.class).getText());
        assertFalse(successor.canRunAction(REMOVE));
        successor.runAction(REMOVE);
        focus.check =
            () -> {
              assertSame(
                  named(successor, "shape-route--1-null", JComponent.class), focus.getFocusOwner());
              assertTrue(writes.isEmpty());
            };
      } finally {
        original.dispose();
      }
    });
  }

  private static void draftZ(MemberForm form, TestFocus focus) {
    var field = input(form, 2, 'Z');
    focus.grant(field);
    field.setText("-004");
    field.setCaretPosition(4);
    field.moveCaretPosition(1);
    assertTrue(form.canRunAction(REMOVE));
  }

  private static ContainerOrderFocusTraversalPolicy headlessTraversal() {
    var swing =
        new LayoutFocusTraversalPolicy() {
          @Override
          public boolean accept(Component component) {
            return super.accept(component);
          }
        };
    // Swing can check which controls accept focus without a window. Its layout sorter needs one.
    return new ContainerOrderFocusTraversalPolicy() {
      @Override
      protected boolean accept(Component component) {
        return swing.accept(component);
      }
    };
  }

  private static void commit(JTextField field, String value) {
    field.setText(value);
    field.postActionEvent();
  }

  private static JTextField input(JComponent scope, int point, char axis) {
    return named(scope, "Route Point " + point + " " + axis, JTextField.class);
  }

  private static <T extends Component> T named(JComponent root, String name, Class<T> type) {
    var found = find(root, name);
    assertNotNull(found, name);
    return type.cast(found);
  }

  private static Component find(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static MemberValue.PositionsValue positions(Point... points) {
    return new MemberValue.PositionsValue(List.of(points));
  }

  /// The future declaration is represented as the typed reply the Inspector already consumes.
  private static WorkspaceClient.Members reply(
      MemberValue.PositionsValue route, boolean footprint) {
    var member =
        new Member(
            ROUTE.member(),
            MemberType.POSITIONS,
            true,
            List.of(),
            List.of(),
            Optional.of(EarthworkFixture.written(route)));
    var facts =
        new WorkspaceClient.MemberFacts(
            Optional.of("Route"),
            Optional.of("Point"),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            List.of(),
            Map.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            footprint);
    return new WorkspaceClient.Members(
        new Retained(1, "a".repeat(64), Map.of(), false),
        new WorkspaceClient.ElementRef("walk", "trail", "example"),
        List.of(member),
        Map.of(),
        Map.of(member.name(), facts),
        List.of());
  }

  private static MemberForm form(
      WorkspaceClient.Members reply,
      List<MemberValue> writes,
      Consumer<JComponent> focus,
      MemberForm previous) {
    var installed = new AtomicReference<MemberForm>();
    var form =
        MemberForm.elementSettings(
            reply.members(),
            new MemberForm.References(List.of()),
            null,
            (member, value, current, done) -> {
              assertEquals(ROUTE.member(), member);
              assertTrue(current.getAsBoolean());
              writes.add(value.orElseThrow());
              done.accept(MemberForm.Submission.APPLIED);
            },
            action -> installed.get().runAction(action),
            MemberPresentation.from(reply),
            null,
            null,
            focus,
            new MemberForm.ElementControls(
                null, null, null, SITE, null, null, null, MemberForm.EditAvailability.ALL),
            previous);
    installed.set(form);
    return form;
  }

  private static void withFocus(Consumer<TestFocus> test) throws Exception {
    var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focus = new TestFocus();
    SwingUtilities.invokeAndWait(() -> KeyboardFocusManager.setCurrentKeyboardFocusManager(focus));
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        test.accept(focus);
      });
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(() -> focus.check.run());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        try {
          focus.cleanup.run();
        } finally {
          KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
        }
      });
    }
  }

  private static final class TestFocus extends DefaultKeyboardFocusManager {
    private Runnable check = () -> {};
    private Runnable cleanup = () -> {};

    private void grant(JComponent next) {
      var previous = getFocusOwner();
      setGlobalFocusOwner(next);
      if (previous != null)
        for (var listener : previous.getFocusListeners())
          listener.focusLost(new FocusEvent(previous, FocusEvent.FOCUS_LOST, true, next));
      for (var listener : next.getFocusListeners())
        listener.focusGained(
            new FocusEvent(
                next,
                FocusEvent.FOCUS_GAINED,
                false,
                previous,
                FocusEvent.Cause.TRAVERSAL_FORWARD));
    }
  }
}
