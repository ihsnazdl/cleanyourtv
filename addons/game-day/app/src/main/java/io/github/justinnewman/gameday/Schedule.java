package io.github.justinnewman.gameday;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What Home rotates through: every active or same-matchday upcoming game per calendar (not just the first
 * one!), so simultaneous kickoffs in leagues like Premier League, BRI Super League, La Liga, Serie A,
 * Bundesliga, and UCL all appear. Deduplicates games shared by two calendars and caps each calendar cleanly.
 */
final class Schedule {
    static final Duration WINDOW = Duration.ofDays(15);
    static final Duration MATCHDAY_GAP = Duration.ofHours(20);
    static final int MAX_PER_CALENDAR = 10;

    static final class Turn {
        final String topLine;
        final String word;
        final String calendar;
        final long startMs;
        final long endMs;
        /** ARGB. */
        final int colour;

        Turn(String topLine, String word, String calendar, long startMs, long endMs, int colour) {
            this.topLine = topLine;
            this.word = word;
            this.calendar = calendar;
            this.startMs = startMs;
            this.endMs = endMs;
            this.colour = colour;
        }
    }

    private Schedule() {
    }

    static List<Turn> turns(List<Calendar> calendars, Map<String, List<Ics.Event>> eventsByCalendarId, Instant now,
                            ZoneId zone) {
        List<Turn> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Instant horizon = now.plus(WINDOW);
        for (Calendar c : calendars) {
            List<Ics.Event> events = eventsByCalendarId.get(c.id);
            if (events == null || events.isEmpty()) continue;
            List<Ics.Event> sorted = new ArrayList<>(events);
            sorted.sort(Comparator.comparing((Ics.Event e) -> e.start).thenComparing(e -> e.title == null ? "" : e.title));

            Instant anchorStart = null;
            int added = 0;
            for (Ics.Event e : sorted) {
                Instant end = endOf(e, c.sport, zone);
                if (!end.isAfter(now)) continue;
                if (!e.start.isBefore(horizon)) break;

                boolean isLive = !e.start.isAfter(now);
                if (anchorStart == null) {
                    anchorStart = e.start;
                } else if (!isLive && e.start.isAfter(anchorStart.plus(MATCHDAY_GAP))) {
                    break;
                }

                String top = Titles.topLine(e.title, c.name);
                String key = top.toLowerCase(Locale.ROOT) + "|" + e.start.toEpochMilli();
                if (seen.add(key)) {
                    out.add(new Turn(top, Titles.word(c.sport, e.title), c.name, e.start.toEpochMilli(),
                            end.toEpochMilli(), Palette.colour(c.colour)));
                    added++;
                    if (added >= MAX_PER_CALENDAR) break;
                }
            }
        }
        Collections.sort(out, Comparator.comparingLong((Turn t) -> t.startMs)
                .thenComparing(t -> t.calendar == null ? "" : t.calendar)
                .thenComparing(t -> t.topLine == null ? "" : t.topLine));
        return out;
    }

    /** The calendar's end, or a typical length: 3 hours, 2 for motor racing, the rest of the day for golf. */
    static Instant endOf(Ics.Event e, Sport sport, ZoneId zone) {
        if (e.end != null) return e.end;
        switch (sport) {
            case GOLF:
                return e.start.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant();
            case MOTOR_FLAG:
            case MOTOR_LIGHTS:
                return e.start.plus(Duration.ofHours(2));
            default:
                return e.start.plus(Duration.ofHours(3));
        }
    }
}
