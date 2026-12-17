package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertSame;

import java.awt.Component;
import java.awt.event.FocusEvent;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JTextField;
import org.junit.jupiter.api.Test;

class FocusMemoryTest {
  private static void gain(Component control) {
    for (var listener : control.getFocusListeners())
      listener.focusGained(new FocusEvent(control, FocusEvent.FOCUS_GAINED));
  }

  private final JPanel pane = new JPanel();
  private final JTextField filter = new JTextField();
  private final JButton list = new JButton();
  private final FocusMemory memory = new FocusMemory(pane, () -> list);

  FocusMemoryTest() {
    pane.add(filter);
    pane.add(list);
    memory.track(filter, list);
  }

  @Test
  void withNothingRememberedFocusGoesToTheDefault() {
    assertSame(list, memory.target());
  }

  @Test
  void focusReturnsToWhereTheyLeftIt() {
    gain(filter);
    assertSame(filter, memory.target());
    gain(list);
    assertSame(list, memory.target());
  }

  @Test
  void aControlThatLeftTheDisabledOrHiddenPaneIsNotReturnedTo() {
    gain(filter);
    filter.setEnabled(false);
    assertSame(list, memory.target());
    filter.setEnabled(true);
    filter.setVisible(false);
    assertSame(list, memory.target());
    filter.setVisible(true);
    pane.remove(filter);
    assertSame(list, memory.target());
  }

  @Test
  void controlsMadeLaterAreRememberedThroughTheSharedListener() {
    var later = new JButton();
    pane.add(later);
    later.addFocusListener(memory.listener());
    gain(later);
    assertSame(later, memory.target());
  }
}
