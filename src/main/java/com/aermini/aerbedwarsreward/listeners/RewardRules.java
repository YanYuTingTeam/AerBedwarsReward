package com.aermini.aerbedwarsreward.listeners;

import org.bukkit.configuration.ConfigurationSection;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class RewardRules {
    enum Mode { RANK, HYT, DISABLED }
    enum Result { UNDECIDED, LOSS, WIN, RECORD_WIN }

    // 排名奖励允许任意命令，只改写已知的经验和余额参数，避免误改物品 ID 等数字。
    private static final Pattern RANK_AMOUNT = Pattern.compile(
            "(?i)^(?:\\[CONSOLE]\\s*)?(?:axp\\s+\\{player}\\s+addxp|rme\\s+add\\s+\\{player}\\s+\\S+)"
                    + "\\s+([+-]?\\d+(?:\\.\\d+)?)(?:\\s+(?:true|false))?\\s*$");

    final Mode mode;
    private final Map<String, BigDecimal> boosts = new HashMap<>();
    private final Map<Integer, List<String>> ranks = new HashMap<>();
    private final int killPoints;
    private final int bedPoints;
    private List<String> scoreTemplates = Collections.emptyList();
    private Rates xp;
    private Rates bal;

    RewardRules(ConfigurationSection config, Logger logger) {
        killPoints = config.getInt("scores.kill", 3);
        bedPoints = config.getInt("scores.bed-destroy", 5);
        ConfigurationSection boost = section(config, "rank-boost");
        if (boost != null) {
            for (String key : boost.getKeys(false)) {
                double value = boost.getDouble(key, 1);
                if (Double.isFinite(value) && value > 0) {
                    boosts.put("aerbedwarsreward." + key, BigDecimal.valueOf(value));
                }
            }
        }

        String selected = config.getString("mode", "rank").trim();
        ConfigurationSection rewards = section(config, "rewards");
        if ("rank".equalsIgnoreCase(selected)) {
            ConfigurationSection rank = section(rewards, "rank");
            // 旧配置没有 mode，名次档位直接位于 rewards 下。
            if (rank == null && !config.isSet("mode")) rank = rewards;
            if (rank != null) loadRanks(rank);
            if (!ranks.isEmpty()) {
                mode = Mode.RANK;
                return;
            }
        } else if ("hyt".equalsIgnoreCase(selected)) {
            ConfigurationSection score = section(rewards, "score");
            ConfigurationSection rates = section(score, "scores");
            if (rates != null && score.isSet("cmd")) {
                xp = new Rates(rates, "xp");
                bal = new Rates(rates, "bal");
                scoreTemplates = score.getStringList("cmd");
                mode = Mode.HYT;
                return;
            }
        }
        mode = Mode.DISABLED;
        logger.warning("奖励模式或对应配置无效，暂停发奖，请检查 mode 和 rewards。当前 mode=" + selected);
    }

    // 不让 Bukkit 从 jar 内的默认配置补入服主未配置的奖励或权限。
    private static ConfigurationSection section(ConfigurationSection parent, String key) {
        return parent != null && parent.isSet(key) ? parent.getConfigurationSection(key) : null;
    }

    private void loadRanks(ConfigurationSection rank) {
        for (String key : rank.getKeys(false)) {
            ConfigurationSection tier = section(rank, key);
            if (tier == null || !tier.isSet("top") || !tier.isSet("cmd")) continue;
            List<String> commands = tier.getStringList("cmd");
            for (int place : new HashSet<>(tier.getIntegerList("top"))) {
                ranks.computeIfAbsent(place, k -> new ArrayList<>()).addAll(commands);
            }
        }
    }

    private BigDecimal boost(Predicate<String> hasPermission) {
        return boosts.entrySet().stream()
                .filter(entry -> hasPermission.test(entry.getKey()))
                .map(Map.Entry::getValue)
                .max(BigDecimal::compareTo)
                .orElse(BigDecimal.ONE);
    }

    int rankScore(int finalKills, int beds) {
        return finalKills * killPoints + beds * bedPoints;
    }

    List<String> rankCommands(int rank, Predicate<String> hasPermission) {
        List<String> commands = ranks.getOrDefault(rank, Collections.emptyList());
        BigDecimal multiplier = boost(hasPermission);
        if (multiplier.compareTo(BigDecimal.ONE) == 0) return commands;

        List<String> result = new ArrayList<>();
        for (String command : commands) {
            Matcher amount = RANK_AMOUNT.matcher(command);
            if (amount.matches()) {
                String value = format(new BigDecimal(amount.group(1)).multiply(multiplier));
                command = command.substring(0, amount.start(1)) + value + command.substring(amount.end(1));
            }
            result.add(command);
        }
        return result;
    }

    boolean hasRecordReward() {
        return mode == Mode.HYT && (xp.record.signum() != 0 || bal.record.signum() != 0);
    }

    List<String> scoreCommands(int finalKills, int deaths, int beds, Result result, Predicate<String> hasPermission) {
        BigDecimal multiplier = boost(hasPermission);
        String experience = format(xp.total(finalKills, deaths, beds, result).multiply(multiplier));
        String balance = format(bal.total(finalKills, deaths, beds, result).multiply(multiplier));
        List<String> commands = new ArrayList<>();
        for (String command : scoreTemplates) {
            commands.add(command.replace("{xp}", experience).replace("{bal}", balance));
        }
        return commands;
    }

    private static String format(BigDecimal amount) {
        return amount.stripTrailingZeros().toPlainString();
    }

    private static final class Rates {
        private final BigDecimal base, kill, die, bed, win, lose, record;

        Rates(ConfigurationSection scores, String key) {
            base = value(scores, "base", key);
            kill = value(scores, "kill", key);
            die = value(scores, "die", key);
            bed = value(scores, scores.isSet("bed-destroy") ? "bed-destroy" : "bed-destory", key);
            win = value(scores, "win", key);
            lose = value(scores, "lose", key);
            record = value(scores, "record", key);
        }

        private static BigDecimal value(ConfigurationSection scores, String event, String key) {
            double amount = scores.getDouble(event + "." + key, 0);
            return Double.isFinite(amount) ? BigDecimal.valueOf(amount) : BigDecimal.ZERO;
        }

        BigDecimal total(int finalKills, int deaths, int beds, Result result) {
            BigDecimal amount = base.add(kill.multiply(BigDecimal.valueOf(finalKills)))
                    .add(die.multiply(BigDecimal.valueOf(deaths)))
                    .add(bed.multiply(BigDecimal.valueOf(beds)));
            if (result == Result.LOSS) return amount.add(lose);
            if (result == Result.WIN) return amount.add(win);
            if (result == Result.RECORD_WIN) return amount.add(win).add(record);
            return amount;
        }
    }
}
