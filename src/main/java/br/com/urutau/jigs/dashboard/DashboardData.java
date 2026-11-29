package br.com.urutau.jigs.dashboard;

import br.com.urutau.jigs.production.ProductionDtos.Indicators;
import br.com.urutau.jigs.production.ProductionDtos.ModelDemand;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public final class DashboardData {
    private DashboardData() {}

    public record Metrics(BigDecimal amount, long orders, long units, BigDecimal ticket, long quotes,
                          long newCustomers, long returningCustomers, BigDecimal conversion) {}
    public record Variation(BigDecimal difference, BigDecimal percent, String direction) {}
    public record StatusCount(String status, long count) {}
    public record Conversion(long issued, long pending, long converted, long cancelled, BigDecimal pendingAmount,
                             BigDecimal percent, List<StatusCount> statuses) {}
    public record Tier(String code, long orders, long units, BigDecimal amount, BigDecimal share) {}
    public record Commercial(DashboardPeriods.Selection period, Metrics current, Metrics previous,
                             Map<String, Variation> changes, Conversion conversion, List<Tier> tiers, Deliveries deliveries) {}
    public record Deliveries(long orders, long units) {}

    public enum Granularity { AUTO, DIA, SEMANA, MES }
    public record Point(LocalDate from, LocalDate through, BigDecimal amount, long orders, long units) {}
    public record Series(Granularity granularity, List<Granularity> available, List<Point> points) {}
    public enum Dimension { MODELO, GRAMATURA, COR, COMBINACAO }
    public enum Sort { VALOR, PEDIDOS, ISCAS }
    public record Product(Long productId, Long variantId, String name, Integer weight, String color,
                          long units, BigDecimal amount) {}
    public record Customer(Long id, Long quoteNumber, String name, long orders, long units, BigDecimal amount, Instant lastOrder) {}
    public record Ranked<T>(List<T> content, int page, boolean more) {}
    public record LargestOrder(long orderNumber, long quoteNumber, String client, long units, BigDecimal amount, Instant confirmedAt) {}

    public record Operations(Indicators queue, ModelDemand topModel, Instant checkedAt) {}
    public record Alert(String type, long count) {}
    public record Event(String type, String reference, String label, Instant at, String admin) {}
    public record Summary(DashboardPeriods.Selection period, List<String> commercial, List<String> production,
                          List<String> attention, List<String> actions) {}
}
