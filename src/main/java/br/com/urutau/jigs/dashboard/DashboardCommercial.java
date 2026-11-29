package br.com.urutau.jigs.dashboard;

import static br.com.urutau.jigs.dashboard.DashboardData.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class DashboardCommercial {
    static final String CONFIRMED = """
        from commercial_order o join commercial_quote q on q.id = o.quote_id
        """;
    static final String PERIOD = """
        where q.status = 'CONFIRMADO' and o.confirmed_at >= :start and o.confirmed_at < :end
        """;
    private final JdbcClient jdbc;

    DashboardCommercial(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Commercial report(DashboardPeriods.Selection period) {
        var current = period.current();
        var cohort = conversion(current);
        var previous = metrics(period.previous(), conversion(period.previous()));
        var metrics = metrics(current, cohort);
        var changes = new LinkedHashMap<String, Variation>();
        changes.put("amount", change(metrics.amount(), previous.amount()));
        changes.put("orders", change(metrics.orders(), previous.orders()));
        changes.put("units", change(metrics.units(), previous.units()));
        changes.put("ticket", change(metrics.ticket(), previous.ticket()));
        changes.put("quotes", change(metrics.quotes(), previous.quotes()));
        changes.put("newCustomers", change(metrics.newCustomers(), previous.newCustomers()));
        changes.put("returningCustomers", change(metrics.returningCustomers(), previous.returningCustomers()));
        changes.put("conversion", change(metrics.conversion(), previous.conversion()));

        var tiers = at("""
            select q.price_tier, count(*) as orders, sum(q.total_quantity) as units, sum(q.total) as amount
            """ + CONFIRMED + PERIOD + " group by q.price_tier", current)
            .query((rs, row) -> new Tier(rs.getString("price_tier"), rs.getLong("orders"), rs.getLong("units"),
                rs.getBigDecimal("amount"), percent(rs.getLong("orders"), metrics.orders()))).list();
        var tiersWithEmpty = List.of("CONSUMIDOR_FINAL", "LOJISTA").stream().map(code -> tiers.stream()
            .filter(tier -> tier.code().equals(code)).findFirst().orElseGet(() ->
                new Tier(code, 0, 0, BigDecimal.ZERO, percent(0, metrics.orders())))).toList();
        var deliveries = at("select count(*) as orders, coalesce(sum(q.total_quantity),0) as units " + CONFIRMED + """
            where o.delivered_at >= :start and o.delivered_at < :end and q.status = 'CONFIRMADO'
            """, current).query((rs, row) -> new Deliveries(rs.getLong("orders"), rs.getLong("units"))).single();
        return new Commercial(period, metrics, previous, changes, cohort, tiersWithEmpty, deliveries);
    }

    private Metrics metrics(DashboardPeriods.Window window, Conversion conversion) {
        long newCustomers = at("select count(*) from commercial_customer where created_at >= :start and created_at < :end", window)
            .query(Long.class).single();
        long returning = at("""
            select count(*) from (
                select q.customer_id, count(*) as orders
            """ + CONFIRMED + PERIOD + """
                and q.customer_id is not null group by q.customer_id
            ) active_clients
            where active_clients.orders > 1 or exists (
                select 1 from commercial_quote older join commercial_order previous_order on previous_order.quote_id = older.id
                where older.customer_id = active_clients.customer_id and older.status = 'CONFIRMADO'
                    and previous_order.confirmed_at < :start
            )
            """, window).query(Long.class).single();
        return at("select count(*) as orders, coalesce(sum(q.total_quantity),0) as units, coalesce(sum(q.total),0) as amount "
            + CONFIRMED + PERIOD, window).query((rs, row) -> {
                var amount = rs.getBigDecimal("amount");
                long orders = rs.getLong("orders");
                return new Metrics(amount, orders, rs.getLong("units"), orders == 0 ? null
                    : amount.divide(BigDecimal.valueOf(orders), 2, RoundingMode.HALF_UP), conversion.issued(), newCustomers, returning,
                    conversion.percent());
            }).single();
    }

    private Conversion conversion(DashboardPeriods.Window window) {
        return at("""
            select count(*) as issued,
                coalesce(sum(case when q.status = 'PENDENTE' then 1 else 0 end),0) as pending,
                coalesce(sum(case when q.status = 'CONFIRMADO' and o.number is not null then 1 else 0 end),0) as converted,
                coalesce(sum(case when q.status = 'CONFIRMADO' and o.delivered_at is not null then 1 else 0 end),0) as delivered,
                coalesce(sum(case when q.status = 'CANCELADO' then 1 else 0 end),0) as cancelled,
                coalesce(sum(case when q.status = 'PENDENTE' then q.total else 0 end),0) as pending_amount
            from commercial_quote q left join commercial_order o on o.quote_id = q.id
            where q.created_at >= :start and q.created_at < :end
            """, window).query((rs, row) -> {
                long issued = rs.getLong("issued"), pending = rs.getLong("pending"), converted = rs.getLong("converted");
                long delivered = rs.getLong("delivered"), cancelled = rs.getLong("cancelled");
                return new Conversion(issued, pending, converted, cancelled, rs.getBigDecimal("pending_amount"),
                    percent(converted, issued), List.of(new StatusCount("PENDENTE", pending),
                    new StatusCount("EM_PRODUCAO", converted - delivered), new StatusCount("ENTREGUE", delivered),
                    new StatusCount("CANCELADO", cancelled)));
            }).single();
    }

    public Series evolution(DashboardPeriods.Window window, Granularity requested) {
        var available = new ArrayList<Granularity>();
        if (window.days() <= 366) available.add(Granularity.DIA);
        if (window.days() <= 731) available.add(Granularity.SEMANA);
        available.add(Granularity.MES);
        var granularity = requested == Granularity.AUTO ? window.days() <= 45 ? Granularity.DIA
            : window.days() <= 182 ? Granularity.SEMANA : Granularity.MES : requested;
        if (!available.contains(granularity)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
            "Use uma granularidade mais ampla para este período.");
        var starts = new ArrayList<LocalDate>();
        starts.add(window.from());
        for (var next = next(window.from(), granularity); !next.isAfter(window.through()); next = next(next, granularity)) {
            starts.add(next);
        }
        var bucket = new StringBuilder(starts.size() == 1 ? "0 + count(*) * 0" : "case ");
        for (int i = 1; i < starts.size(); i++) bucket.append("when o.confirmed_at < :bucket").append(i)
            .append(" then ").append(i - 1).append(' ');
        if (starts.size() > 1) bucket.append("else ").append(starts.size() - 1).append(" end");
        var query = at("select " + bucket + " as bucket_key, count(*) as orders, sum(q.total_quantity) as units,"
            + " sum(q.total) as amount " + CONFIRMED + PERIOD + (starts.size() == 1 ? "" : " group by 1"), window);
        for (int i = 1; i < starts.size(); i++) {
            query.param("bucket" + i, DashboardPeriods.utc(starts.get(i).atStartOfDay(DashboardPeriods.ZONE).toInstant()));
        }
        var results = new Point[starts.size()];
        for (int i = 0; i < starts.size(); i++) results[i] = new Point(starts.get(i),
            i + 1 < starts.size() ? starts.get(i + 1).minusDays(1) : window.through(), BigDecimal.ZERO, 0, 0);
        query.query((rs, row) -> {
            int i = rs.getInt("bucket_key");
            var point = results[i];
            results[i] = new Point(point.from(), point.through(), rs.getBigDecimal("amount") == null ? BigDecimal.ZERO
                : rs.getBigDecimal("amount"), rs.getLong("orders"), rs.getLong("units"));
            return point;
        }).list();
        return new Series(granularity, List.copyOf(available), List.of(results));
    }

    private static LocalDate next(LocalDate day, Granularity granularity) {
        return switch (granularity) {
            case DIA -> day.plusDays(1);
            case SEMANA -> day.with(TemporalAdjusters.next(DayOfWeek.MONDAY));
            case MES -> day.plusMonths(1).withDayOfMonth(1);
            case AUTO -> throw new IllegalArgumentException();
        };
    }

    JdbcClient.StatementSpec at(String sql, DashboardPeriods.Window window) {
        return jdbc.sql(sql).param("start", window.start()).param("end", window.end());
    }

    private static Variation change(long current, long previous) {
        return change(BigDecimal.valueOf(current), BigDecimal.valueOf(previous));
    }

    private static Variation change(BigDecimal current, BigDecimal previous) {
        if (current == null || previous == null) return new Variation(null, null, "SEM_BASE");
        var difference = current.subtract(previous);
        var sign = difference.signum();
        return new Variation(difference, percent(difference, previous), sign == 0 ? "IGUAL" : sign > 0 ? "AUMENTO" : "REDUCAO");
    }

    static BigDecimal percent(long value, long denominator) {
        return percent(BigDecimal.valueOf(value), BigDecimal.valueOf(denominator));
    }

    private static BigDecimal percent(BigDecimal value, BigDecimal denominator) {
        return denominator.signum() == 0 ? null : value.movePointRight(2).divide(denominator, 2, RoundingMode.HALF_UP);
    }
}
