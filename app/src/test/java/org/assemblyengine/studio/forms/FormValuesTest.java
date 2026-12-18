package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient.ChoiceCondition;
import org.assemblyengine.studio.serve.WorkspaceClient.SettingValue;
import org.assemblyengine.studio.serve.WorkspaceClient.ValueSource;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.junit.jupiter.api.Test;

final class FormValuesTest {
  private static final MemberValue THREE = new MemberValue.IntegerValue(3);
  private static final MemberValue FIVE = new MemberValue.IntegerValue(5);
  private static final MemberValue SEVEN = new MemberValue.IntegerValue(7);

  @Test
  void aSiteDefaultFollowsTheSourceTheSiteReports() {
    var fromDefault = member("from_default", MemberType.INTEGER, null);
    var writtenElsewhere = member("written_elsewhere", MemberType.INTEGER, null);
    var written = member("written", MemberType.INTEGER, null);
    var unset = member("unset", MemberType.INTEGER, null);
    var unreported = member("unreported", MemberType.INTEGER, null);
    var members = List.of(fromDefault, writtenElsewhere, written, unset, unreported);
    var site =
        new FormValues(
            members,
            m -> presentation(m.name(), SEVEN, null, null, null),
            Map.of(
                "from_default", new SettingValue(Optional.of(THREE), ValueSource.DEFAULT),
                "written_elsewhere", new SettingValue(Optional.empty(), ValueSource.WRITTEN),
                "written", new SettingValue(Optional.of(FIVE), ValueSource.WRITTEN),
                "unset", new SettingValue(Optional.empty(), ValueSource.UNSET)));

    assertEquals(Optional.of(THREE), site.siteDefault(fromDefault));
    assertEquals(Optional.of(SEVEN), site.siteDefault(writtenElsewhere));
    assertEquals(FIVE, site.value(written));
    assertEquals(Optional.empty(), site.siteDefault(written), "A written value is no default");
    assertEquals(Optional.empty(), site.siteDefault(unset));
    assertEquals(Optional.of(SEVEN), site.siteDefault(unreported));
    assertFalse(site.visible(unset));
    assertTrue(site.visible(fromDefault));

    var element =
        new FormValues(members, m -> presentation(m.name(), SEVEN, null, null, null), null);
    assertEquals(Optional.empty(), element.siteDefault(fromDefault), "Element forms have none");
  }

  @Test
  void aConditionOnASiblingWithoutPresentationUsesItsFallbackLabel() {
    var depth = member("depth", MemberType.INTEGER, null);
    var condition = new ChoiceCondition("mode", List.of("deep"));
    var values =
        new FormValues(
            List.of(depth), m -> presentation(m.name(), null, null, condition, null), null);

    assertEquals(
        "Not used while " + MemberPresentation.fallback("mode").label() + " is unset",
        values.unusedWhen(values.p(depth)));
    assertFalse(values.applies(depth));
    assertFalse(values.visible(depth));
  }

  @Test
  void aRowsOwnLevelTakesPrecedenceOverASettingLevel() {
    var floor = new Member.Field("floor", MemberType.INTEGER, false, List.of());
    var pads =
        new Member(
            "pads",
            MemberType.RECORDS,
            false,
            List.of(),
            List.of(floor),
            Optional.of(
                EarthworkFixture.written(
                    new MemberValue.RecordsValue(List.of(Map.of("floor", THREE), Map.of())))));
    var level = member("level", MemberType.INTEGER, SEVEN);
    var y = presentation("Floor", null, "y", null, null);
    var values =
        new FormValues(
            List.of(pads, level),
            m ->
                m.name().equals("pads")
                    ? withFields(presentation("Pads", null, null, null, null), Map.of("floor", y))
                    : presentation("Level", null, "y", null, null),
            null);

    var own = values.rowLevel(pads, new ShapeId("pads", 0, null));
    assertEquals(new ShapeId("pads", 0, "floor"), own.address());
    assertEquals(THREE, own.value());
    assertEquals("Floor 3", FormValues.levelText(own));

    var unset = values.rowLevel(pads, new ShapeId("pads", 1, null));
    assertEquals(new ShapeId("pads", 1, "floor"), unset.address());
    assertEquals("Floor not set", FormValues.levelText(unset));

    var setting = values.rowLevel(pads, new ShapeId("pads", -1, null));
    assertEquals(new ShapeId("level", -1, null), setting.address());
    assertEquals(SEVEN, setting.value());
    assertNull(values.levelAt(new ShapeId("pads", 2, "floor")), "No such row");
  }

  @Test
  void removalWordingNamesWhatTheSettingReturnsTo() {
    var inherits = member("inherits", MemberType.INTEGER, FIVE);
    var withDefault = member("with_default", MemberType.INTEGER, FIVE);
    var siteDefault = member("site_default", MemberType.INTEGER, FIVE);
    var described = member("described", MemberType.INTEGER, FIVE);
    var bare = member("bare", MemberType.INTEGER, FIVE);
    MemberPresentation.Provider provider =
        m ->
            switch (m.name()) {
              case "inherits" -> inheriting("Bench interval", SEVEN);
              case "with_default" -> presentation("Width", THREE, null, null, null);
              case "described" ->
                  presentation("Batter", null, null, null, "Leaves the slope as surveyed");
              default -> presentation(m.name(), null, null, null, null);
            };
    var values =
        new FormValues(
            List.of(inherits, withDefault, siteDefault, described, bare),
            provider,
            Map.of(
                "site_default", new SettingValue(Optional.of(THREE), ValueSource.DEFAULT),
                "inherits", new SettingValue(Optional.of(FIVE), ValueSource.WRITTEN),
                "with_default", new SettingValue(Optional.of(FIVE), ValueSource.WRITTEN),
                "described", new SettingValue(Optional.of(FIVE), ValueSource.WRITTEN),
                "bare", new SettingValue(Optional.of(FIVE), ValueSource.WRITTEN)));

    assertEquals(
        "Removes this value. Bench interval then uses the site value, 7.",
        values.removalResult(inherits));
    assertEquals("Use site value", values.resetLabel(inherits));
    assertEquals(
        "Removes this value. Width then uses the default, 3.", values.removalResult(withDefault));
    assertEquals("Use default", values.resetLabel(withDefault));
    assertEquals(
        "Removes this value. site_default then uses the default, 3.",
        values.removalResult(siteDefault));
    assertEquals("Use default", values.resetLabel(siteDefault));
    assertEquals(
        "Removes this value. Leaves the slope as surveyed.", values.removalResult(described));
    assertEquals("Removes this value.", values.removalResult(bare));
    assertEquals("Remove", values.resetLabel(bare));
  }

  private static Member member(String name, MemberType type, MemberValue written) {
    return new Member(
        name,
        type,
        false,
        List.of(),
        List.of(),
        Optional.ofNullable(written).map(EarthworkFixture::written));
  }

  private static MemberPresentation presentation(
      String label,
      MemberValue defaultValue,
      String coordinate,
      ChoiceCondition appliesWhen,
      String description) {
    return new MemberPresentation(
        label,
        Optional.empty(),
        Optional.ofNullable(description),
        Optional.empty(),
        Optional.ofNullable(defaultValue),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Map.of(),
        Optional.ofNullable(coordinate),
        Optional.empty(),
        Optional.empty(),
        Optional.ofNullable(appliesWhen),
        false);
  }

  private static MemberPresentation inheriting(String label, MemberValue site) {
    var p = presentation(label, null, null, null, null);
    return new MemberPresentation(
        p.label(),
        p.singular(),
        p.description(),
        p.unit(),
        p.defaultValue(),
        p.group(),
        p.minimum(),
        p.maximum(),
        p.choices(),
        p.fields(),
        p.coordinate(),
        Optional.of("bench_interval"),
        Optional.of(site),
        p.appliesWhen(),
        p.footprint());
  }

  private static MemberPresentation withFields(
      MemberPresentation p, Map<String, MemberPresentation> fields) {
    return new MemberPresentation(
        p.label(),
        p.singular(),
        p.description(),
        p.unit(),
        p.defaultValue(),
        p.group(),
        p.minimum(),
        p.maximum(),
        p.choices(),
        fields,
        p.coordinate(),
        p.inherits(),
        p.inheritedValue(),
        p.appliesWhen(),
        p.footprint());
  }
}
