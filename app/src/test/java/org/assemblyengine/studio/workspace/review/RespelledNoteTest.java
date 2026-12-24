package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;

class RespelledNoteTest {
  @Test
  void aNameInAnotherUnicodeFormIsSaidToBeSoSinceBothSpellingsLookTheSame() {
    assertEquals(
        " The disk stores the name of data/kits/w\u00e4ll.aekit in another Unicode form. A design"
            + " finds a kit only under its exact name.",
        ProposalHistory.respelledNote(
            Map.of("data/kits/w\u00e4ll.aekit", "data/kits/wa\u0308ll.aekit")));
  }

  @Test
  void noKitUnderAnotherSpellingSaysNothing() {
    assertEquals("", ProposalHistory.respelledNote(Map.of()));
  }
}
