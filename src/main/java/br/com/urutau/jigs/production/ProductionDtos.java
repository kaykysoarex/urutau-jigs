package br.com.urutau.jigs.production;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class ProductionDtos {
    private ProductionDtos() {}

    public enum Deadline { ATRASADO, VENCE_HOJE, PROXIMO, DENTRO_DO_PRAZO, SEM_PRAZO }
    public enum Status { EM_PRODUCAO }

    public record Entry(long position, long orderNumber, long quoteNumber, String clientName,
                        int units, @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal total,
                        Instant confirmedAt, LocalDate expectedOn, Deadline deadline, Status status) {}

    public record Indicators(long orders, long demandedUnits, long overdue, long upcoming, long dueToday, Entry first) {}

    public record Queue(Indicators indicators, List<Entry> content, int page, long pages, long matches, Instant checkedAt) {}

    // Stable identifiers are separate from the labels printed on the confirmed document.
    public record Combination(Long productId, long variantId, int weight, String color) {}

    public record ManufacturingItem(Combination combination, String model, long units, boolean available) {}

    public record Detail(Entry order, String phone, String notes, List<ManufacturingItem> items) {}

    public enum Availability { ATIVO, DESATIVADO }
    public enum DemandSort { MODELO, MAIOR, MENOR, GRAMATURA, COR, FIFO }

    public record DemandFilter(String search, List<Long> models, Integer weight, String color,
                               Deadline deadline, Availability availability, DemandSort sort) {}

    public record DemandBatch(Combination combination, String model, long units, boolean available, long firstPosition) {}
    public record DemandModel(long productId, String name, List<String> historicalNames, long units, List<WeightDemand> weights, List<DemandBatch> batches) {}
    public record WeightDemand(int weight, long units) {}
    public record RelatedDemand(long units, int orders, List<DemandOrder> content) {}
    public record ModelDemand(long productId, String name, long units) {}
    public record DemandMetrics(long orders, long units, int models, int combinations, ModelDemand topModel, DemandBatch topCombination) {}
    public record Demand(long queueOrders, long queueUnits, boolean filtered, DemandMetrics metrics,
                         List<DemandModel> content, int page, int pages, Instant checkedAt) {}
    public record DemandOrder(long position, long orderNumber, long quoteNumber, String clientName, long units,
                              Instant confirmedAt, LocalDate expectedOn, Deadline deadline) {}
    public record DemandTrace(DemandBatch batch, List<DemandOrder> content, int page, int pages, int orders, Instant checkedAt) {}
}
