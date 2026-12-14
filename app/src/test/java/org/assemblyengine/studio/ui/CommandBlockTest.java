package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CommandBlockTest {
  private static final String SHORT = "/tools/ae --json plan";
  private static final String LONG =
      "'/Engine tools/ae' --json render p-0123456789abcdef --assets '/Game assets/a'\\''b.zip' "
          + "--view iso --image change --output '/sites/neotrains east/renders/out' "
          + "--format png --width 1920 --height 1080 --background transparent --samples 64";

  private static javax.swing.JScrollPane wholeScroll(String text, int width) {
    var block = new CommandBlock("test").whole();
    block.show(text);
    block.setWidthHint(width);
    Layouts.settle(block, width);
    return (javax.swing.JScrollPane) block.area().getParent().getParent();
  }

  private static CommandBlock settled(String text, int width) {
    var block = new CommandBlock("test").withDetails("Full arguments and environment");
    block.show(text);
    block.setWidthHint(width);
    Layouts.settle(block, width);
    return block;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void growsFromOneLineToFourThenScrollsWithNoReservedLines(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      int width = DialogScaffold.Width.COMPACT.pixels() - 2 * DialogScaffold.inset();
      var one = settled(SHORT, width);
      var many = settled(LONG + " " + LONG + " " + LONG + " " + LONG, width);
      int line = one.area().getFontMetrics(one.area().getFont()).getHeight();
      var scroll = (javax.swing.JScrollPane) one.area().getParent().getParent();
      assertEquals(line, scroll.getHeight(), "a short command is one line high");
      var manyScroll = (javax.swing.JScrollPane) many.area().getParent().getParent();
      assertEquals(
          CommandBlock.MAX_LINES * line, manyScroll.getHeight(), "a long one stops at four");
      assertTrue(many.getHeight() > one.getHeight());
      int fourLines = many.getHeight();
      var moreStill = settled(LONG.repeat(6), width);
      assertEquals(
          fourLines, moreStill.getHeight(), "past four lines it scrolls, it does not grow");
      var two = settled(LONG, width);
      assertTrue(two.getHeight() > one.getHeight() && two.getHeight() <= fourLines);
      // A block asked to show the whole of several commands grows with them, with no cap.
      var half = wholeScroll(LONG.repeat(3), width);
      var all = wholeScroll(LONG.repeat(6), width);
      assertTrue(half.getHeight() > CommandBlock.MAX_LINES * line, "past four lines");
      assertTrue(all.getHeight() > half.getHeight(), "and on past that");
      assertEquals("Exact command", exactLabel(one));
      Layouts.paint(one, "command-block-one-" + theme.id());
      Layouts.paint(many, "command-block-many-" + theme.id());
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void expandedDetailsFitAWrappingEngineNote(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      int width = DialogScaffold.Width.COMPACT.pixels() - 2 * DialogScaffold.inset();
      var note =
          Prose.small(
              "Engine: runtime-a91a3 (/opt/example/assembly-engine/build/"
                  + "runtime-a91a3/installation/assembly-engine/bin/ae)",
              "text-secondary");
      var block = new CommandBlock("test").withDetails("Full arguments and environment", note);
      block.show(SHORT);
      block.setDetails("Arguments:\n\"--json\"\n\"plan\"");
      block.setWidthHint(width);
      block.disclosure().toggle().doClick();
      Layouts.settle(block, width);
      assertTrue(note.getHeight() > note.getFontMetrics(note.getFont()).getHeight());
      assertTrue(note.getHeight() >= note.getPreferredSize().height);
      assertTrue(Layouts.in(block, block.details()).y > Layouts.in(block, note).getMaxY());
      Layouts.paint(block, "command-block-details-" + theme.id());
    });
  }

  @Test
  void disclosureSitsInsideTheBlockAndCollapsesToNothingMore() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      int width = DialogScaffold.Width.COMPACT.pixels() - 2 * DialogScaffold.inset();
      var block = settled(SHORT, width);
      int collapsed = block.getHeight();
      var plain = new CommandBlock("plain");
      plain.show(SHORT);
      plain.setWidthHint(width);
      Layouts.settle(plain, width);
      int toggle = block.disclosure().toggle().getPreferredSize().height;
      assertTrue(collapsed - plain.getHeight() <= toggle + StudioTheme.px("space-4"));
      assertFalse(block.details().isVisible() && block.disclosure().content().isVisible());
      block.setDetails("Environment:\nPATH=/usr/bin");
      block.disclosure().toggle().doClick();
      Layouts.settle(block, width);
      assertTrue(block.getHeight() > collapsed);
      assertTrue(block.details().isShowing() || block.disclosure().content().isVisible());
      assertNull(new CommandBlock("none").details());
      var chevron = block.disclosure().toggle();
      assertTrue(chevron.isSelected());
      assertNotNull(chevron.getIcon());
      assertNotNull(chevron.getSelectedIcon());
      assertNotEquals(chevron.getIcon(), chevron.getSelectedIcon());
      chevron.doClick();
      assertFalse(chevron.isSelected());
      assertFalse(block.disclosure().content().isVisible());
    });
  }

  @Test
  void copyCopiesOnlyTheExactCommandAndIsOffWithoutOne() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var copied = new java.util.concurrent.atomic.AtomicReference<String>();
      var block = new CommandBlock("copy");
      block.copier(copied::set);
      assertFalse(block.copyButton().isEnabled());
      block.show("Choose the command inputs.", "");
      assertFalse(block.copyButton().isEnabled());
      block.show("A command may still be running.\n" + SHORT, SHORT);
      assertTrue(block.copyButton().isEnabled());
      block.copyButton().doClick();
      assertEquals(SHORT, copied.get());
      assertEquals(
          "Copy exact command", block.copyButton().getAccessibleContext().getAccessibleName());
      assertEquals("copyCopy", block.copyButton().getName());
      assertEquals("copyPreview", block.area().getName());
      assertFalse(block.area().isEditable());
      assertEquals(StudioTheme.font("code-small"), block.area().getFont());
    });
  }

  @Test
  void numberedPreviewsExpandIndependentlyWithoutClippingTheFullCommand() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      int width = DialogScaffold.Width.COMPACT.pixels() - 2 * DialogScaffold.inset();
      var command = LONG.repeat(4);
      var first = settled(command, width).review("Fetch snapshot", 1, 2);
      var second = settled(command, width).review("Fetch block list", 2, 2);
      Layouts.settle(first, width);
      Layouts.settle(second, width);
      var viewport = (javax.swing.JViewport) first.area().getParent();
      int collapsed = viewport.getHeight();
      var expand = (javax.swing.JButton) find(first, "testFullCommand");
      expand.doClick();
      Layouts.settle(first, width);
      assertTrue(viewport.getHeight() > collapsed);
      assertEquals(collapsed, second.area().getParent().getHeight());
      try {
        var last = first.area().modelToView2D(command.length() - 1);
        assertNotNull(last);
        assertTrue(last.getMaxY() <= viewport.getHeight());
      } catch (javax.swing.text.BadLocationException error) {
        throw new AssertionError(error);
      }
      expand.doClick();
      Layouts.settle(first, width);
      assertEquals(collapsed, viewport.getHeight());
    });
  }

  private static java.awt.Component find(java.awt.Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof java.awt.Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static String exactLabel(CommandBlock block) {
    for (var label : labels(block))
      if ("Exact command".equals(label.getText())) return label.getText();
    return null;
  }

  private static java.util.List<javax.swing.JLabel> labels(java.awt.Container root) {
    var found = new java.util.ArrayList<javax.swing.JLabel>();
    for (var child : root.getComponents()) {
      if (child instanceof javax.swing.JLabel label) found.add(label);
      if (child instanceof java.awt.Container nested) found.addAll(labels(nested));
    }
    return found;
  }
}
