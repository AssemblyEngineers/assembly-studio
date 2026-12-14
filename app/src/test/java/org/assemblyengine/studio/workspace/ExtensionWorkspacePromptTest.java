package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class ExtensionWorkspacePromptTest {
  @Test
  void pickerUsesOnlyItsLeadAndFallsBackWhenBlank() {
    assertEquals(
        "Pick a landform.",
        ExtensionWorkspace.pickPromptLead("Pick a landform. Use the arrow keys, then Enter."));
    assertEquals("Pick an element.", ExtensionWorkspace.pickPromptLead("  "));
  }
}
