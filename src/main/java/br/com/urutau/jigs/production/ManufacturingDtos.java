package br.com.urutau.jigs.production;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class ManufacturingDtos {
    private ManufacturingDtos() {}

    public enum Origin { MANUAL, URUTAU_AI }
    public enum Period { HOJE, ONTEM, SEMANA, MES, PERSONALIZADO }
    public record Variant(long id, long productId, String model, int weight, String color) {}
    public record Balance(Variant variant, long generation, long demand, long recorded, long available, long held,
                          long potentialExcess, Long provisionalPercent, Long eligible) {}
    public record Totals(long demand, long recorded, long available, long held, Long provisionalPercent, Long eligible) {}
    public record Input(Long variant, Object quantity, String observation) {}
    public record LotRequest(UUID requestId, List<Input> items, List<Preview> expected) {}
    public record Preview(Variant variant, long generation, long demand, long recorded, long available, long held,
                          long projected, int quantity, String observation, String warning) {}
    public record CorrectionRequest(UUID requestId, UUID lot, UUID revision, Object quantity, String reason) {}
    public record Correction(UUID lot, UUID revision, Variant variant, int previous, int quantity, int difference,
                             String reason, boolean held) {}
    public record Entry(UUID id, UUID lot, UUID requestId, Variant variant, Instant at, String actor, Origin origin,
                        int previous, int quantity, int difference, String observation, String status, UUID revision,
                        int effectiveQuantity) {}
    public record Receipt(UUID requestId, List<Entry> entries) {}
    public record HistoryFilter(Period period, LocalDate from, LocalDate through, Long model, Long variant, Integer weight,
                                String color, String actor, Origin origin) {}
    public record History(List<Entry> content, int page, boolean more) {}
    public record Point(LocalDate date, long units) {}
    public record Model(long id, String name, long units) {}
    public record Productivity(LocalDate from, LocalDate through, long today, long week, long month, long selected,
                               java.math.BigDecimal dailyAverage, List<Point> daily, List<Model> models, Totals current) {}
}
