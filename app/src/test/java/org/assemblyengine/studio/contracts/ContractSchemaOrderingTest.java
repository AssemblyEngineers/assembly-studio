package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;

class ContractSchemaOrderingTest {
  @Test
  void missingMembersAreReportedBeforeInvalidValues() {
    var schema = ContractSchema.named("serve-settings");
    var member =
        Json.object(
            Json.parse(
                """
                {"name":null,"presence":"optional","words":null,"fields":null,
                 "value":null,"range":null,"effectiveValue":null}
                """));

    assertEquals(
        "serve-settings#member:  lacks type",
        assertThrows(ContractSchema.Violation.class, () -> schema.validate(member, "member"))
            .getMessage());
    member.put("type", "INTEGER");
    assertEquals(
        "serve-settings#member:  lacks valueSource required by effectiveValue",
        assertThrows(ContractSchema.Violation.class, () -> schema.validate(member, "member"))
            .getMessage());
    member.put("valueSource", "unset");
    assertEquals(
        "serve-settings#member: /name is not of type string",
        assertThrows(ContractSchema.Violation.class, () -> schema.validate(member, "member"))
            .getMessage());
    member.put("name", "height");
    schema.validate(member, "member");
  }
}
