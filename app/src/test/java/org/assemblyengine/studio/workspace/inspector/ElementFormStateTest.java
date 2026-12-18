package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue.IntegerValue;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementRef;
import org.assemblyengine.studio.serve.WorkspaceClient.Members;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.Binding;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.Declaration;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.FormChange;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.EditSource;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.MemberSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ElementFormStateTest {
  private static final String FILE = "decks.ae";
  private static final String SNAPSHOT = "a".repeat(64);
  private static final String NEXT_SNAPSHOT = "b".repeat(64);
  private static final Element DECK = new Element("deck", "cells", "kernel", FILE, 0, 3, null);
  private static final Declaration DECLARATION = Declaration.of(DECK, 1);

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aReplyMustNameTheSameDeclarationWithOrWithoutAPinnedSnapshot(boolean pinned) {
    var state = selectedDeck();
    var snapshot = pinned ? Optional.of(SNAPSHOT) : Optional.<String>empty();
    var read = state.beginRead(new EditSource(state.session(), 1, snapshot, Map.of(FILE, 1)));

    assertTrue(read.matches(reply(DECLARATION.element(), SNAPSHOT, 1, 8)));
    assertFalse(read.matches(reply(new ElementRef("old_deck", "cells", "kernel"), SNAPSHOT, 1, 8)));
    assertFalse(read.matches(reply(new ElementRef("deck", "structure", "kernel"), SNAPSHOT, 1, 8)));
    assertFalse(read.matches(reply(new ElementRef("deck", "cells", "example"), SNAPSHOT, 1, 8)));
    assertFalse(read.matches(reply(new ElementRef("deck", "cells", null), SNAPSHOT, 1, 8)));
    assertFalse(read.matches(reply(new ElementRef("deck", "cells", ""), SNAPSHOT, 1, 8)));
    assertEquals(!pinned, read.matches(reply(DECLARATION.element(), NEXT_SNAPSHOT, 1, 8)));
  }

  @Test
  void aRebindChecksTheFullComponentIdAndTheNewName() {
    var state = selectedDeck();
    var rebound = new Element("new_deck", "landform", "example.terrain", FILE, 0, 3, null);
    state.select(rebound.name(), Path.of(FILE));
    var declaration = Declaration.of(rebound, 1);
    state.follow(declaration);
    var read =
        state.beginRead(
            new EditSource(state.session(), 1, Optional.of(NEXT_SNAPSHOT), Map.of(FILE, 2)));

    assertTrue(read.matches(reply(declaration.element(), NEXT_SNAPSHOT, 2, 8)));
    assertFalse(read.matches(reply(declaration.element(), SNAPSHOT, 1, 8)));
    assertFalse(
        read.matches(
            reply(new ElementRef("deck", "landform", "example.terrain"), NEXT_SNAPSHOT, 2, 8)));
    assertFalse(
        read.matches(
            reply(new ElementRef("new_deck", "landform", "terrain"), NEXT_SNAPSHOT, 2, 8)));
  }

  @Test
  void aFileCanDisambiguateTheNameWhenThereIsOneDeclarationInThatFile() {
    var state = selectedDeck();
    var another = new Element("deck", "cells", "kernel", "paths.ae", 0, 3, null);
    var declarations = List.of(DECK, another);
    assertTrue(state.resolve(declarations).ambiguous());
    assertNull(state.resolve(declarations).element());

    state.select("deck", Path.of(another.path()));
    assertSame(another, state.resolve(declarations).element());
    assertNull(state.resolve(List.of(DECK)).element());

    var duplicate = new Element("deck", "cells", "kernel", another.path(), 4, 7, null);
    assertTrue(state.resolve(List.of(DECK, another, duplicate)).ambiguous());
  }

  @Test
  void aSamePositionRebindKeepsMatchingControlsButExpiresTheEarlierInput() {
    var state = selectedDeck();
    var original = binding(state, SNAPSHOT, 1, 8);
    assertEquals(FormChange.REPLACE, state.install(original, false));
    var controls = state.form();
    state.retainDraft(controls);

    assertFalse(state.follow(DECLARATION));
    var refreshed = binding(state, NEXT_SNAPSHOT, 2, 8);
    assertEquals(FormChange.KEEP, state.install(refreshed, true));
    assertSame(controls, state.form());
    assertSame(refreshed, controls.binding());
    assertFalse(state.ownsInput(controls, original));
    assertTrue(state.ownsInput(controls, refreshed));
  }

  @Test
  void aSamePositionRebindRestoresStateInNewControlsWhenTheValuesChange() {
    var state = selectedDeck();
    var original = binding(state, SNAPSHOT, 1, 8);
    state.install(original, false);
    var controls = state.form();
    state.retainDraft(controls);

    assertFalse(state.follow(DECLARATION));
    var refreshed = binding(state, NEXT_SNAPSHOT, 2, 9);
    assertEquals(FormChange.RESTORE, state.install(refreshed, false));
    assertNotSame(controls, state.form());
    assertFalse(state.owns(controls));
  }

  @Test
  void anUnusableReplyCanWithdrawThePublicationThatOwnedAnInFlightPrint() {
    var state = selectedDeck();
    var original = binding(state, SNAPSHOT, 1, 8);
    var read = state.beginRead(original.source());
    state.publish(read, original.selected());
    var input = state.publication();

    state.publish(state.beginRead(original.source()), original.selected());
    assertTrue(state.ownsInput(input));
    assertTrue(state.withdraw());
    state.publish(state.beginRead(original.source()), original.selected());
    assertFalse(state.ownsInput(input));
  }

  private static ElementFormState selectedDeck() {
    var state = new ElementFormState();
    state.select("deck", null);
    state.follow(DECLARATION);
    return state;
  }

  private static Binding binding(ElementFormState state, String snapshot, int version, long value) {
    var source = new EditSource(state.session(), 1, Optional.of(snapshot), Map.of(FILE, version));
    var members =
        new MemberSelection(
            DECLARATION.target(), reply(DECLARATION.element(), snapshot, version, value), false);
    return new Binding(members, source, null, List.of("deck"), null);
  }

  private static Members reply(ElementRef identity, String snapshot, int version, long value) {
    var written =
        new Member.Written(
            new IntegerValue(value), new Range(new Position(1, 9), new Position(1, 10)));
    var rise =
        new Member("rise", MemberType.INTEGER, true, List.of(), List.of(), Optional.of(written));
    return new Members(
        new Retained(version, snapshot, Map.of(FILE, version), false),
        identity,
        List.of(rise),
        Map.of(),
        Map.of(),
        List.of());
  }
}
