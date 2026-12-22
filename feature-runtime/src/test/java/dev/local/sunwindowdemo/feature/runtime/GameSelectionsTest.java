package dev.local.sunwindowdemo.feature.runtime;

import dev.local.sunwindowdemo.contracts.GameCatalog;
import dev.local.sunwindowdemo.contracts.Foreground;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class GameSelectionsTest {
    @Test public void publishesOnlyChangesAndRetainsLastKnownSelection() {
        var games = new GameSelections();
        int[] changes = {0};
        var watch = games.observeChanges(() -> changes[0]++);
        assertEquals(GameCatalog.Selection.UNKNOWN, games.selectionOf("game"));
        games.publish(Set.of("game"));
        games.publish(null);
        games.publish(Set.of("game"));
        assertEquals(GameCatalog.Selection.SELECTED, games.selectionOf("game"));
        watch.close();
        watch.close();
        games.publish(Set.of());
        assertEquals(GameCatalog.Selection.EXCLUDED, games.selectionOf("game"));
        assertEquals(1, changes[0]);
    }
    @Test public void screenshotOverlayHasDifferentRulesForEachConsumer() {
        var frame = new Foreground("game", true, "chat", true, true, false, true, false, false, 0);
        assertFalse(CompanionRuntime.suspendBarrage(frame));
        assertTrue(CompanionRuntime.suspendSuggestions(frame));
        assertTrue(CompanionRuntime.suspendGame(frame));
    }

    @Test public void optionalConsumerFailureCannotPreventOtherUpdates() {
        var games = new GameSelections();
        int[] changes = {0};
        games.observeChanges(() -> { throw new NoClassDefFoundError("unavailable"); });
        games.observeChanges(() -> changes[0]++);
        games.publish(Set.of("game"));
        games.publish(Set.of());
        assertEquals(2, changes[0]);
        assertEquals(GameCatalog.Selection.EXCLUDED, games.selectionOf("game"));
    }
}
