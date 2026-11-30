package br.com.urutau.jigs.production;

import static br.com.urutau.jigs.production.ManufacturingDtos.*;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/manufacturing")
class ManufacturingController {
    private final ManufacturingService manufacturing;
    private final ManufacturingReports reports;

    ManufacturingController(ManufacturingService manufacturing, ManufacturingReports reports) {
        this.manufacturing = manufacturing;
        this.reports = reports;
    }

    @GetMapping("/balances")
    ResponseEntity<List<Balance>> balances() { return response(manufacturing.balances()); }

    @PostMapping("/preview")
    ResponseEntity<List<Preview>> preview(@RequestBody List<Input> items) { return response(manufacturing.preview(items)); }

    @PostMapping("/lots")
    ResponseEntity<Receipt> register(@RequestBody LotRequest request, Principal admin) {
        return response(manufacturing.register(request, admin.getName(), Origin.MANUAL));
    }

    @GetMapping("/attempts/{id}")
    ResponseEntity<Receipt> receipt(@PathVariable UUID id, Principal admin) {
        return response(manufacturing.receipt(id, admin.getName()));
    }

    @GetMapping("/lots/{id}")
    ResponseEntity<List<Entry>> lot(@PathVariable UUID id) { return response(manufacturing.corrections(id)); }

    @PostMapping("/corrections/preview")
    ResponseEntity<Correction> correctionPreview(@RequestBody CorrectionRequest request) {
        return response(manufacturing.previewCorrection(request));
    }

    @PostMapping("/corrections")
    ResponseEntity<Receipt> correct(@RequestBody CorrectionRequest request, Principal admin) {
        return response(manufacturing.correct(request, admin.getName(), Origin.MANUAL));
    }

    record Filters(Period period, @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                   @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate through, Long model, Long variant,
                   Integer weight, String color, String actor, Origin origin) {
        HistoryFilter history() { return new HistoryFilter(period, from, through, model, variant, weight, color, actor, origin); }
        HistoryFilter productivity() { return new HistoryFilter(period, from, through, model, variant, weight, color, null, null); }
    }

    @GetMapping("/history")
    ResponseEntity<History> history(@ModelAttribute Filters filters, @RequestParam(defaultValue = "0") int page) {
        return response(reports.history(filters.history(), page));
    }

    @GetMapping("/productivity")
    ResponseEntity<Productivity> productivity(@ModelAttribute Filters filters) {
        return response(reports.productivity(filters.productivity()));
    }

    private static <T> ResponseEntity<T> response(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
