package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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
}
