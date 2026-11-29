package br.com.urutau.jigs.dashboard;

import static br.com.urutau.jigs.dashboard.DashboardData.*;
import static br.com.urutau.jigs.dashboard.DashboardPeriods.Preset;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/dashboard")
class DashboardController {
    private final DashboardPeriods periods;
    private final DashboardCommercial commercial;
    private final DashboardRankings rankings;
    private final DashboardOperations operations;
    private final DashboardInsights insights;

    DashboardController(DashboardPeriods periods, DashboardCommercial commercial, DashboardRankings rankings,
                        DashboardOperations operations, DashboardInsights insights) {
        this.periods = periods;
        this.commercial = commercial;
        this.rankings = rankings;
        this.operations = operations;
        this.insights = insights;
    }

    record Filter(Preset preset, @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                  @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate through) {}

    @GetMapping("/commercial")
    ResponseEntity<Commercial> commercial(@ModelAttribute Filter filter) {
        return response(commercial.report(select(filter)));
    }

    @GetMapping("/evolution")
    ResponseEntity<Series> evolution(@ModelAttribute Filter filter, @RequestParam(defaultValue = "AUTO") Granularity granularity) {
        return response(commercial.evolution(select(filter).current(), granularity));
    }

    @GetMapping("/products")
    ResponseEntity<Ranked<Product>> products(@ModelAttribute Filter filter, @RequestParam(defaultValue = "MODELO") Dimension dimension,
                                             @RequestParam(defaultValue = "ISCAS") Sort sort, @RequestParam(defaultValue = "0") int page) {
        return response(rankings.products(select(filter).current(), dimension, sort, page));
    }

    @GetMapping("/customers")
    ResponseEntity<Ranked<Customer>> customers(@ModelAttribute Filter filter, @RequestParam(defaultValue = "VALOR") Sort sort,
                                               @RequestParam(defaultValue = "0") int page) {
        return response(rankings.customers(select(filter).current(), sort, page));
    }

    @GetMapping("/operations")
    ResponseEntity<Operations> operations() {
        return response(operations.current());
    }

    @GetMapping("/attention")
    ResponseEntity<List<Alert>> attention(Principal admin) {
        return response(operations.attention(admin.getName()));
    }

    @GetMapping("/events")
    ResponseEntity<List<Event>> events() {
        return response(operations.events());
    }

    @GetMapping("/summary")
    ResponseEntity<Summary> summary(@ModelAttribute Filter filter, Principal admin) {
        return response(insights.summarize(select(filter), admin.getName()));
    }

    private DashboardPeriods.Selection select(Filter filter) {
        return periods.select(filter.preset() == null ? Preset.MES : filter.preset(), filter.from(), filter.through());
    }

    private static <T> ResponseEntity<T> response(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
