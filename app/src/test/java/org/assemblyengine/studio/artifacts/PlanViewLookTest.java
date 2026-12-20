package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanViewLookTest {
  private static final String PLAN = "p-0123456789abcdef";

  @TempDir Path site;

  private void views(String json) throws Exception {
    var plan = Files.createDirectories(site.resolve(".ae/plans/" + PLAN));
    Files.writeString(plan.resolve("views.json"), json);
  }

  @Test
  void topAndIsoAreTheirOwnLooks() {
    assertEquals("top", PlanViewLook.of(site, PLAN, "top"));
    assertEquals("iso", PlanViewLook.of(site, PLAN, "iso"));
  }

  @Test
  void aDeclaredViewTakesTheLookItDeclares() throws Exception {
    views(
        """
        {"views":[
          {"box":{"max":[1,1,1],"min":[0,0,0]},"look":"iso","name":"porch"},
          {"box":{"max":[1,1,1],"min":[0,0,0]},"look":"top","name":"roof"}]}
        """);
    assertEquals("top", PlanViewLook.of(site, PLAN, "roof"));
    assertEquals("iso", PlanViewLook.of(site, PLAN, "porch"));
  }

  @Test
  void anUnreadableOrMissingViewListFallsBackToIso() throws Exception {
    assertEquals("iso", PlanViewLook.of(site, PLAN, "roof"));
    views("not json");
    assertEquals("iso", PlanViewLook.of(site, PLAN, "roof"));
    views("{\"views\":[]}");
    assertEquals("iso", PlanViewLook.of(site, PLAN, "roof"));
  }
}
