package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CommandBindingsTest {
  private final CommandBindings commands = new CommandBindings();

  @Test
  void labelsAndImplementationsMustHaveExactlyOneOwner() {
    assertThrows(IllegalArgumentException.class, () -> commands.bind("test.unknown", () -> {}));
    commands.bind("file.save", () -> {});
    assertThrows(IllegalArgumentException.class, () -> commands.bind("file.save", () -> {}));
    assertThrows(IllegalStateException.class, commands::verifyCoverage);
  }

  @Test
  void anOpenMenuCannotKeepAnEarlierPermissionOrRedirectTheDestination() {
    var opened = new ArrayList<String>();
    var engine = new AtomicReference<String>();
    commands.bindPlan(
        "server.apply",
        opened::add,
        engine::get,
        (plan, reason) -> "blocked".equals(plan) ? "Blocking finding" : null);
    assertNull(commands.unavailableReason("server.apply"));
    engine.set("Engine disconnected");
    assertEquals("Engine disconnected", commands.dispatch("server.apply", "first", null));
    engine.set(null);
    assertEquals("Blocking finding", commands.dispatch("server.apply", "blocked", null));
    assertNull(commands.dispatch("server.apply", "second", null));
    assertEquals(List.of("second"), opened);
  }

  @Test
  void anApplyAndItsRollbackConsumeDifferentArtifacts() {
    var opened = new ArrayList<String>();
    commands.bindPlan("server.apply", opened::add, () -> null);
    commands.bindReceipt("server.rollback", opened::add, () -> null);
    commands.bindReceipt("server.check", opened::add, () -> null);
    assertNull(commands.dispatch("server.apply", "plan", "receipt"));
    assertNull(commands.dispatch("server.rollback", "plan", "receipt"));
    assertNull(commands.dispatch("server.check", "plan", "receipt"));
    assertEquals(List.of("plan", "receipt", "receipt"), opened);
  }

  @Test
  void aDelegatedActionRechecksItsOwnIdAtInvocation() {
    var events = new ArrayList<String>();
    commands.delegate(
        events::add,
        id -> "agent.reject".equals(id) ? null : "Keep reading",
        "agent.allow",
        "agent.reject");
    assertEquals("Keep reading", commands.dispatch("agent.allow", null, null));
    assertNull(commands.dispatch("agent.reject", null, null));
    assertEquals(List.of("agent.reject"), events);
  }
}
