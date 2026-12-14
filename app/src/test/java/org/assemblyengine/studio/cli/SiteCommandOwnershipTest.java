package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteCommandOwnershipTest {
  @TempDir Path temporary;

  @Test
  void aliasesShareLeaseAndPendingPreparationBlocksQuit() throws Exception {
    Path site = Files.createDirectory(temporary.resolve("site"));
    Path alias = Files.createSymbolicLink(temporary.resolve("alias"), site);
    var owner = new SiteCommandOwnership();
    owner.begin();
    assertFalse(owner.prepareQuit());
    Path key = owner.resolve(alias);
    var lease = owner.acquire(key);
    owner.end();
    assertNotNull(lease);
    assertTrue(owner.owns(lease, key));
    assertFalse(new SiteCommandOwnership().owns(lease, key));
    assertNull(owner.acquire(owner.resolve(site)));
    assertFalse(owner.prepareQuit());
    lease.release();
    assertFalse(owner.owns(lease, key));
    assertTrue(owner.prepareQuit());
    assertThrows(IllegalStateException.class, owner::begin);
    assertNull(owner.acquire(key));
    owner.resumeAfterQuit();
    owner.begin();
    owner.end();
  }

  @Test
  void transferDefersLeaseReleaseAndCannotBeDuplicated() throws Exception {
    var owner = new SiteCommandOwnership();
    var key = owner.resolve(temporary);
    var lease = owner.acquire(key);
    var claim = owner.claim(lease, key);
    assertThrows(IllegalArgumentException.class, () -> owner.claim(lease, key));
    lease.release();
    assertTrue(owner.owns(lease, key));
    assertNull(owner.acquire(key));
    claim.release();
    assertFalse(owner.owns(lease, key));
    var replacement = owner.acquire(key);
    claim.release();
    assertTrue(owner.owns(replacement, key));
    replacement.release();
  }

  @Test
  void failedSubmissionRestoresReservationAuthority() throws Exception {
    var owner = new SiteCommandOwnership();
    var key = owner.resolve(temporary);
    var lease = owner.acquire(key);
    var claim = owner.claim(lease, key);
    claim.restore();
    var retry = owner.claim(lease, key);
    retry.restore();
    lease.release();
    assertFalse(owner.owns(lease, key));
  }

  @Test
  void rejectsNonCanonicalResolverResults() {
    var relative = new SiteCommandOwnership(path -> Path.of("relative"));
    assertThrows(java.io.IOException.class, () -> relative.resolve(temporary));
    var unnormalized = new SiteCommandOwnership(path -> temporary.resolve("site/.."));
    assertThrows(java.io.IOException.class, () -> unnormalized.resolve(temporary));
  }

  @Test
  void leaseReleaseCannotRemoveAnotherLease() throws Exception {
    var owner = new SiteCommandOwnership();
    Path key = owner.resolve(temporary);
    var first = owner.acquire(key);
    first.release();
    var second = owner.acquire(key);
    first.release();
    assertNull(owner.acquire(key));
    second.release();
    assertNotNull(owner.acquire(key));
  }
}
