package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import org.assemblyengine.studio.schematic.SchematicView;
import org.junit.jupiter.api.Test;

class ActionsTest {
  private static final StudioAction.WorldEffect NONE = StudioAction.WorldEffect.NONE;

  @Test
  void registryLoadsWithUniqueValidShortcuts() {
    assertDoesNotThrow(Actions::all);
  }

  /// Three commands were all called some form of "Check", so the palette could not tell a format
  /// check from a receipt check or the reads after an Apply. Each now says what it checks.
  @Test
  void eachCheckCommandSaysWhatItChecks() {
    assertEquals("Check formatting…", Actions.get("edit.check-format").name());
    assertEquals("Check applied change against world…", Actions.get("server.check").name());
    assertEquals("Verify last operation", Actions.get("operation.verify").name());
  }

  @Test
  void previewReplacesTheSchematicPaneAndEngineSettingsReplacesConnection() {
    assertThrows(IllegalArgumentException.class, () -> Actions.get("view.schematic"));
    assertThrows(IllegalArgumentException.class, () -> Actions.get("language.connect"));
    assertEquals("Engine settings", Actions.get("engine.settings").name());
    assertEquals("Show engine output", Actions.get("engine.output").name());
    assertEquals("Restart engine", Actions.get("language.restart").name());
    assertEquals("Stop engine", Actions.get("language.disconnect").name());
    assertEquals(NONE, Actions.get("engine.settings").worldEffect());
  }

  @Test
  void showingOrHidingTakenCellsHasAKeystrokeOnEveryPlatform() {
    var action = Actions.get("slice.toggle-taken");
    assertEquals(NONE, action.worldEffect());
    assertEquals("alt meta A", action.mac());
    assertEquals("ctrl alt A", action.other());
    long sharing =
        Actions.all().stream()
            .filter(
                other -> action.mac().equals(other.mac()) || action.other().equals(other.other()))
            .count();
    assertEquals(1, sharing, "no other action uses the same keystroke");
  }

  @Test
  void toolGesturesHavePreviewOnlyActionsAndKeyboardPaths() {
    for (String id : java.util.List.of("tools.pick", "tools.range")) {
      var action = Actions.get(id);
      assertEquals(NONE, action.worldEffect());
      assertTrue(action.mac() != null && action.other() != null);
    }
    for (String id :
        java.util.List.of(
            "tools.pick-selected",
            "tools.pick-remove",
            "tools.stations",
            "tools.station-next",
            "tools.station-previous",
            "tools.station-set")) {
      assertEquals(NONE, Actions.get(id).worldEffect());
    }
  }

  @Test
  void rejectsMalformedShortcutForEitherPlatform() {
    var actions = new LinkedHashMap<String, StudioAction>();
    assertThrows(
        IllegalStateException.class,
        () ->
            Actions.register(
                actions, new StudioAction("edit.bad", "Bad", "not a key", null, null, NONE)));
    assertThrows(
        IllegalStateException.class,
        () ->
            Actions.register(
                actions, new StudioAction("edit.bad", "Bad", null, "not a key", null, NONE)));
  }

  @Test
  void rejectsDuplicateIdentityWithoutReplacingRegisteredAction() {
    var actions = new LinkedHashMap<String, StudioAction>();
    var original = new StudioAction("edit.one", "One", null, null, null, NONE);
    Actions.register(actions, original);

    assertThrows(
        IllegalStateException.class,
        () ->
            Actions.register(
                actions, new StudioAction("edit.one", "Replacement", null, null, null, NONE)));
    assertSame(original, actions.get("edit.one"));
  }

  @Test
  void rejectsShortcutCollisionOnSamePlatform() {
    var actions = new LinkedHashMap<String, StudioAction>();
    Actions.register(actions, new StudioAction("edit.one", "One", "meta A", "ctrl A", null, NONE));

    assertThrows(
        IllegalStateException.class,
        () ->
            Actions.register(
                actions, new StudioAction("edit.two", "Two", "meta A", null, null, NONE)));
    assertThrows(
        IllegalStateException.class,
        () ->
            Actions.register(
                actions, new StudioAction("edit.three", "Three", null, "ctrl A", null, NONE)));
  }

  @Test
  void allowsSameShortcutOnDifferentPlatforms() {
    var actions = new LinkedHashMap<String, StudioAction>();
    Actions.register(actions, new StudioAction("edit.one", "One", "meta A", null, null, NONE));

    assertDoesNotThrow(() ->
        Actions.register(actions, new StudioAction("edit.two", "Two", null, "meta A", null, NONE)));
  }

  @Test
  void rejectsServerShortcut() {
    var actions = new LinkedHashMap<String, StudioAction>();
    assertThrows(
        IllegalStateException.class,
        () ->
            Actions.register(
                actions, new StudioAction("server.change", "Change", "meta A", null, null, NONE)));
    assertThrows(
        IllegalStateException.class,
        () ->
            Actions.register(
                actions, new StudioAction("server.change", "Change", null, "ctrl A", null, NONE)));
  }

  @Test
  void rejectsWorldMutationShortcutOutsideServerNamespaceOnEitherPlatform() {
    var actions = new LinkedHashMap<String, StudioAction>();
    assertThrows(
        IllegalStateException.class,
        () ->
            Actions.register(
                actions,
                new StudioAction(
                    "plan.commit",
                    "Commit plan",
                    "meta A",
                    null,
                    null,
                    StudioAction.WorldEffect.MUTATES_WORLD)));
    assertThrows(
        IllegalStateException.class,
        () ->
            Actions.register(
                actions,
                new StudioAction(
                    "plan.commit",
                    "Commit plan",
                    null,
                    "ctrl A",
                    null,
                    StudioAction.WorldEffect.MUTATES_WORLD)));
  }

  @Test
  void allowsWorldMutationWithoutShortcutOutsideServerNamespace() {
    var actions = new LinkedHashMap<String, StudioAction>();
    var mutation =
        new StudioAction(
            "plan.commit",
            "Commit plan",
            null,
            null,
            "ae apply {plan}",
            StudioAction.WorldEffect.MUTATES_WORLD);

    Actions.register(actions, mutation);

    assertSame(mutation, actions.get("plan.commit"));
  }

  @Test
  void requiresWorldEffectClassification() {
    assertThrows(
        NullPointerException.class,
        () -> new StudioAction("edit.one", "One", null, null, null, null));
  }

  @Test
  void onlyApplyRollbackAndAllowingAnAgentCommandAreClassifiedAsWorldMutations() {
    // An allowed agent command may be `ae apply`, so allowing one counts as a world change, and so
    // does a rule that allows later ones.
    assertEquals(
        java.util.Set.of(
            "server.settle",
            "server.apply",
            "server.rollback",
            "agent.allow",
            "agent.allow-always"),
        Actions.all().stream()
            .filter(action -> action.worldEffect() == StudioAction.WorldEffect.MUTATES_WORLD)
            .map(StudioAction::id)
            .collect(java.util.stream.Collectors.toSet()));
    assertTrue(
        Actions.all().stream()
            .filter(action -> action.worldEffect() == StudioAction.WorldEffect.MUTATES_WORLD)
            .allMatch(action -> action.mac() == null && action.other() == null));
  }

  @Test
  void previewingAJobResultHasAnIdAnAeFreeCommandAndAKey() {
    var action = Actions.get("job.preview-result");
    assertEquals("Preview job result…", action.name());
    assertEquals(NONE, action.worldEffect());
    assertEquals(null, action.command());
    assertTrue(action.keyStroke() != null, "it has a keyboard path of its own");
    assertTrue(
        Actions.all().stream()
            .filter(other -> !other.id().equals(action.id()))
            .noneMatch(other -> action.mac().equals(other.mac())),
        "no other action has its key");
  }

  @Test
  void serverFileCommandsUseThePaletteRatherThanDirectShortcuts() {
    for (var id :
        java.util.List.of("servers.add-server", "servers.edit-server", "servers.add-site")) {
      var action = Actions.get(id);
      assertEquals(NONE, action.worldEffect(), id + " changes no world");
      org.junit.jupiter.api.Assertions.assertNull(action.command(), id + " runs no ae command");
      org.junit.jupiter.api.Assertions.assertNull(action.keyStroke());
    }
    assertEquals("Add server…", Actions.get("servers.add-server").name());
    assertEquals("Edit server…", Actions.get("servers.edit-server").name());
    assertEquals("Add site to server…", Actions.get("servers.add-site").name());
  }

  @Test
  void theProposalCommandsHaveIdsAndOnlyAcceptHasAKey() {
    for (var id :
        java.util.List.of(
            "checkpoint.save",
            "proposal.review",
            "proposal.refresh",
            "proposal.accept",
            "proposal.send-back",
            "proposal.reject",
            "proposal.undo-accept")) {
      var action = Actions.get(id);
      assertEquals(NONE, action.worldEffect(), id + " changes no world");
      assertEquals(null, action.command(), id + " runs no ae command");
    }
    assertEquals("Save checkpoint", Actions.get("checkpoint.save").name());
    assertTrue(Actions.get("proposal.accept").keyStroke() != null, "accept has a key");
    // Reject discards work, so it has no default key; the palette is its keyboard path.
    assertEquals(null, Actions.get("proposal.reject").mac());
    assertEquals(null, Actions.get("proposal.reject").other());
  }

  @Test
  void framingTheSelectionAndOpeningTheShortcutListHaveKeysOnEveryPlatform() {
    // A walkthrough found both reachable only by pointer or the palette.
    assertEquals("shift meta F", Actions.get("view.show-selection").mac());
    assertEquals("ctrl alt shift F", Actions.get("view.show-selection").other());
    assertEquals("shift meta K", Actions.get("help.keymap").mac());
    assertEquals("ctrl shift K", Actions.get("help.keymap").other());
    for (String id : new String[] {"view.show-selection", "help.keymap"}) {
      var action = Actions.get(id);
      long sharing =
          Actions.all().stream()
              .filter(
                  other -> action.mac().equals(other.mac()) || action.other().equals(other.other()))
              .count();
      assertEquals(1, sharing, id + " shares its keystroke");
    }
  }

  @Test
  void thePaletteNamesEachRoleInTheWordsOfTheViewControls() {
    assertEquals(
        "Show or hide blocks taken over from the world in Top and Side",
        Actions.get("slice.toggle-adopt").name());
    for (var role : SchematicView.Role.values()) {
      assertEquals(
          "Show or hide " + role.inSentence() + " in Top and Side",
          Actions.get("slice.toggle-" + role.label()).name());
    }
  }
}
