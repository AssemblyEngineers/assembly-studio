package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;

class OpeningSiteDialogTest {
  @Test
  void waitingWindowIsACompactScaffoldWithStopWaitingAlone() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var dialog = Screens.openingPanel(Path.of("/example/site"));
      assertEquals(DialogScaffold.Width.COMPACT.pixels(), dialog.getPreferredSize().width);
      assertEquals("Cancel", dialog.closeButton().getText());
      assertNull(dialog.primaryButton());
      assertSame(dialog.closeButton(), dialog.defaultButton());
      assertEquals("Studio is opening this site.", dialog.headingText());
      assertTrue(dialog.introText().getText().contains("example"));
    });
  }
}
