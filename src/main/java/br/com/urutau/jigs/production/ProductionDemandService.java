package br.com.urutau.jigs.production;

import static br.com.urutau.jigs.production.ProductionDtos.*;

import br.com.urutau.jigs.quotes.CommercialReadModel;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class ProductionDemandService {
    private static final int PAGE_SIZE = 12;
    private static final Comparator<DemandBatch> BATCH_WEIGHT = Comparator.comparingInt(b -> b.combination().weight());
    private static final Comparator<DemandBatch> BATCH_COLOR = Comparator.comparing(b -> b.combination().color());
    private static final Comparator<DemandBatch> BATCH_FIFO = Comparator.comparingLong(DemandBatch::firstPosition);
    private static final Comparator<DemandBatch> BATCH_UNITS = Comparator.comparingLong(DemandBatch::units);
    private static final Comparator<DemandModel> MODEL_NAME = Comparator.comparing(DemandModel::name, String.CASE_INSENSITIVE_ORDER)
        .thenComparingLong(DemandModel::productId);
    private static final Pattern SEARCH_WEIGHT = Pattern.compile("(?iu)^([0-9]{1,5})\\s*(?:g|gramas?)?$");
    private static final Pattern SEARCH_COLOR = Pattern.compile("(?iu)^(?:cor\\s+)?([A-Z0-9-]{1,16})$");
    private final ProductionRepository repository;
    private final CommercialReadModel commercial;
    private final Clock clock;

    ProductionDemandService(ProductionRepository repository, CommercialReadModel commercial, Clock clock) {
        this.repository = repository;
        this.commercial = commercial;
        this.clock = clock;
    }

    public Demand load(DemandFilter filter, int page) {
        var at = clock.instant();
        var today = at.atZone(ProductionService.COMMERCIAL_ZONE).toLocalDate();
        var query = checked(filter, page);
        var orders = new HashSet<Long>();
        Map<Long, ModelGroup> groups = new LinkedHashMap<>();
        try (var rows = rows(query, null, today)) {
            rows.forEach(row -> {
                orders.add(row.order());
                groups.computeIfAbsent(row.combination().productId(), id -> new ModelGroup(id, row.model())).add(row);
            });
        }
        var ordered = groups.values().stream().map(group -> group.view(batchOrder(query.sort()))).sorted(modelOrder(query.sort())).toList();
        long units = ordered.stream().mapToLong(DemandModel::units).sum();
        int combinations = ordered.stream().mapToInt(group -> group.batches().size()).sum();
        var top = ordered.stream().min(Comparator.comparingLong(DemandModel::units).reversed().thenComparing(MODEL_NAME))
            .map(model -> new ModelDemand(model.productId(), model.name(), model.units())).orElse(null);
        var topBatch = ordered.stream().flatMap(group -> group.batches().stream())
            .min(batchOrder(DemandSort.MAIOR).thenComparing(DemandBatch::model, String.CASE_INSENSITIVE_ORDER)).orElse(null);
        boolean filtered = !query.search().isEmpty() || !query.models().isEmpty() || query.weight() != null
            || !query.color().isEmpty() || query.deadline() != null || query.availability() != null;
        var global = filtered ? repository.totals(today) : null;
        return new Demand(global == null ? orders.size() : global.orders(), global == null ? units : global.units(), filtered,
            new DemandMetrics(orders.size(), units, ordered.size(), combinations, top, topBatch),
            pageOf(ordered, page), page, pages(ordered.size()), at);
    }

    public DemandTrace trace(DemandFilter filter, long variant, int weight, String color, int page) {
        var query = checked(filter, page);
        if (variant < 1 || weight < 1 || color == null || !color.matches("[A-Za-z0-9-]{1,16}")) throw invalid();
        var key = new Combination(null, variant, weight, color);
        var at = clock.instant();
        var orders = orderUnits(query, key, at.atZone(ProductionService.COMMERCIAL_ZONE).toLocalDate());
        if (orders.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "A combinação está fora da demanda filtrada.");
        long units = orders.stream().mapToLong(item -> item.units).sum();
        var first = orders.getFirst().row;
        return new DemandTrace(new DemandBatch(first.combination(), first.model(), units, first.available(), first.position()),
            entries(pageOf(orders, page)), page, pages(orders.size()), orders.size(), at);
    }

    public RelatedDemand related(DemandFilter filter, int page) {
        var today = LocalDate.now(clock.withZone(ProductionService.COMMERCIAL_ZONE));
        var orders = orderUnits(checked(filter, page), null, today);
        return new RelatedDemand(orders.stream().mapToLong(item -> item.units).sum(), orders.size(), entries(pageOf(orders, page)));
    }

    private List<OrderUnits> orderUnits(DemandFilter query, Combination key, LocalDate today) {
        Map<Long, OrderUnits> orders = new LinkedHashMap<>();
        try (var rows = rows(query, key, today)) {
            rows.filter(row -> key == null || row.combination().weight() == key.weight() && row.combination().color().equals(key.color()))
                .forEach(row -> orders.computeIfAbsent(row.order(), ignored -> new OrderUnits(row)).units += row.units());
        }
        return new ArrayList<>(orders.values());
    }

    private List<DemandOrder> entries(List<OrderUnits> shown) {
        var times = commercial.confirmationTimes(shown.stream().map(item -> item.row.order()).toList());
        return shown.stream().map(item -> {
            var row = item.row;
            return new DemandOrder(row.position(), row.order(), row.quote(), row.client(), item.units, times.get(row.order()),
                row.expectedOn(), row.deadline());
        }).toList();

    }

    private java.util.stream.Stream<ProductionRepository.DemandRow> rows(DemandFilter query, Combination combination, LocalDate today) {
        var weight = SEARCH_WEIGHT.matcher(query.search());
        var color = SEARCH_COLOR.matcher(query.search());
        return repository.demand(query, ProductionService.orderNumber(query.search()), weight.matches() ? Integer.valueOf(weight.group(1)) : null,
            color.matches() ? normalizedColor(color.group(1)) : "", combination, today);
    }

    private static DemandFilter checked(DemandFilter query, int page) {
        String search = query.search() == null ? "" : query.search().strip();
        String color = query.color() == null ? "" : normalizedColor(query.color().strip());
        var ids = query.models() == null ? List.<Long>of() : query.models().stream().distinct().toList();
        if (page < 0 || search.length() > 120 || !color.matches("[A-Z0-9-]{0,16}") || ids.size() > 50
                || ids.stream().anyMatch(id -> id == null || id < 1) || query.weight() != null && query.weight() < 1) throw invalid();
        return new DemandFilter(search, ids, query.weight(), color, query.deadline(), query.availability(),
            query.sort() == null ? DemandSort.MODELO : query.sort());
    }

    private static String normalizedColor(String color) {
        return color.matches("[0-9]") ? "0" + color : color.toUpperCase(Locale.ROOT);
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe filtros de fabricação válidos.");
    }

    private static int pages(int count) {
        return (count + PAGE_SIZE - 1) / PAGE_SIZE;
    }

    private static <T> List<T> pageOf(List<T> list, int page) {
        int start = (int) Math.min(list.size(), (long) page * PAGE_SIZE);
        return List.copyOf(list.subList(start, Math.min(list.size(), start + PAGE_SIZE)));
    }

    private static Comparator<DemandBatch> batchOrder(DemandSort sort) {
        return switch (sort) {
            case MAIOR -> BATCH_UNITS.reversed();
            case MENOR -> BATCH_UNITS;
            case COR -> BATCH_COLOR;
            case FIFO -> BATCH_FIFO;
            default -> BATCH_WEIGHT;
        };
    }

    private static Comparator<DemandModel> modelOrder(DemandSort sort) {
        return switch (sort) {
            case MAIOR -> Comparator.comparingLong(DemandModel::units).reversed().thenComparing(MODEL_NAME);
            case MENOR -> Comparator.comparingLong(DemandModel::units).thenComparing(MODEL_NAME);
            case GRAMATURA, COR, FIFO -> Comparator.comparing((DemandModel model) -> model.batches().getFirst(),
                batchOrder(sort)).thenComparing(MODEL_NAME);
            default -> MODEL_NAME;
        };
    }

    private static final class ModelGroup {
        private final long id;
        private final String name;
        private final LinkedHashSet<String> names = new LinkedHashSet<>();
        private final Map<Combination, OrderUnits> batches = new LinkedHashMap<>();
        private long units;

        private ModelGroup(long id, String name) {
            this.id = id;
            this.name = name;
        }

        private void add(ProductionRepository.DemandRow row) {
            names.add(row.model());
            batches.computeIfAbsent(row.combination(), ignored -> new OrderUnits(row)).units += row.units();
            units += row.units();
        }

        private DemandModel view(Comparator<DemandBatch> order) {
            var combinations = batches.values().stream().map(batch -> new DemandBatch(batch.row.combination(),
                batch.row.model(), batch.units, batch.row.available(), batch.row.position())).sorted(order.thenComparing(BATCH_WEIGHT)
                .thenComparing(BATCH_COLOR).thenComparingLong(batch -> batch.combination().variantId())).toList();
            var weights = new java.util.TreeMap<Integer, Long>();
            combinations.forEach(batch -> weights.merge(batch.combination().weight(), batch.units(), Long::sum));
            var subtotals = weights.entrySet().stream().map(entry -> new WeightDemand(entry.getKey(), entry.getValue())).toList();
            return new DemandModel(id, name, List.copyOf(names), units, subtotals, combinations);
        }
    }

    private static final class OrderUnits {
        private final ProductionRepository.DemandRow row;
        private long units;

        private OrderUnits(ProductionRepository.DemandRow row) {
            this.row = row;
        }
    }
}
