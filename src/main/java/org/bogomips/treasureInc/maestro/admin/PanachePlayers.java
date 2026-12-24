package org.bogomips.treasureInc.maestro.admin;

import io.quarkus.hibernate.reactive.panache.Panache;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import org.bogomips.treasureInc.maestro.user.User;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Set;

@ApplicationScoped
class PanachePlayers implements StatusService.Players {

    /** The counts in one session, one after the other: a reactive session does not run two queries at once. */
    @Override
    public Uni<Counts> counts(Instant startOfDay, Set<String> activeToday) {
        // the engine writes createdat and lastlogin as UTC date-times without zone
        Timestamp since = Timestamp.valueOf(LocalDateTime.ofInstant(startOfDay, ZoneOffset.UTC));
        return Panache.withSession(() -> User.count()
                .flatMap(total -> User.countByCreatedAtGreaterThanOrEqual(since)
                        .flatMap(created -> User.countLoggedInSinceOrAmong(since, activeToday)
                                .map(connected -> new Counts(total, created, connected)))));
    }
}
