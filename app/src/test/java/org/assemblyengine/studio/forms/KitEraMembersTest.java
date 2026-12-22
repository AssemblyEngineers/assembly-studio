package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// The members replies of the first Engine that serves kits, with local names, kit files and
/// defaults that name an element or a file.
///
/// `kit-era-members.json` holds what `ae serve` of Engine 80860403 answered for two widgets of a
/// probe component: `plain_widget` sets only what is required, `written` also sets `style` and
/// `main`.
final class KitEraMembersTest {
  private static final String KIT = "probe.test:kits/plain_stone.aekit";

  @Test
  void aDefaultElementOrFileReadsAsItIsWritten() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var form = form("written");
      try {
        assertTrue(form.helpTexts().contains("Default plain_widget."), "" + form.helpTexts());
        var row = offered(form, "kit");
        assertTrue(row.endsWith(": Default " + KIT + "."), row);
      } finally {
        form.dispose();
      }
    });
  }

  // Plant: a NAME the reader calls a slot gets an editor that writes without the engine's rules.
  @Test
  void localNamesKeepTheirValuesAndAreNotOfferedToEdit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var written = form("written");
      var unwritten = form("plain_widget");
      try {
        var role = find(written, "field-role");
        assertNotNull(role);
        assertFalse(role instanceof JTextField);
        assertNotNull(find(written, "field-main"));
        assertNull(find(unwritten, "field-main"));
        assertNotNull(find(written, "field-guides-0-part"));
      } finally {
        written.dispose();
        unwritten.dispose();
      }
    });
  }

  private static MemberForm form(String element) {
    var reply = members(element);
    var form = new AtomicReference<MemberForm>();
    form.set(
        new MemberForm(
            reply.members(),
            List.of("plain_widget", "written"),
            null,
            (member, value, current, done) -> {},
            action -> form.get().runAction(action),
            MemberPresentation.from(reply),
            null,
            null));
    return form.get();
  }

  /// What the setting picker says of the unset member `name`.
  private static String offered(MemberForm form, String name) {
    ((AbstractButton) find(form, "addSetting")).doClick();
    @SuppressWarnings("unchecked")
    var list = (JList<Member>) find(form, "unsetSettings");
    for (int i = 0; i < list.getModel().getSize(); i++) {
      var member = list.getModel().getElementAt(i);
      if (!member.name().equals(name)) continue;
      var row =
          (JComponent)
              list.getCellRenderer().getListCellRendererComponent(list, member, i, false, false);
      return row.getAccessibleContext().getAccessibleName();
    }
    throw new AssertionError("The picker does not list " + name);
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static WorkspaceClient.Members members(String element) {
    final String text;
    try (var in = KitEraMembersTest.class.getResourceAsStream("kit-era-members.json")) {
      text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    var reply = Json.object(Json.parse(text)).get(element);
    var channel =
        new ServeChannel() {
          @Override
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            return CompletableFuture.completedFuture(reply);
          }

          @Override
          public boolean notify(String method, Map<String, Object> params, Object key) {
            return false;
          }

          @Override
          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return () -> {};
          }
        };
    return new WorkspaceClient(channel)
        .members("widgets.ae", new WorkspaceEdit.Position(0, 0))
        .join();
  }
}
