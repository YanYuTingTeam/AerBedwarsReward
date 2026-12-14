package com.aermini.aerbedwarsreward.listeners;

import com.aermini.aerbedwarsreward.AerBedwarsReward;
import io.github.bedwarsrel.BedwarsRel;
import io.github.bedwarsrel.events.BedwarsGameStartedEvent;
import io.github.bedwarsrel.events.BedwarsGameOverEvent;
import io.github.bedwarsrel.events.BedwarsPlayerJoinedEvent;
import io.github.bedwarsrel.events.BedwarsPlayerLeaveEvent;
import io.github.bedwarsrel.game.Game;
import io.github.bedwarsrel.game.GameState;
import io.github.bedwarsrel.game.Team;
import me.ram.bedwarsscoreboardaddon.Main;
import me.ram.bedwarsscoreboardaddon.arena.Arena;
import me.ram.bedwarsscoreboardaddon.storage.PlayerGameStorage;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.*;

public class BedwarsGameListener implements Listener {
    private static final Map<String, Set<UUID>> votedPlayers = new HashMap<>();
    private static final Map<String, Map<UUID, String>> gamePlayers = new HashMap<>();
    private static final Set<String> processedGames = new HashSet<>();
    private static final Map<String, Set<UUID>> settledPlayers = new HashMap<>();

    private final AerBedwarsReward plugin;
    private final RewardRules rewards;

    public BedwarsGameListener(AerBedwarsReward plugin) {
        this.plugin = plugin;
        this.rewards = new RewardRules(plugin.getConfig(), plugin.getPluginLogger());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGameStarted(BedwarsGameStartedEvent event) {
        Game game = event.getGame();
        String gameName = game.getName();
        Map<UUID, String> playersMap = new HashMap<>();
        for (Player player : game.getPlayers()) {
            if (game.isSpectator(player)) continue;
            playersMap.put(player.getUniqueId(), player.getName());
        }
        gamePlayers.put(gameName, playersMap);
        settledPlayers.put(gameName, new HashSet<>());
        processedGames.remove(gameName);
        if (plugin.getConfig().getBoolean("debug", false)) {
            plugin.getPluginLogger().info("游戏开始 " + gameName + "，记录 " + playersMap.size() + " 名玩家");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoined(BedwarsPlayerJoinedEvent event) {
        Game game = event.getGame();
        Player player = event.getPlayer();
        settleOtherGames(game, player);
        if (game.getState() != GameState.RUNNING) return;
        if (game.isSpectator(player) || game.getPlayerTeam(player) == null) return;
        Map<UUID, String> immediateMap = gamePlayers.get(game.getName());
        Set<UUID> immediateSettled = settledPlayers.get(game.getName());
        if (immediateMap != null
                && (immediateSettled == null || !immediateSettled.contains(player.getUniqueId()))
                && BedwarsRel.getInstance().getGameManager().getGameOfPlayer(player) == game) {
            immediateMap.put(player.getUniqueId(), player.getName());
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (game.getState() != GameState.RUNNING) return;
            if (game.isSpectator(player)) return;
            if (game.getPlayerTeam(player) == null) return;
            if (BedwarsRel.getInstance().getGameManager().getGameOfPlayer(player) != game) return;
            Set<UUID> settled = settledPlayers.get(game.getName());
            if (settled != null && settled.contains(player.getUniqueId())) return;
            Map<UUID, String> playerDataMap = gamePlayers.get(game.getName());
            if (playerDataMap != null) {
                playerDataMap.put(player.getUniqueId(), player.getName());
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerLeave(BedwarsPlayerLeaveEvent event) {
        Game game = event.getGame();
        Player player = event.getPlayer();
        String gameName = game.getName();
        Map<UUID, String> playerDataMap = gamePlayers.get(gameName);
        if (playerDataMap == null) return;
        String removed = playerDataMap.remove(player.getUniqueId());
        if (removed == null) return;
        if (player.hasMetadata("bedwars:quitting")) return;
        if (game.isStopping() || game.isOverSet()) return;
        if (game.getState() != GameState.RUNNING || processedGames.contains(gameName)) return;
        settleLeaver(game, player, removed);
    }

    private void settleLeaver(Game game, Player player, String playerName) {
        Set<UUID> settled = settledPlayers.computeIfAbsent(game.getName(), k -> new HashSet<>());
        if (!settled.add(player.getUniqueId())) return;

        distributeRewards(game, null, player);
        if (BedwarsRel.getInstance().getGameManager().getGameOfPlayer(player) == game) {
            sendEvalMessageTo(game, player);
        }

        if (plugin.getConfig().getBoolean("debug", false)) {
            plugin.getPluginLogger().info("玩家 " + playerName + " 离开游戏 " + game.getName()
                    + "，已立即结算");
        }
    }

    private void settleOtherGames(Game currentGame, Player player) {
        for (Map.Entry<String, Map<UUID, String>> entry : new ArrayList<>(gamePlayers.entrySet())) {
            if (entry.getKey().equals(currentGame.getName())) continue;
            String playerName = entry.getValue().remove(player.getUniqueId());
            if (playerName == null) continue;
            Game oldGame = BedwarsRel.getInstance().getGameManager().getGame(entry.getKey());
            if (oldGame == null) continue;
            if (oldGame.getState() != GameState.RUNNING || processedGames.contains(entry.getKey())) continue;
            settleLeaver(oldGame, player, playerName);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameEnd(BedwarsGameOverEvent event) {
        Game game = event.getGame();
        String gameName = game.getName();
        if (!processedGames.add(gameName)) return;

        if (plugin.getConfig().getBoolean("debug", false)) {
            plugin.getPluginLogger().info("游戏结束: " + gameName);
        }
        distributeRewards(game, event.getWinner(), null);
        sendEvalMessage(game);
        gamePlayers.remove(gameName);
        settledPlayers.remove(gameName);
    }

    private void distributeRewards(Game game, Team winner, Player leaver) {
        if (rewards.mode == RewardRules.Mode.DISABLED) return;
        List<Player> players = new ArrayList<>();
        // 离场者已经移出快照。只有排名模式需要把其他玩家一起纳入比较。
        if (leaver == null || rewards.mode == RewardRules.Mode.RANK) {
            for (UUID id : gamePlayers.getOrDefault(game.getName(), Collections.emptyMap()).keySet()) {
                Player player = Bukkit.getPlayer(id);
                if (player != null && player.isOnline()
                        && BedwarsRel.getInstance().getGameManager().getGameOfPlayer(player) == game) {
                    players.add(player);
                }
            }
        }
        if (leaver != null) players.add(leaver);
        if (players.isEmpty()) return;

        Arena arena = Main.getInstance().getArenaManager().getArena(game.getName());
        PlayerGameStorage storage = arena != null && arena.getGame() == game ? arena.getPlayerGameStorage() : null;
        if (storage == null) {
            plugin.getPluginLogger().warning("游戏 " + game.getName() + " 缺少本局统计，最终击杀、死亡和拆床按 0 计算");
        }
        if (rewards.mode == RewardRules.Mode.RANK) {
            distributeRankRewards(players, storage, leaver);
        } else {
            distributeScoreRewards(game, players, storage, winner);
        }
    }

    private void distributeRankRewards(List<Player> players, PlayerGameStorage storage, Player leaver) {
        Map<Player, Integer> scores = new HashMap<>();
        for (Player player : players) {
            String name = player.getName();
            scores.put(player, storage == null ? 0 : rewards.rankScore(storage.getFinalKills(name), storage.getBeds(name)));
        }
        players.sort(Comparator.<Player>comparingInt(scores::get).reversed()
                .thenComparing(Player::getName, String.CASE_INSENSITIVE_ORDER));

        for (int i = 0; i < players.size(); i++) {
            Player player = players.get(i);
            if (leaver != null && player != leaver) continue;
            int rank = i + 1;
            if (plugin.getConfig().getBoolean("debug", false)) {
                plugin.getPluginLogger().info("第 " + rank + " 名: " + player.getName() + " - " + scores.get(player) + " 分");
            }
            executeCommands(player, rewards.rankCommands(rank, player::hasPermission));
        }
    }

    private void distributeScoreRewards(Game game, List<Player> players, PlayerGameStorage storage, Team winner) {
        boolean record = winner != null && rewards.hasRecordReward() && isRecord(game);
        List<Player> winners = winner == null ? Collections.emptyList() : winner.getPlayers();
        for (Player player : players) {
            String name = player.getName();
            int finalKills = storage == null ? 0 : storage.getFinalKills(name);
            int deaths = storage == null ? 0 : storage.getDies(name);
            int beds = storage == null ? 0 : storage.getBeds(name);
            RewardRules.Result result = RewardRules.Result.UNDECIDED;
            if (winner != null) {
                if (!winners.contains(player)) result = RewardRules.Result.LOSS;
                else result = record ? RewardRules.Result.RECORD_WIN : RewardRules.Result.WIN;
            }
            List<String> commands = rewards.scoreCommands(finalKills, deaths, beds, result, player::hasPermission);
            if (plugin.getConfig().getBoolean("debug", false)) {
                plugin.getPluginLogger().info("玩家 " + name + " 最终击杀=" + finalKills + ", 死亡=" + deaths
                        + ", 拆床=" + beds + ", 结果=" + result + ", 奖励=" + commands);
            }
            executeCommands(player, commands);
        }
    }

    // BedwarsRel 在 GameOver 事件返回后才更新纪录，判定与 GameCycle.storeRecords 保持一致。
    private boolean isRecord(Game game) {
        return BedwarsRel.getInstance().getBooleanConfig("store-game-records", true)
                && game.getLength() - game.getTimeLeft() <= game.getRecord()
                && game.getPlayingTeams().stream().anyMatch(team -> team.isDead(game));
    }

    private void sendEvalMessage(Game game) {
        if (!plugin.getConfig().contains("eval")) return;
        String gameName = game.getName();
        Map<UUID, String> playerDataMap = gamePlayers.getOrDefault(gameName, new HashMap<>());
        for (Map.Entry<UUID, String> entry : playerDataMap.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null || !player.isOnline()) continue;
            // 跨局玩家连 votedMessage 也不能收，须在投票分支前拦截
            if (BedwarsRel.getInstance().getGameManager().getGameOfPlayer(player) != game) continue;
            sendEvalMessageTo(game, player);
        }
    }

    private void sendEvalMessageTo(Game game, Player player) {
        if (!plugin.getConfig().contains("eval")) return;
        String gameName = game.getName();
        if (!votedPlayers.containsKey(gameName)) votedPlayers.put(gameName, new HashSet<>());
        List<String> rawMessages = plugin.getConfig().getStringList("eval.raw");
        Map<String, Map<String, Object>> buttonsConfig = new HashMap<>();
        ConfigurationSection buttonsSection = plugin.getConfig().getConfigurationSection("eval.buttons");
        if (buttonsSection != null) {
            for (String buttonKey : buttonsSection.getKeys(false)) {
                buttonsConfig.put(buttonKey, buttonsSection.getConfigurationSection(buttonKey).getValues(false));
            }
        }
        String votedMessage = plugin.getConfig().getString("eval.voted");
        if (votedPlayers.get(gameName).contains(player.getUniqueId())) {
            sendMessage(player, new BaseComponent[]{new TextComponent(ChatColor.translateAlternateColorCodes('&', votedMessage))});
            return;
        }
        BaseComponent[] message = buildEvalMessage(rawMessages, buttonsConfig, player, game, gameName);
        sendMessage(player, message);
    }

    private void sendMessage(Player player, BaseComponent[] message) {
        try {
            player.spigot().sendMessage(message);
        } catch (Exception e) {
            plugin.getPluginLogger().warning("发送点评消息失败: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private BaseComponent[] buildEvalMessage(List<String> rawMessages, Map<String, Map<String, Object>> buttonsConfig,
                                              Player player, Game game, String gameName) {
        List<BaseComponent> components = new ArrayList<>();
        for (int i = 0; i < rawMessages.size(); i++) {
            String line = rawMessages.get(i);
            String playerName = player.getName();
            String mapName = game.getName();
            line = line.replace("{player}", playerName).replace("{map}", mapName);
            if (line.contains("{_")) {
                processLineWithButtons(line, buttonsConfig, player, gameName, components);
            } else {
                components.add(new TextComponent(ChatColor.translateAlternateColorCodes('&', line)));
            }
            if (i < rawMessages.size() - 1) components.add(new TextComponent("\n"));
        }
        return components.toArray(new BaseComponent[0]);
    }

    private void processLineWithButtons(String line, Map<String, Map<String, Object>> buttonsConfig,
                                         Player player, String gameName, List<BaseComponent> components) {
        StringBuilder currentText = new StringBuilder();
        int i = 0;
        while (i < line.length()) {
            char c = line.charAt(i);
            if (i < line.length() - 1 && c == '{' && line.charAt(i + 1) == '_') {
                if (currentText.length() > 0) {
                    String text = currentText.toString();
                    TextComponent textComp = new TextComponent(ChatColor.translateAlternateColorCodes('&', text));
                    components.add(textComp);
                    currentText.setLength(0);
                }
                int endPos = line.indexOf('}', i);
                if (endPos != -1) {
                    String buttonName = line.substring(i + 2, endPos);
                    addButton(buttonName, buttonsConfig, player, gameName, components);
                    i = endPos + 1;
                } else {
                    currentText.append(c);
                    i++;
                }
            } else {
                currentText.append(c);
                i++;
            }
        }
        if (currentText.length() > 0) {
            String text = currentText.toString();
            TextComponent textComp = new TextComponent(ChatColor.translateAlternateColorCodes('&', text));
            components.add(textComp);
        }
    }

    @SuppressWarnings("unchecked")
    private void addButton(String buttonName, Map<String, Map<String, Object>> buttonsConfig,
                           Player player, String gameName, List<BaseComponent> components) {
        Map<String, Object> buttonConfig = buttonsConfig.get(buttonName);
        if (buttonConfig == null || !buttonConfig.containsKey("display") || !buttonConfig.containsKey("cmd")) {
            return;
        }
        String displayText = ChatColor.translateAlternateColorCodes('&', buttonConfig.get("display").toString());
        Object cmdObj = buttonConfig.get("cmd");
        List<String> commands = new ArrayList<>();
        if (cmdObj instanceof List) {
            commands.addAll((List<String>) cmdObj);
        } else if (cmdObj instanceof String) {
            commands.add((String) cmdObj);
        }
        String hoverText = ChatColor.BLUE + "点击投票";
        if (buttonConfig.containsKey("float") && buttonConfig.get("float") != null) {
            hoverText = ChatColor.translateAlternateColorCodes('&', buttonConfig.get("float").toString());
        }
        TextComponent button = new TextComponent(displayText);
        button.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                "/aerbedwarsreward vote " + gameName + " " + buttonName));
        button.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                new BaseComponent[]{new TextComponent(hoverText)}));

        components.add(button);
    }

    private static void executeCommands(Player player, List<String> commands) {
        String playerName = player.getName();
        for (String command : commands) {
            String parsedCommand = command.replace("{player}", playerName);
            if (parsedCommand.startsWith("[CONSOLE]")) {
                String consoleCmd = parsedCommand.substring("[CONSOLE]".length()).trim();
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), consoleCmd);
            } else if (parsedCommand.startsWith("[MESSAGE]")) {
                String message = parsedCommand.substring("[MESSAGE]".length()).trim();
                player.sendMessage(ChatColor.translateAlternateColorCodes('&', message));
            } else {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), parsedCommand);
            }
        }
    }

    @SuppressWarnings("unchecked")
    public static void handleVote(Player player, String gameName, String buttonName) {
        AerBedwarsReward plugin = AerBedwarsReward.getInstance();
        UUID playerId = player.getUniqueId();
        try {
            if (!votedPlayers.containsKey(gameName)) {
                String errorMsg = ChatColor.translateAlternateColorCodes('&',
                        plugin.getConfig().getString("eval.voted", "&c游戏不存在"));
                player.sendMessage(errorMsg);
                return;
            }

            if (votedPlayers.get(gameName).contains(playerId)) {
                String votedMessage = ChatColor.translateAlternateColorCodes('&',
                        plugin.getConfig().getString("eval.voted", "&b你已经投过票了"));
                player.sendMessage(votedMessage);
                return;
            }

            ConfigurationSection buttonsSection = plugin.getConfig().getConfigurationSection("eval.buttons");
            if (buttonsSection == null) {
                player.sendMessage(ChatColor.RED + "投票配置错误");
                return;
            }

            ConfigurationSection buttonSection = buttonsSection.getConfigurationSection(buttonName);
            if (buttonSection == null) {
                player.sendMessage(ChatColor.RED + "无效的投票选项: " + buttonName);
                return;
            }

            votedPlayers.get(gameName).add(playerId);
            List<String> commands = buttonSection.getStringList("cmd");

            if (!commands.isEmpty()) {
                executeCommands(player, commands);
            } else {
                player.sendMessage(ChatColor.RED + "按钮配置错误：没有命令");
            }
            
            if (plugin.getConfig().getBoolean("debug", false)) {
                plugin.getPluginLogger().info("玩家 " + player.getName() + " 在游戏 " + gameName + " 中投了 " + buttonName + " 票");
            }
        } catch (Exception e) {
            plugin.getPluginLogger().severe("处理投票时发生异常: " + e.getMessage());
            e.printStackTrace();
            player.sendMessage("投票失败");
        }
    }
}