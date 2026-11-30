package br.com.urutau.jigs.production;

import static br.com.urutau.jigs.production.ManufacturingDtos.*;
import static br.com.urutau.jigs.production.ManufacturingService.invalid;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class ManufacturingReports {
    private final ManufacturingRepository repository;
    private final ManufacturingService manufacturing;
    private final Clock clock;

    ManufacturingReports(ManufacturingRepository repository, ManufacturingService manufacturing, Clock clock) {
        this.repository = repository;
        this.manufacturing = manufacturing;
        this.clock = clock;
    }

    private record Span(LocalDate from, LocalDate through) {
        Instant start() { return from.atStartOfDay(ProductionService.COMMERCIAL_ZONE).toInstant(); }
        Instant end() { return through.plusDays(1).atStartOfDay(ProductionService.COMMERCIAL_ZONE).toInstant(); }
    }

    public History history(HistoryFilter filter, int page) {
        if (page < 0) throw invalid("Informe uma página válida.");
        var search = checked(filter);
        var span = selection(search, today());
        return repository.history(search, span.start(), span.end(), page);
    }

    public Productivity productivity(HistoryFilter filter) {
        var search = checked(filter);
        var today = today();
        var span = selection(search, today);
        var week = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        var month = today.withDayOfMonth(1);
        var scanStart = week.isBefore(month) ? week : month;
        if (span.from().isBefore(scanStart)) scanStart = span.from();
        var points = new TreeMap<LocalDate, Long>();
        var models = new HashMap<Long, Model>();
        for (var date = span.from(); !date.isAfter(span.through()); date = date.plusDays(1)) points.put(date, 0L);
        var bounds = new Span(scanStart, today);
        long outputToday = 0, outputWeek = 0, outputMonth = 0;
        try (var stream = repository.output(bounds.start(), bounds.end(), search.model(), search.variant(), search.weight(), search.color())) {
            for (var rows = stream.iterator(); rows.hasNext();) {
                var row = rows.next();
                var date = row.at().atZone(ProductionService.COMMERCIAL_ZONE).toLocalDate();
                if (date.equals(today)) outputToday += row.units();
                if (!date.isBefore(week)) outputWeek += row.units();
                if (!date.isBefore(month)) outputMonth += row.units();
                if (points.containsKey(date)) {
                    points.merge(date, row.units(), Long::sum);
                    if (row.units() != 0) models.merge(row.model(), new Model(row.model(), row.name(), row.units()),
                        (left, right) -> new Model(left.id(), left.name().compareTo(right.name()) <= 0 ? left.name() : right.name(), left.units() + right.units()));
                }
            }
        }
        var ordered = models.values().stream().sorted(Comparator.comparingLong(Model::units).reversed()
            .thenComparing(Model::name).thenComparingLong(Model::id)).toList();
        long selected = points.values().stream().mapToLong(Long::longValue).sum();
        var balances = manufacturing.balances().stream().filter(balance ->
            (search.model() == null || balance.variant().productId() == search.model())
            && (search.variant() == null || balance.variant().id() == search.variant())
            && (search.weight() == null || balance.variant().weight() == search.weight())
            && (search.color().isEmpty() || balance.variant().color().equals(search.color()))).toList();
        return new Productivity(span.from(), span.through(), outputToday, outputWeek, outputMonth, selected,
            BigDecimal.valueOf(selected).divide(BigDecimal.valueOf(points.size()), 2, RoundingMode.HALF_UP),
            points.entrySet().stream().map(row -> new Point(row.getKey(), row.getValue())).toList(),
            ordered, ManufacturingService.totals(balances));
    }

    private LocalDate today() { return clock.instant().atZone(ProductionService.COMMERCIAL_ZONE).toLocalDate(); }

    public java.util.Map<String, Long> colors(HistoryFilter filter) {
        var search = checked(filter);
        var span = selection(search, today());
        var result = new TreeMap<String, Long>();
        try (var stream = repository.output(span.start(), span.end(), search.model(), search.variant(), search.weight(), search.color())) {
            stream.filter(row -> row.units() > 0).forEach(row -> result.merge(row.color(), row.units(), Long::sum));
        }
        return result;
    }

    private static HistoryFilter checked(HistoryFilter filter) {
        String actor = filter.actor() == null ? "" : filter.actor().strip();
        String color = filter.color() == null ? "" : filter.color().strip().toUpperCase(Locale.ROOT);
        if (!color.isEmpty() && !color.matches("[A-Z0-9][A-Z0-9-]{0,15}") || actor.length() > 120
            || filter.model() != null && filter.model() < 1 || filter.variant() != null && filter.variant() < 1
            || filter.weight() != null && filter.weight() < 1) throw invalid("Revise os filtros de fabricação.");
        if (color.matches("[0-9]")) color = "0" + color;
        return new HistoryFilter(filter.period() == null ? Period.MES : filter.period(), filter.from(), filter.through(),
            filter.model(), filter.variant(), filter.weight(), color, actor, filter.origin());
    }

    private static Span selection(HistoryFilter filter, LocalDate today) {
        var span = switch (filter.period()) {
            case HOJE -> new Span(today, today);
            case ONTEM -> new Span(today.minusDays(1), today.minusDays(1));
            case SEMANA -> new Span(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), today);
            case MES -> new Span(today.withDayOfMonth(1), today);
            case PERSONALIZADO -> new Span(filter.from(), filter.through());
        };
        if (span.from() == null || span.through() == null || span.from().isAfter(span.through())
            || span.through().isAfter(today) || span.from().getYear() < 1900 || ChronoUnit.DAYS.between(span.from(), span.through()) > 365) {
            throw invalid("Informe um intervalo válido de até 366 dias, com término até hoje.");
        }
        return span;
    }
}
