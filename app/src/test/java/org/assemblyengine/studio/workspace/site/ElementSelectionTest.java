package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

class ElementSelectionTest {
  @Test
  void listenersHearOnlyChanges() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var selection = new ElementSelection();
      var heard = new ArrayList<String>();
      selection.onChange(heard::add);
      selection.select("a");
      selection.select("a");
      selection.select(null);
      selection.select(null);
      assertEquals(Arrays.asList("a", null), heard);
      assertNull(selection.current());
    });
  }

  @Test
  void aRemovedListenerHearsNothingMore() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var selection = new ElementSelection();
      var heard = new ArrayList<String>();
      var remove = selection.onChange(heard::add);
      selection.select("a");
      remove.run();
      selection.select("b");
      assertEquals(List.of("a"), heard);
      assertEquals("b", selection.current());
    });
  }

  @Test
  void aDisposedSelectionIgnoresLaterChanges() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var selection = new ElementSelection();
      var heard = new ArrayList<String>();
      selection.onChange(heard::add);
      selection.select("a");
      selection.dispose();
      selection.select("b");
      assertEquals(List.of("a"), heard);
      assertNull(selection.current());
    });
  }

  @Test
  void aChangeFromAnotherThreadIsDeliveredOnTheEventThread() throws Exception {
    var selection = new ElementSelection();
    var threads = new ArrayList<Boolean>();
    selection.onChange(name -> threads.add(SwingUtilities.isEventDispatchThread()));
    selection.select("a");
    SwingUtilities.invokeAndWait(() -> {});
    assertEquals(List.of(true), threads);
    assertEquals("a", selection.current());
  }

  @Test
  void aPickIsHeardEvenWhenTheElementIsAlreadySelected() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var selection = new ElementSelection();
      var changes = new ArrayList<String>();
      var picks = new ArrayList<ElementSelection.Pick>();
      selection.onChange(changes::add);
      selection.onPick(picks::add);
      var file = Path.of("design.ae");
      selection.select("a", file, ElementSelection.Origin.FOLLOWED);
      selection.select("a", file, ElementSelection.Origin.PICKED);
      selection.select("b", null, ElementSelection.Origin.PICKED);
      assertEquals(List.of("a", "b"), changes);
      assertEquals(
          List.of(new ElementSelection.Pick("a", file), new ElementSelection.Pick("b", null)),
          picks);
    });
  }

  @Test
  void followingAndClearingAreNotPicks() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var selection = new ElementSelection();
      var picks = new ArrayList<ElementSelection.Pick>();
      selection.onPick(picks::add);
      selection.select("a");
      selection.select("b", null, ElementSelection.Origin.FOLLOWED);
      selection.select(null, null, ElementSelection.Origin.PICKED);
      assertEquals(List.of(), picks);
      assertNull(selection.current());
    });
  }
}
