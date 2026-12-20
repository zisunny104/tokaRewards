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
import static org.mockito.Mockito.*;

public class CheckinHistoryTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private RewardSettings settings() { return new RewardSettings(ZoneId.of("Asia/Taipei"), "money", 50, 75, 1, BigDecimal.ZERO, 2, 100, true, true, 10); }

    @Test public void existingRecordsAreReadByLocalMonthWithoutScanningOrWriting() throws Exception {
        UUID player = UUID.randomUUID(), other = UUID.randomUUID();
        var path = folder.newFolder().toPath();
        try (var service = new RewardsService(DocumentStore.open(new StoreConfig(path, 1)), settings(),
                Clock.fixed(Instant.parse("2026-10-31T16:30:00Z"), ZoneOffset.UTC),
                (uuid, currency, amount, operation) -> CompletableFuture.completedFuture(false), ignored -> {})) {
            assertEquals("PENDING", service.daily(player, "Player", -1).get().status());
        }
        DocumentStore store = spy(DocumentStore.open(new StoreConfig(path, 1)));
        try (var service = new RewardsService(store, settings(), Clock.fixed(Instant.parse("2026-11-02T00:00:00Z"), ZoneOffset.UTC),
                (uuid, currency, amount, operation) -> CompletableFuture.completedFuture(true), ignored -> {})) {
            clearInvocations(store);
            var rows = service.checkins(player, YearMonth.of(2026, 11)).get();
            assertEquals(1, rows.size()); assertEquals(LocalDate.of(2026,11,1), rows.getFirst().date());
            assertEquals("PENDING", rows.getFirst().state()); assertEquals(50, rows.getFirst().amount());
            verify(store,times(30)).load(anyString()); verify(store,never()).keys(); verify(store,never()).snapshot();
            verify(store,never()).save(anyString(),any()); verify(store,never()).saveAll(anyMap());
            assertTrue(service.checkins(other, YearMonth.of(2026,11)).get().isEmpty());
            assertTrue(service.checkins(player, YearMonth.of(2026,10)).get().isEmpty());
            service.retryPending().get();
            assertEquals("PAID", service.checkins(player, YearMonth.of(2026,11)).get().getFirst().state());
            try { service.checkins(player, YearMonth.of(2026,12)).get(); fail("Future month"); }
            catch (ExecutionException expected) { assertTrue(expected.getCause() instanceof IllegalArgumentException); }
        }
    }
}