package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlockMoveTest {
  private static final String SITE = "site s {\n  language = 1\n}\n";

  @TempDir Path folder;

  @Test
  void theBlockGoesWholeWithItsCommentsAndLeavesNoDoubledBlankLine() throws Exception {
    var text =
        SITE
            + "\n# The east platform\ncells platform {\n  block = \"minecraft:{odd}\" # a } here\n"
            + "  box = { min = [0, 0, 0] max = [1, 1, 1] }\n}\n\ncells after {\n}\n";
    var block = BlockMove.at(text, 5, "cells");
    assertEquals(
        "# The east platform\ncells platform {\n  block = \"minecraft:{odd}\" # a } here\n"
            + "  box = { min = [0, 0, 0] max = [1, 1, 1] }\n}\n",
        block.text());
    var edit = BlockMove.plan(open("site.ae", 3L, text), block, open("p.ae", 1L, ""));
    assertEquals(SITE + "\ncells after {\n}\n", apply(text, edit, 0));
    assertEquals(block.text(), apply("", edit, 1));
  }

  @Test
  void aBlockAtTheEndWithoutALineBreakIsAddedAfterABlankLine() throws Exception {
    var text = SITE + "cells p {\n}";
    var block = BlockMove.at(text, 3, "cells");
    assertEquals("cells p {\n}\n", block.text());
    var edit = BlockMove.plan(open("site.ae", 2L, text), block, open("p.ae", 1L, "cells q {}"));
    assertEquals(SITE, apply(text, edit, 0));
    assertEquals("cells q {}\n\ncells p {\n}\n", apply("cells q {}", edit, 1));
  }

  @Test
  void aBlockLastInItsFileTakesTheBlankLinesBeforeIt() throws Exception {
    var text = SITE + "\n\ncells p {\n}\n";
    var block = BlockMove.at(text, 5, "cells");
    var edit = BlockMove.plan(open("site.ae", 2L, text), block, open("p.ae", 1L, ""));
    assertEquals(SITE, apply(text, edit, 0));
  }

  @Test
  void aDestinationThatAlreadyHoldsTheBlockGetsNoSecondCopy() throws Exception {
    var text = SITE + "\ncells p {\n}\n";
    var block = BlockMove.at(text, 4, "cells");
    var saved = "cells q {}\r\n\r\ncells p {\r\n}\r\n";
    var plan = BlockMove.plan(open("site.ae", 2L, text), block, open("p.ae", 1L, saved));
    assertNull(plan.addition());
    assertEquals(SITE, apply(text, plan, 0));
    // A block that only starts inside another line is a different block.
    var nested = "cells q { cells p {\n}\n";
    assertNotNull(
        BlockMove.plan(open("site.ae", 2L, text), block, open("p.ae", 1L, nested)).addition());
  }

  @Test
  void anUnclosedBlockIsNotMoved() {
    assertNull(BlockMove.at(SITE + "cells p {\n", 3, "cells"));
    assertNull(BlockMove.at(SITE, 9, "cells"));
  }

  @Test
  void aLineThatStartsWithAnotherBlockIsNotMoved() {
    // Moving from the line's start would take the site block along.
    assertNull(BlockMove.at("site s {} cells p {\n}\n", 0, "cells"));
    assertNull(BlockMove.at(SITE + "cells p {\n}\n", 3, "plinth"));
  }

  @Test
  void aFindingFromAnEarlierCheckMovesNothing() {
    var text = SITE + "cells p {\n}\n";
    var finding = finding(3);
    assertNull(BlockMove.refusal(false, List.of(finding), finding, text));
    // A check is in flight, so the finding may be of the text before the last edit.
    assertTrue(BlockMove.refusal(true, List.of(finding), finding, text).contains("changed"));
    // The engine no longer reports it.
    assertTrue(BlockMove.refusal(false, List.of(), finding, text).contains("changed"));
    // It is still reported, but its line is now something else.
    var moved = SITE + "\ncells p {\n}\n";
    assertTrue(BlockMove.refusal(false, List.of(finding), finding, moved).contains("cells"));
  }

  @Test
  void aFileWithWindowsLineEndingsKeepsThem() throws Exception {
    var site = SITE.replace("\n", "\r\n");
    var text = site + "\r\ncells p {\r\n}\r\n";
    var block = BlockMove.at(text, 4, "cells");
    assertEquals("cells p {\r\n}\r\n", block.text());
    var target = "cells q {\r\n}\r\n";
    var edit = BlockMove.plan(open("site.ae", 2L, text), block, open("p.ae", 1L, target));
    assertEquals(site, apply(text, edit, 0));
    assertEquals(target + "\r\ncells p {\r\n}\r\n", apply(target, edit, 1));
    // A block from a file of one ending goes into a file of the other in that file's ending.
    var unix = BlockMove.plan(open("site.ae", 2L, text), block, open("p.ae", 1L, "cells q {}\n"));
    assertEquals("cells q {}\n\ncells p {\n}\n", apply("cells q {}\n", unix, 1));
  }

  @Test
  void undoPutsBothFilesBackByteForByte() throws Exception {
    var root = folder.toRealPath();
    var text = SITE.replace("\n", "\r\n") + "\r\n# east\r\ncells p {\r\n}\r\n";
    Files.writeString(root.resolve("site.ae"), text);
    Files.writeString(root.resolve("p.ae"), "");
    var buffer = new Buffer(text, 5);
    var applier =
        new WorkspaceEditApplier(
            root, file -> file.equals(Path.of("site.ae")) ? Optional.of(buffer) : Optional.empty());
    var edit =
        BlockMove.plan(
            new BlockMove.Source(root.resolve("site.ae").toUri().toString(), 5L, text),
            BlockMove.at(text, 5, "cells"),
            new BlockMove.Source(root.resolve("p.ae").toUri().toString(), null, ""));
    var added =
        assertInstanceOf(
            WorkspaceEditApplier.Applied.class, applier.apply(edit.addition()), "added");
    var removed =
        assertInstanceOf(
            WorkspaceEditApplier.Applied.class, applier.apply(edit.removal()), "removed");
    var applied = added.followedBy(removed);
    assertEquals(SITE.replace("\n", "\r\n"), buffer.text);
    assertEquals("# east\r\ncells p {\r\n}\r\n", Files.readString(root.resolve("p.ae")));

    assertEquals(Optional.empty(), applied.undo());
    assertEquals(text, buffer.text);
    assertEquals("", Files.readString(root.resolve("p.ae")));
  }

  @Test
  void aClosedFileChangedSinceItWasReadIsNotOverwritten() throws Exception {
    var root = folder.toRealPath();
    var text = SITE + "cells p {\n}\n";
    Files.writeString(root.resolve("site.ae"), text);
    Files.writeString(root.resolve("p.ae"), "");
    var applier = new WorkspaceEditApplier(root, file -> Optional.empty());
    var edit =
        BlockMove.plan(
            new BlockMove.Source(root.resolve("site.ae").toUri().toString(), null, text),
            BlockMove.at(text, 3, "cells"),
            new BlockMove.Source(root.resolve("p.ae").toUri().toString(), null, ""));
    Files.writeString(root.resolve("site.ae"), text + "# typed elsewhere\n");
    assertInstanceOf(WorkspaceEditApplier.Refused.class, applier.apply(edit.removal()));
    assertEquals(text + "# typed elsewhere\n", Files.readString(root.resolve("site.ae")));
    assertEquals("", Files.readString(root.resolve("p.ae")));
  }

  private static Diagnostic finding(int line) {
    return new Diagnostic(
        "site.ae",
        line,
        0,
        5,
        1,
        "AE2002",
        "p",
        "not_accepted",
        "`site.ae` holds only the site block, so a `cells` block cannot be here.",
        null,
        "Move this block to a design file, such as `p.ae`.",
        "");
  }

  private static BlockMove.Source open(String file, Long version, String text) {
    return new BlockMove.Source("file:///s/" + file, version, text);
  }

  /// The text one half of a move leaves: 0 is the source's, 1 the destination's.
  private static String apply(String text, BlockMove.Plan plan, int half) throws Exception {
    var edit = half == 0 ? plan.removal() : plan.addition();
    var file = (WorkspaceEdit.FileEdit) edit.changes().getFirst();
    return WorkspaceEditApplier.proposedText(Path.of("x.ae"), text, List.copyOf(file.edits()));
  }

  /// An open tab: its text and the version the engine counts.
  private static final class Buffer implements WorkspaceEditApplier.OpenBuffer {
    String text;
    final long version;

    Buffer(String text, long version) {
      this.text = text;
      this.version = version;
    }

    @Override
    public String text() {
      return text;
    }

    @Override
    public OptionalLong version() {
      return OptionalLong.of(version);
    }

    @Override
    public boolean editable() {
      return true;
    }

    @Override
    public boolean replace(String expected, String replacement) {
      if (!text.equals(expected)) return false;
      text = replacement;
      return true;
    }
  }
}
