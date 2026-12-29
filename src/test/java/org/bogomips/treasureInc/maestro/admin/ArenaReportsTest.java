package org.bogomips.treasureInc.maestro.admin;

import io.quarkus.hibernate.reactive.panache.Panache;
import io.quarkus.test.hibernate.reactive.panache.TransactionalUniAsserter;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.vertx.RunOnVertxContext;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Day;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Gifts;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Opponents;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Skill;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.State;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Teams;
import org.bogomips.treasureInc.maestro.admin.ArenaReport.Week;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** With the tables of the engine (V034__arena.sql, create_db.sql), without their links to the players. */
@QuarkusTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class ArenaReportsTest {

    /** Tuesday; the week of the 28th is under way, that of the 21st closed, nobody closed that of the 14th. */
    private static final Instant NOW = Instant.parse("2026-12-29T20:00:00Z");
    private static final LocalDate WEEK = LocalDate.parse("2026-12-28");

    @Inject
    ArenaReports reports;

    @Test
    public void aWeekNotClosedIsLateAfterAWhile() {
        ZoneId paris = ZoneId.of("Europe/Paris");
        assertEquals(State.OPEN, ArenaReports.state(WEEK, false, Instant.parse("2027-01-03T22:59:59Z"), paris));
        assertEquals(State.CLOSING, ArenaReports.state(WEEK, false, Instant.parse("2027-01-03T23:05:00Z"), paris));
        assertEquals(State.LATE, ArenaReports.state(WEEK, false, Instant.parse("2027-01-03T23:15:00Z"), paris));
        assertEquals(State.CLOSED, ArenaReports.state(WEEK, true, Instant.parse("2027-01-03T23:05:00Z"), paris));
    }

    @Test
    @Order(1)
    @RunOnVertxContext
    public void createTheTables(TransactionalUniAsserter asserter) {
        for (String table : List.of(
                "arena_teams (user_id integer PRIMARY KEY, week date NOT NULL, power double precision NOT NULL)",
                "arena_scores (week date NOT NULL, user_id integer NOT NULL, attacks integer DEFAULT 0 NOT NULL,"
                        + " chests integer DEFAULT 0 NOT NULL, PRIMARY KEY (week, user_id))",
                "arena_fights (id serial PRIMARY KEY, attacker_id integer NOT NULL, defender_id integer,"
                        + " week date NOT NULL, at timestamp without time zone NOT NULL, level varchar(16) NOT NULL,"
                        + " win boolean NOT NULL, attackers jsonb NOT NULL, defenders jsonb NOT NULL)",
                "arena_weeks (week date PRIMARY KEY, closedat timestamp without time zone NOT NULL)",
                "gifts (id serial PRIMARY KEY, user_id integer NOT NULL, title varchar(120) NOT NULL,"
                        + " gems integer DEFAULT 0 NOT NULL, items integer DEFAULT 0 NOT NULL, rarity varchar(16),"
                        + " batch varchar(36), claimedat timestamp without time zone)")) {
            asserter.execute(() -> sql("DROP TABLE IF EXISTS public." + table.substring(0, table.indexOf(' '))));
            asserter.execute(() -> sql("CREATE TABLE public." + table));
        }
    }

    @Test
    @Order(2)
    @RunOnVertxContext
    public void anArenaNobodyEnteredIsEmpty(TransactionalUniAsserter asserter) {
        asserter.assertThat(() -> reports.report(null, NOW), report -> {
            assertEquals("2026-12-28", report.week());
            assertEquals(List.of(new Week("2026-12-28", State.OPEN, null, 0, 0, 0, 0, List.of(), 0)), report.weeks());
            assertEquals(new Teams(0, 0), report.teams());
            assertEquals(0, report.fights());
            assertEquals(6, report.opponents().size());
            assertTrue(report.days().isEmpty());
            assertTrue(report.skills().isEmpty());
        });
    }

    @Test
    @Order(3)
    @RunOnVertxContext
    public void fill(TransactionalUniAsserter asserter) {
        asserter.execute(() -> sql("INSERT INTO public.arena_teams VALUES (1, '2026-12-28', 100), (2, '2026-12-21', 90)"));
        // chests: a bit each, two opened by the first player
        asserter.execute(() -> sql("INSERT INTO public.arena_scores VALUES ('2026-12-28', 1, 6, 5),"
                + " ('2026-12-28', 2, 0, 0), ('2026-12-21', 1, 12, 1), ('2026-12-21', 2, 3, 0), ('2026-12-14', 1, 10, 0)"));
        asserter.execute(() -> sql("INSERT INTO public.arena_weeks VALUES ('2026-12-21', '2026-12-27 23:02:10.5')"));
        asserter.execute(() -> sql("INSERT INTO public.gifts (user_id, title, gems, items, rarity, batch, claimedat) VALUES"
                + " (1, '1er', 10000, 2, 'epic', 'arena-2026-12-21', '2026-12-28 08:00:00'),"
                + " (2, 'coffre', 0, 1, 'rare', 'arena-2026-12-21', NULL),"
                + " (2, 'coffre', 0, 1, 'rare', 'arena-2026-12-21', NULL),"
                + " (2, 'autre', 50, 0, NULL, 'something else', NULL)"));
        // five attacks on Monday, the first one just after midnight in Paris, still Sunday in UTC; one on Tuesday
        asserter.execute(() -> fight("2026-12-27 23:00:01", 2, "balanced", true, "riposte_1", "tough_1"));
        asserter.execute(() -> fight("2026-12-28 10:00:00", 2, "balanced", false, "sharp_1", "tough_1"));
        asserter.execute(() -> fight("2026-12-28 10:01:00", null, "hard", false, "riposte_1", "dodge_1"));
        asserter.execute(() -> fight("2026-12-28 10:02:00", null, "hard", false, "riposte_1", "dodge_1"));
        asserter.execute(() -> fight("2026-12-28 22:59:00", null, "easy", true, "riposte_1", "dodge_1"));
        asserter.execute(() -> fight("2026-12-28 23:00:00", null, "easy", true, "riposte_1", "dodge_1"));
    }

    @Test
    @Order(4)
    @RunOnVertxContext
    public void theReportTellsTheWeeksAndTheFights(TransactionalUniAsserter asserter) {
        asserter.assertThat(() -> reports.report(LocalDate.parse("2026-12-30"), NOW), report -> {
            assertEquals("2026-12-28", report.week());
            assertEquals(new Teams(2, 1), report.teams());
            assertEquals(List.of(
                    new Week("2026-12-28", State.OPEN, null, 1, 6, 0, 2, List.of(), 0),
                    new Week("2026-12-21", State.CLOSED, "2026-12-27T23:02:10.500Z", 2, 15, 1, 1, List.of(
                            new Gifts(true, "epic", 1, 1, 10000, 2), new Gifts(false, "rare", 2, 0, 0, 2)), 1),
                    new Week("2026-12-14", State.LATE, null, 1, 10, 1, 0, List.of(), 0)), report.weeks());
            assertEquals(6, report.fights());
            assertEquals(List.of(new Day("2026-12-28", 5, 1, 1), new Day("2026-12-29", 1, 1, 0)), report.days());
            assertEquals(List.of(new Opponents("easy", false, 0, 0), new Opponents("easy", true, 2, 2),
                    new Opponents("balanced", false, 2, 1), new Opponents("balanced", true, 0, 0),
                    new Opponents("hard", false, 0, 0), new Opponents("hard", true, 2, 0)), report.opponents());
        });
    }

    @Test
    @Order(5)
    @RunOnVertxContext
    public void theSkillsAreComparedInTheSameSituation(TransactionalUniAsserter asserter) {
        asserter.assertThat(() -> reports.report(WEEK, NOW), report -> {
            assertEquals(2, report.skillTeams());
            // two characters have it: counted once a fight. It won the balanced fight that sharp lost (+50 points), the
            // four others ended like all those of their level: 50 / 5
            assertTrue(report.skills().contains(new Skill("riposte", 1, 5, 3, 10)), report.skills().toString());
            assertTrue(report.skills().contains(new Skill("sharp", 1, 1, 0, -50)), report.skills().toString());
            // that of the defender, who resisted once out of two
            assertTrue(report.skills().contains(new Skill("tough", 1, 2, 1, 0)), report.skills().toString());
            // the teams of Marius are not chosen by anyone
            assertFalse(report.skills().stream().anyMatch(s -> s.skill().equals("dodge")));
        });
    }

    @Test
    @Order(6)
    public void theEndpointNeedsTheKeyAndADate() {
        given().when().get("/admin/arena").then().statusCode(401);
        given().header("X-API-KEY", "TESTAPIKEY").when().get("/admin/arena?week=lundi").then().statusCode(400);
        String body = given().header("X-API-KEY", "TESTAPIKEY").when().get("/admin/arena?week=2026-12-31")
                .then().statusCode(200).body("week", is("2026-12-28")).body("rules.attacksPerDay", is(5))
                .body("rules.winPercent.balanced", is(50)).extract().asString();
        assertFalse(body.contains("power"), "the power of the teams stays in the engine");
    }

    private static Uni<Integer> fight(String at, Integer defender, String level, boolean win, String skill,
                                      String defenderSkill) {
        return sql("INSERT INTO public.arena_fights (attacker_id, defender_id, week, at, level, win, attackers, defenders)"
                + " VALUES (1, " + defender + ", '2026-12-28', '" + at + "', '" + level + "', " + win + ", "
                + team(skill) + ", " + team(defenderSkill) + ")");
    }

    /** Two characters with the same skill, one without any. */
    private static String team(String skill) {
        String hero = "jsonb_build_object('num', 1, 'skills', jsonb_build_array(jsonb_build_object('id', '" + skill + "')))";
        return "jsonb_build_object('heroes', jsonb_build_array(" + hero + ", " + hero
                + ", jsonb_build_object('num', 2, 'skills', jsonb_build_array())))";
    }

    private static Uni<Integer> sql(String sql) {
        return Panache.getSession().flatMap(session -> session.createNativeQuery(sql).executeUpdate());
    }
}
