package org.bogomips.treasureInc.maestro.admin;

import java.util.List;
import java.util.Map;

/**
 * How the arena is doing: the answer of {@code GET /admin/arena}. The power of the teams is not in it: the engine keeps
 * it to itself.
 *
 * @param week  the Monday of the week that {@code days}, {@code opponents} and {@code skills} tell about
 * @param teams the teams enrolled by now, whatever the week
 * @param weeks the last weeks, the latest first; the one under way is always there
 * @param fights the fights of the week still in the database: the engine forgets the old ones
 * @param skillTeams how many players attacked or defended themselves in the week, whose skills {@code skills} counts
 */
public record ArenaReport(String generatedAt, Rules rules, String week, Teams teams, List<Week> weeks, long fights,
                          List<Day> days, List<Opponents> opponents, long skillTeams, List<Skill> skills) {

    /** Settings of the engine (engine.arena), copied in maestro.arena. @param winPercent aimed at, by level */
    public record Rules(int attacksPerDay, int minAttacks, Map<String, Integer> winPercent) {
    }

    /** @param chosenThisWeek the others are carried over from a week before */
    public record Teams(long total, long chosenThisWeek) {
    }

    public enum State {
        /** Under way. */
        OPEN,
        /** Over for a few minutes: the engine is about to close it. */
        CLOSING,
        CLOSED,
        /** Over, and the engine should have closed it: nobody got its prizes. */
        LATE
    }

    /**
     * @param players      those who attacked at least once
     * @param ranked       those who attacked often enough to be ranked
     * @param chestsOpened the chests opened during the week
     * @param gifts        what its end put in the gift boxes
     * @param duplicates   the gifts that a player got more than once: always 0, unless something is wrong
     */
    public record Week(String week, State state, String closedAt, long players, long attacks, long ranked,
                       long chestsOpened, List<Gifts> gifts, long duplicates) {
    }

    /** @param prize true for the prizes of the ranking, false for the chests left closed */
    public record Gifts(boolean prize, String rarity, long sent, long claimed, long gems, long items) {
    }

    /** @param players who attacked that day @param full those who used all their attacks */
    public record Day(String day, long attacks, long players, long full) {
    }

    /** The attacks on the opponents of a level. @param marius on the teams of Marius, sent when no player fits */
    public record Opponents(String level, boolean marius, long fights, long wins) {
    }

    /**
     * A family of skills.
     *
     * @param teams  the players who had it in their team
     * @param fights the times a team had it, wins those it won, attacking or defending itself
     * @param gap    how much more often than the other teams in the same situation (same side, same level, same kind of
     *               opponent) those teams won, in points of percent
     */
    public record Skill(String skill, long teams, long fights, long wins, double gap) {
    }
}
