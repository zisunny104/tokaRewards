package dev.toka.rewards;

import dev.toka.rewards.core.*;
import dev.toka.storage.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class AddTotalsTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void addsOnceAndOnlyToExistingProfiles() throws Exception {
        UUID player = UUID.randomUUID(), unknown = UUID.randomUUID();
        var settings = new RewardSettings(ZoneId.of("Asia/Taipei"), "money", 50, 75, 1, BigDecimal.ZERO, 2, 100, true, true, 10);
        try (var service = new RewardsService(DocumentStore.open(new StoreConfig(folder.newFolder().toPath(), 1)), settings,
                Clock.fixed(Instant.parse("2026-12-25T00:00:00Z"), ZoneOffset.UTC),
                (uuid, currency, amount, operation) -> CompletableFuture.completedFuture(true), ignored -> {})) {
            service.daily(player, "Player", -1).get();
            String request = "{\"id\":\"old\",\"totals\":{\"" + player + "\":7,\"" + unknown + "\":3}}";
            assertEquals(Integer.valueOf(1), service.addTotals(request).get());
            assertEquals(Integer.valueOf(0), service.addTotals(request).get());
            var profile = service.profile(player).get();
            assertEquals(8, profile.get("total").getAsLong()); assertEquals(1, profile.get("streak").getAsInt());
            assertEquals(0, service.profile(unknown).get().get("total").getAsLong());
        }
    }
}
