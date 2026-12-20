package org.assemblyengine.studio.workspace.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.junit.jupiter.api.Test;

class AllFindingsNavigationTest {
  @Test
  void nextAndPreviousWalkOnlyTheLiveFindingsLeftByTheCurrentFilters() throws Exception {
    var site =
        DemoSite.open(
            Path.of(System.getProperty("studio.root")).resolve("demo/sites/neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var opened = new ArrayList<Finding>();
      var findings = new AllFindings(site, new LocalCommandRuns(), opened::add, run -> {});
      var pane = findings.surface();
      var query = WorkspaceTestSupport.component(pane, JTextField.class);
      var sources = WorkspaceTestSupport.component(pane, JComboBox.class);
      var east = findings.live().getFirst();
      var yard = findings.live().getLast();

      findings.navigate(1, east);
      query.setText("APPROACH.AE");
      findings.navigate(1, yard);
      findings.navigate(-1, east);
      assertEquals(List.of(yard, east, east), opened);

      query.setText("AE7001");
      sources.setSelectedItem("Saved");
      assertFalse(findings.canNavigateFinding());
      findings.navigate(1, east);
      assertEquals(3, opened.size());

      findings.clearFilter();
      findings.navigate(-1, east);
      assertEquals(yard, opened.getLast());
    });
  }
}
