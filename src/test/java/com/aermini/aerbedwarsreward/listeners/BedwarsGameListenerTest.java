package com.aermini.aerbedwarsreward.listeners;

import com.aermini.aerbedwarsreward.AerBedwarsReward;
import io.github.bedwarsrel.BedwarsRel;
import io.github.bedwarsrel.events.BedwarsGameOverEvent;
import io.github.bedwarsrel.events.BedwarsGameStartedEvent;
import io.github.bedwarsrel.events.BedwarsPlayerLeaveEvent;
import io.github.bedwarsrel.game.Game;
import io.github.bedwarsrel.game.GameManager;
import io.github.bedwarsrel.game.GameState;
import io.github.bedwarsrel.game.Team;
import me.ram.bedwarsscoreboardaddon.Main;
import me.ram.bedwarsscoreboardaddon.arena.Arena;
import me.ram.bedwarsscoreboardaddon.manager.ArenaManager;
import me.ram.bedwarsscoreboardaddon.storage.PlayerGameStorage;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.logging.Logger;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.*;

public class BedwarsGameListenerTest {
    private final Server server = mock(Server.class);
    private final BedwarsRel core = mock(BedwarsRel.class);
    private final GameManager games = mock(GameManager.class);
    private final Game game = mock(Game.class);
    private final Team winner = mock(Team.class);
    private final PlayerGameStorage stats = new PlayerGameStorage(null);
    private final List<String> commands = new ArrayList<>();
    private final Map<Field, Object> originals = new HashMap<>();
    private final YamlConfiguration config = new YamlConfiguration();
    private Player alice;
    private Player bob;

    private void replaceSingleton(Class<?> owner, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        originals.put(field, field.get(null));
        field.set(null, value);
    }

    @After
    public void restoreSingletons() throws Exception {
        for (Map.Entry<Field, Object> entry : originals.entrySet()) entry.getKey().set(null, entry.getValue());
    }

    @Before
    public void setUp() throws Exception {
        try (InputStreamReader reader = new InputStreamReader(getClass().getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            config.load(reader);
        }

        Main addon = mock(Main.class);
        ArenaManager arenas = mock(ArenaManager.class);
        Arena arena = mock(Arena.class);
        replaceSingleton(Bukkit.class, "server", server);
        replaceSingleton(BedwarsRel.class, "instance", core);
        replaceSingleton(Main.class, "instance", addon);
        when(core.getGameManager()).thenReturn(games);
        when(addon.getArenaManager()).thenReturn(arenas);
        when(arenas.getArena("arena")).thenReturn(arena);
        when(arena.getGame()).thenReturn(game);
        when(arena.getPlayerGameStorage()).thenReturn(stats);
        when(game.getState()).thenReturn(GameState.RUNNING);
        when(game.getName()).thenReturn("arena");
        when(server.dispatchCommand(any(), anyString())).thenAnswer(call -> commands.add(call.getArgument(1)));

        alice = player("Alice");
        bob = player("Bob");
        Player spectator = player("Spectator");
        when(game.isSpectator(spectator)).thenReturn(true);
        when(game.getPlayers()).thenReturn(new ArrayList<>(Arrays.asList(alice, bob, spectator)));
        when(winner.getPlayers()).thenReturn(Collections.singletonList(bob));
        // 普通击杀最多的是 Alice，只有 Bob 有最终击杀。
        for (int i = 0; i < 8; i++) stats.onKill(bob, alice, false);
        stats.onKill(alice, bob, true);
        stats.onKill(alice, bob, true);
    }

    private Player player(String name) {
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getName()).thenReturn(name);
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        Player.Spigot spigot = mock(Player.Spigot.class);
        when(player.spigot()).thenReturn(spigot);
        when(server.getPlayer(id)).thenReturn(player);
        when(games.getGameOfPlayer(player)).thenReturn(game);
        return player;
    }

    private BedwarsGameListener start(String mode) {
        config.set("mode", mode);
        AerBedwarsReward plugin = mock(AerBedwarsReward.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getPluginLogger()).thenReturn(Logger.getAnonymousLogger());
        BedwarsGameListener listener = new BedwarsGameListener(plugin);
        listener.onGameStarted(new BedwarsGameStartedEvent(game));
        return listener;
    }

    @Test
    public void rankUsesOnlyFinalKillsAndBoostsMatchedTier() {
        when(bob.hasPermission("aerbedwarsreward.vip")).thenReturn(true);
        BedwarsGameListener listener = start("rank");
        listener.onGameEnd(new BedwarsGameOverEvent(game, winner));
        assertEquals(Arrays.asList("axp Bob addxp 675", "axp Alice addxp 350"), commands);
    }

    @Test
    public void leaverIsRankedAgainstRemainingPlayersAndPaidOnlyOnce() {
        BedwarsGameListener listener = start("rank");
        listener.onPlayerLeave(new BedwarsPlayerLeaveEvent(game, alice, null));
        assertEquals(Collections.singletonList("axp Alice addxp 350"), commands);
        listener.onGameEnd(new BedwarsGameOverEvent(game, winner));
        assertEquals(Arrays.asList("axp Alice addxp 350", "axp Bob addxp 450"), commands);
    }

    @Test
    public void hytIgnoresOrdinaryKillsAndPaysLeaverWithoutMatchResult() {
        config.set("rewards.score.scores.lose.xp", 99);
        BedwarsGameListener listener = start("hyt");
        listener.onPlayerLeave(new BedwarsPlayerLeaveEvent(game, alice, null));
        assertEquals(Arrays.asList("axp Alice addxp 50", "rme add Alice bal 10"), commands);
        listener.onGameEnd(new BedwarsGameOverEvent(game, winner));
        listener.onGameEnd(new BedwarsGameOverEvent(game, winner));
        assertEquals(Arrays.asList("axp Alice addxp 50", "rme add Alice bal 10",
                "axp Bob addxp 150", "rme add Bob bal 30"), commands);
    }

    @Test
    public void hytAddsOutcomeAndRecordThenUsesHighestPermissionOnce() {
        config.set("rewards.score.scores.bed-destory.bal", 2);
        config.set("rewards.score.scores.die.xp", -5);
        config.set("rewards.score.scores.win.xp", 20);
        config.set("rewards.score.scores.record.xp", 10);
        config.set("rewards.score.scores.lose.bal", 3);
        config.set("rank-boost.svip+", 2);
        when(bob.hasPermission("aerbedwarsreward.vip")).thenReturn(true);
        when(bob.hasPermission("aerbedwarsreward.svip+")).thenReturn(true);
        stats.setBeds("Bob", 2);
        stats.setDies("Bob", 3);
        when(core.getBooleanConfig("store-game-records", true)).thenReturn(true);
        Team defeated = mock(Team.class);
        when(defeated.isDead(game)).thenReturn(true);
        when(game.getPlayingTeams()).thenReturn(Arrays.asList(winner, defeated));
        when(game.getLength()).thenReturn(100);
        when(game.getTimeLeft()).thenReturn(65);
        when(game.getRecord()).thenReturn(35);
        start("hyt").onGameEnd(new BedwarsGameOverEvent(game, winner));
        Collections.sort(commands);
        assertEquals(Arrays.asList("axp Alice addxp 50", "axp Bob addxp 330",
                "rme add Alice bal 13", "rme add Bob bal 68"), commands);
    }

    @Test
    public void rankRespectsBedsAndDoesNotBoostUnrelatedCommandArguments() {
        stats.setBeds("Alice", 1);
        when(alice.hasPermission("aerbedwarsreward.vip+")).thenReturn(true);
        config.set("rewards.rank.1.cmd", Arrays.asList("[CONSOLE] rme add {player} bal 5 false",
                "[CONSOLE] give {player} 35 1", "[MESSAGE] Top 1"));
        start("rank").onGameEnd(new BedwarsGameOverEvent(game, winner));
        assertEquals(Arrays.asList("rme add Alice bal 7.5 false", "give Alice 35 1", "axp Bob addxp 350"), commands);
        verify(alice).sendMessage("Top 1");
    }

    @Test
    public void hytRecognizesCorrectBedSpellingAndSkipsDisconnects() {
        when(alice.hasMetadata("bedwars:quitting")).thenReturn(true);
        config.set("rewards.score.scores.bed-destroy.bal", 0.1);
        config.set("rewards.score.scores.bed-destory.bal", 100);
        config.set("rewards.score.scores.win.xp", 25);
        config.set("rewards.score.scores.record.xp", 99);
        stats.setBeds("Bob", 3);
        BedwarsGameListener listener = start("hyt");
        listener.onPlayerLeave(new BedwarsPlayerLeaveEvent(game, alice, null));
        listener.onGameEnd(new BedwarsGameOverEvent(game, winner));
        assertEquals(Arrays.asList("axp Bob addxp 175", "rme add Bob bal 30.3"), commands);
    }

    @Test
    public void legacyTiersDoNotInheritBundledModeOrBoosts() {
        YamlConfiguration old = new YamlConfiguration();
        old.set("rewards.1.top", Arrays.asList(1, 2));
        old.set("rewards.1.cmd", Collections.singletonList("[CONSOLE] axp {player} addxp 99"));
        old.setDefaults(config);
        RewardRules rules = new RewardRules(old, Logger.getAnonymousLogger());
        assertEquals(RewardRules.Mode.RANK, rules.mode);
        assertEquals(Collections.singletonList("[CONSOLE] axp {player} addxp 99"), rules.rankCommands(1, key -> true));
    }

    @Test
    public void evaluationButtonsRemainClickableAfterSettlement() {
        Player.Spigot chat = bob.spigot();
        List<String> votes = new ArrayList<>();
        doAnswer(call -> {
            for (BaseComponent part : (BaseComponent[]) call.getRawArguments()[0]) {
                if (part.getClickEvent() != null) votes.add(part.getClickEvent().getValue());
            }
            return null;
        }).when(chat).sendMessage((BaseComponent[]) any());
        start("hyt").onGameEnd(new BedwarsGameOverEvent(game, winner));
        assertEquals(Arrays.asList("/aerbedwarsreward vote arena like", "/aerbedwarsreward vote arena medium",
                "/aerbedwarsreward vote arena dislike"), votes);
    }
}
