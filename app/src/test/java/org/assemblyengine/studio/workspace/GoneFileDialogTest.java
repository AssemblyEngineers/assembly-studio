package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// The question about a file that is gone offers no reload.
class GoneFileDialogTest {
  @Test
  void theQuestionSaysTheFileIsGoneAndOffersOnlyToWriteIt() throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var answers = new ArrayList<Integer>();
      var dialog = DocumentDialogs.goneChoice(Path.of("data/kits/wall.aekit"), answers::add);
      var write = (JButton) ExtensionUiFixture.named(dialog, "messageOption0");
      assertEquals("Write the file again", write.getText());
      assertNull(ExtensionUiFixture.named(dialog, "messageOption1"));
      write.doClick(0);
      assertEquals(List.of(0), answers);
      return null;
    });
  }
}
