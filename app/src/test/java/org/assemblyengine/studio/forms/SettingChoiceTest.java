package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class SettingChoiceTest {
  private record Run(MemberForm form, List<Optional<MemberValue>> edits) {}

  private static Run open(EarthworkFixture fixture) {
    var edits = new ArrayList<Optional<MemberValue>>();
    var ref = new java.util.concurrent.atomic.AtomicReference<MemberForm>();
    var form =
        new MemberForm(
            fixture.members,
            List.of(),
            null,
            (name, value, current, done) -> {
              edits.add(value);
              done.accept(MemberForm.Submission.APPLIED);
            },
            id -> ref.get().runAction(id),
            fixture,
            null,
            null);
    ref.set(form);
    return new Run(form, edits);
  }

  private static EarthworkFixture inheriting() {
    var fixture = new EarthworkFixture(false);
    fixture.inspectorDensity();
    return fixture;
  }

  @Test
  void everyRowNamesTheOutcomeItHasWhenChosen() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var seen = new HashSet<Class<?>>();
      for (var template : inheriting().members) {
        var fixture = inheriting();
        var run = open(fixture);
        var member =
            fixture.members.stream()
                .filter(m -> m.name().equals(template.name()))
                .findFirst()
                .orElseThrow();
        var add = (javax.swing.AbstractButton) find(run.form(), "addSetting");
        if (add == null) continue;
        add.doClick();
        var search = (JTextField) find(run.form(), "settingSearch");
        if (search == null) continue;
        search.setText(fixture.member(member).label());
        @SuppressWarnings("unchecked")
        var list =
            (JList<org.assemblyengine.studio.serve.Member>) find(run.form(), "unsetSettings");
        if (list == null || list.getModel().getSize() == 0) continue;
        var listed = list.getModel().getElementAt(0);
        var choice = run.form().settingChoice(listed);
        seen.add(choice.getClass());
        var row = list.getCellRenderer().getListCellRendererComponent(list, listed, 0, true, false);
        var name = row.getAccessibleContext().getAccessibleName();
        assertTrue(name.contains(choice.label()), name + " should contain " + choice.label());
        search.getActionMap().get("ENTER").actionPerformed(null);
        assertEquals(
            choice.writesNow(), !run.edits().isEmpty(), listed.name() + " " + choice.label());
      }
      assertTrue(seen.size() >= 2, "fixture should exercise several outcomes: " + seen);
    });
  }

  private static Component find(Container root, String name) {
    for (var c : root.getComponents()) {
      if (name.equals(c.getName())) return c;
      if (c instanceof Container child) {
        var found = find(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
