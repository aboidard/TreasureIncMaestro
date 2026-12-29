package org.bogomips.treasureInc.maestro.admin;

import io.quarkus.hibernate.reactive.panache.Panache;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Day;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Gifts;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Opponents;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Rules;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Skill;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.State;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Teams;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Week;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Reads the arena in the tables of the engine (V034__arena.sql) and in the gifts, without ever writing. The engine
 * writes the times in UTC; the days and the weeks are those of the players.
 */
@ApplicationScoped
public class ArenaReports {

    /** How many weeks are listed, the one under way included. */
    static final int WEEKS = 8;
    /** The engine closes a week 2 minutes after its end (engine.arena.ranking.close-after) and looks every minute. */
    static final Duration CLOSING = Duration.ofMinutes(15);

    private final ZoneId zone;
    private final Rules rules;

    ArenaReports(@ConfigProperty(name = "maestro.status.zone", defaultValue = "Europe/Paris") ZoneId zone,
                 @ConfigProperty(name = "maestro.arena.attacks-per-day") int attacksPerDay,
                 @ConfigProperty(name = "maestro.arena.min-attacks") int minAttacks,
                 @ConfigProperty(name = "maestro.arena.win-percent.easy") int easy,
                 @ConfigProperty(name = "maestro.arena.win-percent.balanced") int balanced,
                 @ConfigProperty(name = "maestro.arena.win-percent.hard") int hard) {
        this.zone = zone;
        this.rules = new Rules(attacksPerDay, minAttacks, Map.of("easy", easy, "balanced", balanced, "hard", hard));
    }

    /** @param day any day of the week to tell about; null for the week under way */
    public Uni<ArenaReport> report(LocalDate day, Instant now) {
        LocalDate current = monday(LocalDate.ofInstant(now, zone));
        LocalDate week = day == null ? current : monday(day);
        // one after the other: a reactive session does not run two queries at once
        return Panache.withSession(() -> weeks(current, now)
                .flatMap(weeks -> teams(current)
                        .flatMap(teams -> days(week)
                                .flatMap(days -> opponents(week)
                                        .flatMap(opponents -> skillTeams(week)
                                                .flatMap(skillTeams -> skills(week)
                                                        .map(skills -> new ArenaReport(now.toString(), rules,
                                                                week.toString(), teams, weeks,
                                                                opponents.stream().mapToLong(Opponents::fights).sum(),
                                                                days, opponents, skillTeams, skills))))))));
    }

    static LocalDate monday(LocalDate day) {
        return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    static State state(LocalDate week, boolean closed, Instant now, ZoneId zone) {
        Instant end = week.plusWeeks(1).atStartOfDay(zone).toInstant();
        return closed ? State.CLOSED
                : now.isBefore(end) ? State.OPEN
                : now.isBefore(end.plus(CLOSING)) ? State.CLOSING : State.LATE;
    }

    // ---- the weeks

    private Uni<List<Week>> weeks(LocalDate current, Instant now) {
        return rows("SELECT CAST(s.week AS text), count(*) FILTER (WHERE s.attacks > 0), sum(s.attacks),"
                        + " count(*) FILTER (WHERE s.attacks >= :min),"
                        // a bit for each chest opened
                        + " sum(length(replace(CAST(CAST(s.chests AS bit(32)) AS text), '0', ''))),"
                        + " CAST(max(w.closedat) AS text)"
                        + " FROM public.arena_scores s LEFT JOIN public.arena_weeks w ON w.week = s.week"
                        + " GROUP BY s.week ORDER BY s.week DESC LIMIT :limit",
                Map.of("min", rules.minAttacks(), "limit", WEEKS)).flatMap(rows -> {
            List<String> batches = rows.stream().map(row -> batch((String) row[0])).toList();
            return batches.isEmpty() ? Uni.createFrom().item(List.of(none(current)))
                    : gifts(batches).flatMap(gifts -> duplicates(batches).map(duplicates -> {
                List<Week> weeks = new ArrayList<>();
                if (!current.toString().equals(rows.get(0)[0])) {
                    weeks.add(none(current));
                }
                for (Object[] row : rows) {
                    String week = (String) row[0];
                    String closedAt = row[5] == null ? null : utc((String) row[5]);
                    weeks.add(new Week(week, state(LocalDate.parse(week), closedAt != null, now, zone), closedAt,
                            number(row[1]), number(row[2]), number(row[3]), number(row[4]),
                            gifts.getOrDefault(batch(week), List.of()), duplicates.getOrDefault(batch(week), 0L)));
                }
                return weeks;
            }));
        });
    }

    /** A week in which nobody has attacked yet. */
    private static Week none(LocalDate week) {
        return new Week(week.toString(), State.OPEN, null, 0, 0, 0, 0, List.of(), 0);
    }

    /** What the engine writes on the gifts of a week (PanacheArenaStore.send). */
    private static String batch(String week) {
        return "arena-" + week;
    }

    /** Every prize of the ranking has gems; a chest left closed never has. */
    private Uni<Map<String, List<Gifts>>> gifts(List<String> batches) {
        return rows("SELECT batch, gems > 0, rarity, count(*), count(claimedat), sum(gems), sum(items)"
                + " FROM public.gifts WHERE batch IN (:batches) GROUP BY batch, gems > 0, rarity"
                + " ORDER BY batch, gems > 0 DESC, sum(gems) DESC, rarity", Map.of("batches", batches))
                .map(rows -> rows.stream().collect(Collectors.groupingBy(row -> (String) row[0],
                        Collectors.mapping(row -> new Gifts((Boolean) row[1], (String) row[2], number(row[3]),
                                number(row[4]), number(row[5]), number(row[6])), Collectors.toList()))));
    }

    /** The title says the rank or the points of the chest: a player never gets the same one twice in a week. */
    private Uni<Map<String, Long>> duplicates(List<String> batches) {
        return rows("SELECT batch, sum(n - 1) FROM (SELECT batch, count(*) AS n FROM public.gifts"
                + " WHERE batch IN (:batches) GROUP BY batch, user_id, title) g GROUP BY batch",
                Map.of("batches", batches))
                .map(rows -> rows.stream().collect(Collectors.toMap(row -> (String) row[0], row -> number(row[1]))));
    }

    // ---- who plays

    private Uni<Teams> teams(LocalDate current) {
        return rows("SELECT count(*), count(*) FILTER (WHERE week = :week) FROM public.arena_teams",
                Map.of("week", current)).map(rows -> new Teams(number(rows.get(0)[0]), number(rows.get(0)[1])));
    }

    private Uni<List<Day>> days(LocalDate week) {
        return rows("SELECT CAST(day AS text), sum(n), count(*), count(*) FILTER (WHERE n >= :max) FROM ("
                        + "SELECT day, attacker_id, count(*) AS n FROM ("
                        + "SELECT attacker_id, CAST(timezone(CAST(:zone AS text), timezone('UTC', at)) AS date) AS day"
                        + " FROM public.arena_fights WHERE week = :week) f GROUP BY day, attacker_id) p"
                        + " GROUP BY day ORDER BY day",
                Map.of("max", rules.attacksPerDay(), "zone", zone.getId(), "week", week))
                .map(rows -> rows.stream().map(row -> new Day((String) row[0], number(row[1]), number(row[2]),
                        number(row[3]))).toList());
    }

    // ---- the balance

    /** Every level, on players and on Marius, even without a fight. */
    private Uni<List<Opponents>> opponents(LocalDate week) {
        return rows("SELECT level, defender_id IS NULL, count(*), count(*) FILTER (WHERE win)"
                + " FROM public.arena_fights WHERE week = :week GROUP BY level, defender_id IS NULL",
                Map.of("week", week)).map(rows -> {
            Map<String, Opponents> found = new LinkedHashMap<>();
            for (String level : List.of("easy", "balanced", "hard")) {
                for (boolean marius : new boolean[]{false, true}) {
                    found.put(level + marius, new Opponents(level, marius, 0, 0));
                }
            }
            rows.forEach(row -> found.put(row[0] + "" + row[1], new Opponents((String) row[0], (Boolean) row[1],
                    number(row[2]), number(row[3]))));
            return List.copyOf(found.values());
        });
    }

    /** The teams of the players in the fights of a week, on both sides; those of Marius are left out. */
    private static final String SIDES = "WITH sides AS ("
            + "SELECT id, 'attack' AS side, attacker_id AS user_id, level, defender_id IS NULL AS marius,"
            + " CASE WHEN win THEN 100.0 ELSE 0 END AS won, attackers AS team FROM public.arena_fights WHERE week = :week"
            + " UNION ALL SELECT id, 'defense', defender_id, level, false, CASE WHEN win THEN 0 ELSE 100.0 END, defenders"
            + " FROM public.arena_fights WHERE week = :week AND defender_id IS NOT NULL)";

    private Uni<Long> skillTeams(LocalDate week) {
        return rows(SIDES + " SELECT count(DISTINCT user_id), 0 FROM sides", Map.of("week", week))
                .map(rows -> number(rows.get(0)[0]));
    }

    /** A skill that two characters of a team have counts once, and so do the levels of a skill (riposte_1). */
    private Uni<List<Skill>> skills(LocalDate week) {
        return rows(SIDES + ", rated AS (SELECT id, side, user_id, won, team,"
                        + " won - avg(won) OVER (PARTITION BY side, level, marius) AS gap FROM sides),"
                        + " used AS (SELECT DISTINCT r.id, r.side, r.user_id, r.won, r.gap,"
                        + " regexp_replace(s.skill ->> 'id', '_[0-9]+$', '') AS skill FROM rated r"
                        + " CROSS JOIN LATERAL jsonb_array_elements(r.team -> 'heroes') AS h(hero)"
                        + " CROSS JOIN LATERAL jsonb_array_elements(h.hero -> 'skills') AS s(skill))"
                        + " SELECT skill, count(DISTINCT user_id), count(*), count(*) FILTER (WHERE won > 0),"
                        + " CAST(avg(gap) AS double precision) FROM used GROUP BY skill"
                        + " ORDER BY count(DISTINCT user_id) DESC, count(*) DESC, skill",
                Map.of("week", week)).map(rows -> rows.stream().map(row -> new Skill((String) row[0], number(row[1]),
                number(row[2]), number(row[3]), Math.round(((Number) row[4]).doubleValue() * 10) / 10.0)).toList());
    }

    // ---- SQL

    /** In the session under way. */
    private static Uni<List<Object[]>> rows(String sql, Map<String, Object> params) {
        return Panache.getSession().flatMap(session -> {
            var query = session.createNativeQuery(sql, Object[].class);
            params.forEach(query::setParameter);
            return query.getResultList();
        });
    }

    /** Null for a sum without a row. */
    private static long number(Object value) {
        return value == null ? 0 : ((Number) value).longValue();
    }

    /** "2026-12-28 10:15:00.123", in UTC, as ISO-8601 */
    private static String utc(String text) {
        return LocalDateTime.parse(text.replace(' ', 'T')).toInstant(ZoneOffset.UTC).toString();
    }
}
