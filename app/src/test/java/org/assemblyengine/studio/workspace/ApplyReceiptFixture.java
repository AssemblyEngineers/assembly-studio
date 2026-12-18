package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.json.Json;

/// An index-only Apply receipt. Engine artifacts require sorted keys and no whitespace.
public record ApplyReceiptFixture(String id, String plan, String server) {
  public Path save(Path site) throws IOException {
    var directory = Files.createDirectories(site.resolve("receipts").resolve(id));
    var metadata =
        Map.of(
            "dimension",
            "minecraft:overworld",
            "kind",
            "apply",
            "plan_id",
            plan,
            "receipt_id",
            id,
            "server",
            server,
            "state",
            "done");
    return Files.writeString(
        directory.resolve("receipt.json"), Json.encode(new TreeMap<>(metadata)));
  }
}
