package org.assemblyengine.studio.workspace.command;

import java.util.List;
import java.util.stream.Collectors;
import org.assemblyengine.studio.artifacts.ReceiptInspection.RecordedStatus;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Receipt;
import org.assemblyengine.studio.cli.StagePresentation;

/// The plan picker describes saved evidence across the site's local receipt store. Its text makes
/// no claim about the selected server, the ownership index, or the current world.
public record PlanPickerLabel(
    String id, String date, String inputs, String compactInputs, Receipts receipts) {

  String summary(String shownId) {
    return shownId + " · " + receipts.state();
  }

  public String description() {
    var provenance = inputs.isEmpty() ? date : date + "\n" + inputs;
    return "Plan " + id + "\n" + provenance + "\n" + receipts.detail();
  }

  public record Receipts(String state, String detail) {
    private static final String NO_APPLY_RECEIPT = "No local Apply receipt";

    static Receipts read(ReceiptStoreInspection.Result store, List<Receipt> receipts) {
      return switch (store.status()) {
        case ABSENT -> new Receipts(NO_APPLY_RECEIPT, "This site has no local receipts.");
        case RECORDED -> recorded(receipts);
        default ->
            new Receipts("Receipt history unavailable", "Local receipt history: " + store.reason());
      };
    }

    private static Receipts recorded(List<Receipt> receipts) {
      if (receipts.isEmpty())
        return new Receipts(NO_APPLY_RECEIPT, "No local receipts for this plan on any server.");
      var reversed =
          receipts.stream()
              .filter(Receipts::completedRollback)
              .map(Receipt::rollsBack)
              .collect(Collectors.toSet());
      // A completed Roll back can be published before the original Apply is marked rolled back.
      var apply =
          receipts.reversed().stream()
              .filter(r -> r.kind().equals("apply") && r.state().equals("done"))
              .filter(r -> !reversed.contains(r.id()))
              .findFirst();
      var rollback =
          receipts.reversed().stream().filter(Receipts::completedRollback).findFirst().orElse(null);
      var latest = receipts.getLast();
      var shown = apply.orElse(rollback == null ? latest : rollback);
      var detail =
          new StringBuilder("Local receipt history across servers\n").append(describe(shown));
      if (rollback != null && !rollback.equals(shown))
        detail.append("\n").append(describe(rollback));
      if (!latest.equals(shown) && !latest.equals(rollback))
        detail.append("\nMost recent: ").append(describe(latest));
      return new Receipts(state(shown), detail.toString());
    }

    private static boolean completedRollback(Receipt receipt) {
      return receipt.kind().equals("rollback") && receipt.state().equals("done");
    }

    private static String state(Receipt receipt) {
      if (receipt.state().equals("done"))
        return receipt.kind().equals("apply")
            ? "Apply recorded locally"
            : "Roll back recorded locally";
      if (receipt.state().equals("prepared"))
        return PlanHistory.kindName(receipt.kind()) + " completion unrecorded";
      return ReceiptEligibility.stateLabel(new RecordedStatus(receipt.kind(), receipt.state()));
    }

    private static String describe(Receipt receipt) {
      var description = state(receipt) + " · " + receipt.id() + "\nServer: " + receipt.server();
      if (receipt.stage().isPresent())
        description += "\nStage " + StagePresentation.number(receipt.stage().getAsLong());
      if (receipt.rollsBack() != null) description += "\nApply receipt " + receipt.rollsBack();
      return description;
    }
  }
}
