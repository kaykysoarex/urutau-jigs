package br.com.urutau.jigs.dashboard;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class DashboardPeriods {
    public static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private final Clock clock;

    public DashboardPeriods(Clock clock) {
        this.clock = clock;
    }

    public enum Preset { HOJE, ONTEM, SEMANA, MES, MES_ANTERIOR, DIAS_30, DIAS_90, MESES_3, ANO, PERSONALIZADO }

    public record Window(LocalDate from, LocalDate through, LocalTime cutoff) {
        public LocalDateTime start() { return utc(from.atStartOfDay(ZONE).toInstant()); }
        public LocalDateTime end() {
            return utc((cutoff == null ? through.plusDays(1).atStartOfDay() : through.atTime(cutoff))
                .atZone(ZONE).toInstant());
        }
        public long days() { return ChronoUnit.DAYS.between(from, through) + 1; }
    }

    public record Selection(Window current, Window previous, String comparisonBasis) {}

    public Selection select(Preset preset, LocalDate from, LocalDate through) {
        var now = clock.instant().atZone(ZONE);
        var today = now.toLocalDate();
        var month = today.withDayOfMonth(1);
        var monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        var year = today.withDayOfYear(1);
        var initial = switch (preset) {
            case HOJE -> today;
            case ONTEM -> today.minusDays(1);
            case SEMANA -> monday;
            case MES -> month;
            case MES_ANTERIOR -> month.minusMonths(1);
            case DIAS_30 -> today.minusDays(29);
            case DIAS_90 -> today.minusDays(89);
            case MESES_3 -> month.minusMonths(2);
            case ANO -> year;
            case PERSONALIZADO -> from;
        };
        var last = switch (preset) {
            case ONTEM -> today.minusDays(1);
            case MES_ANTERIOR -> month.minusDays(1);
            case PERSONALIZADO -> through;
            default -> today;
        };
        if (initial == null || last == null || initial.isAfter(last) || last.isAfter(today)
            || initial.getYear() < 1900 || ChronoUnit.DAYS.between(initial, last) > 1826) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Escolha um intervalo válido, até hoje, com no máximo cinco anos.");
        }

        var current = new Window(initial, last, last.equals(today) ? now.toLocalTime() : null);
        var previousStart = switch (preset) {
            case SEMANA -> initial.minusWeeks(1);
            case MES, MES_ANTERIOR -> initial.minusMonths(1);
            case ANO -> initial.minusYears(1);
            default -> initial.minusDays(current.days());
        };
        var previousEnd = preset == Preset.MES_ANTERIOR ? initial.minusDays(1)
            : previousStart.plusDays(current.days() - 1);
        boolean shorter = previousEnd.isAfter(initial.minusDays(1));
        if (shorter) previousEnd = initial.minusDays(1);
        var previous = new Window(previousStart, previousEnd, shorter ? null : current.cutoff());
        String basis = preset == Preset.MES_ANTERIOR ? "Meses completos."
            : "Período anterior de duração equivalente."
                + (current.cutoff() == null ? "" : " Em andamento, até o mesmo horário local quando possível.")
                + (shorter ? " O período anterior tem menos dias e foi limitado ao último dia disponível." : "");
        return new Selection(current, previous, basis);
    }

    public static LocalDateTime utc(Instant at) { return LocalDateTime.ofInstant(at, ZoneOffset.UTC); }
    public static Instant instant(LocalDateTime at) { return at == null ? null : at.toInstant(ZoneOffset.UTC); }
}
