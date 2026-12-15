package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class ClosePolicyTest {
  @Test
  void aLaterOperationBlocksTheFinalQuitEvenWhenTheFilesAreUnchanged() {
    var idle = new ClosePolicy(false, false, false, false, false, false);
    assertNull(idle.closeBlock());
    assertNull(idle.quitBlock(true));
    assertEquals(ClosePolicy.Block.CHANGED, idle.quitBlock(false));
    assertEquals(
        ClosePolicy.Block.FORMAT,
        new ClosePolicy(true, false, false, false, false, false).quitBlock(true));
    assertEquals(
        ClosePolicy.Block.WORLD,
        new ClosePolicy(false, true, true, false, false, false).quitBlock(true));
    var receiving = new ClosePolicy(false, false, true, false, false, false);
    assertEquals(ClosePolicy.Block.WORLD_RESULT, receiving.closeBlock());
    assertEquals(ClosePolicy.Block.WORLD_RESULT, receiving.quitBlock(true));
    assertEquals(
        ClosePolicy.Block.SOLVE,
        new ClosePolicy(false, false, false, true, false, false).quitBlock(true));
    assertEquals(
        ClosePolicy.Block.DOCUMENT,
        new ClosePolicy(false, false, false, false, true, false).quitBlock(true));
    assertEquals(
        ClosePolicy.Block.KIT,
        new ClosePolicy(false, false, false, false, false, true).quitBlock(true));
  }
}
