package br.com.urutau.jigs.production;

import static br.com.urutau.jigs.production.ManufacturingDtos.*;

import br.com.urutau.jigs.config.OperationAudit;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ManufacturingService {
    private static final int MAX_QUANTITY = 1_000_000;
    private final ManufacturingLock lock;
    private final ManufacturingRepository repository;
    private final OperationAudit audit;
    private final Clock clock;

    ManufacturingService(ManufacturingLock lock, ManufacturingRepository repository, OperationAudit audit, Clock clock) {
        this.lock = lock;
        this.repository = repository;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Balance> balances() {
        return repository.balances(null).stream().map(ManufacturingService::balance).toList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Balance> balances(List<Long> variants) {
        return variants.isEmpty() ? List.of() : repository.balances(variants).stream().map(ManufacturingService::balance).toList();
    }

    static Totals totals(List<Balance> balances) {
        long demand = balances.stream().mapToLong(Balance::demand).sum();
        long recorded = balances.stream().mapToLong(Balance::recorded).sum();
        long available = balances.stream().mapToLong(Balance::available).sum();
        long held = balances.stream().mapToLong(Balance::held).sum();
        return new Totals(demand, recorded, available, held, percentage(demand, available, held),
            held == 0 ? balances.stream().mapToLong(Balance::eligible).sum() : null);
    }

    private static Balance balance(ManufacturingRepository.State row) {
        return new Balance(row.variant(), row.generation(), row.demand(), row.recorded(), row.available(), row.held(),
            Math.max(0, row.held() + row.available() - row.demand()), percentage(row.demand(), row.available(), row.held()),
            row.held() == 0 ? Math.max(0, row.demand() - row.available()) : null);
    }

    private static Long percentage(long demand, long available, long held) {
        return demand == 0 || held != 0 || available > demand ? null : BigDecimal.valueOf(available).movePointRight(2)
            .divide(BigDecimal.valueOf(demand), 0, RoundingMode.DOWN).longValueExact();
    }

    private record Checked(long variant, int quantity, String observation) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Preview> preview(List<Input> items) {
        return prepare(checked(items));
    }

    private List<Preview> prepare(List<Checked> items) {
        Map<Long, Balance> current = new HashMap<>();
        repository.balances(items.stream().map(Checked::variant).toList()).forEach(row -> current.put(row.variant().id(), balance(row)));
        var results = new ArrayList<Preview>();
        for (var item : items) {
            var row = current.get(item.variant());
            if (row == null) throw invalid("A variante " + item.variant() + " não existe.");
            String warning = row.held() > 0 ? "Há unidades em reconciliação após entrega ou cancelamento."
                : row.demand() == 0 ? "A combinação não tem demanda ativa."
                : item.quantity() > row.eligible() ? "O lote ultrapassa o limite atual de " + row.eligible() + " unidades." : null;
            results.add(new Preview(row.variant(), row.generation(), row.demand(), row.recorded(), row.available(), row.held(),
                row.recorded() + item.quantity(), item.quantity(), item.observation(), warning));
        }
        return List.copyOf(results);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Receipt register(LotRequest request, String actor, Origin origin) {
        var items = checked(request.items());
        var key = required(request.requestId(), "Identifique a tentativa de registro.");
        var parts = new ArrayList<String>(List.of("lot"));
        items.forEach(item -> parts.addAll(List.of(Long.toString(item.variant()), Integer.toString(item.quantity()), item.observation())));
        var identity = new ManufacturingRepository.Identity(actor, origin, digest(parts.toArray(String[]::new)));
        lock.acquire();
        if (matches(key, identity)) return repository.receipt(key);
        var proposals = prepare(items);
        var violations = proposals.stream().filter(row -> row.warning() != null)
            .map(row -> label(row.variant()) + ": " + row.warning()).toList();
        if (!violations.isEmpty()) throw conflict(String.join(" ", violations));
        if (!proposals.equals(request.expected())) throw conflict("O saldo mudou. Atualize a prévia e confira o lançamento.");
        repository.operation(key, identity, clock.instant().truncatedTo(ChronoUnit.MICROS));
        for (var index = 0; index < proposals.size(); index++) {
            var row = proposals.get(index);
            repository.append(key, index, null, 0, row.variant(), row.generation(), 0, row.quantity(), row.observation());
        }
        if (origin == Origin.MANUAL) {
            audit.record(key, actor, "PAINEL", "MANUFACTURING_REGISTER", "FABRICACAO", key.toString(),
                proposals.stream().map(p -> p.variant().id() + "=" + p.recorded()).toList().toString(),
                proposals.stream().map(p -> p.variant().id() + "=" + p.projected()).toList().toString(), "SUCESSO");
        }
        return repository.receipt(key);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Correction previewCorrection(CorrectionRequest request) {
        return correction(request, lot(request.lot()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Receipt correct(CorrectionRequest request, String actor, Origin origin) {
        var key = required(request.requestId(), "Identifique a tentativa de correção.");
        var hash = digest("correction", String.valueOf(request.lot()), String.valueOf(request.revision()),
            Integer.toString(quantity(request.quantity(), true)), normalized(request.reason(), true));
        var identity = new ManufacturingRepository.Identity(actor, origin, hash);
        lock.acquire();
        if (matches(key, identity)) return repository.receipt(key);
        var lot = lot(request.lot());
        var change = correction(request, lot);
        repository.operation(key, identity, clock.instant().truncatedTo(ChronoUnit.MICROS));
        repository.append(key, 0, change.lot(), lot.revisionNumber() + 1, change.variant(), lot.generation(),
            change.previous(), change.quantity(), change.reason());
        if (origin == Origin.MANUAL) {
            audit.record(key, actor, "PAINEL", "MANUFACTURING_CORRECT", "FABRICACAO", change.lot().toString(),
                Integer.toString(change.previous()), Integer.toString(change.quantity()), "SUCESSO");
        }
        return repository.receipt(key);
    }

    private Correction correction(CorrectionRequest request, ManufacturingRepository.Lot lot) {
        var row = lot.entry();
        var quantity = quantity(request.quantity(), true);
        var reason = normalized(request.reason(), true);
        if (!Objects.equals(request.revision(), row.revision())) throw conflict("O lote foi corrigido. Consulte a revisão atual.");
        var balance = balance(repository.balances(List.of(row.variant().id())).getFirst());
        boolean held = lot.generation() != balance.generation();
        int difference = quantity - row.effectiveQuantity();
        if (difference == 0) throw invalid("Informe uma quantidade diferente da quantidade atual.");
        if (difference > 0 && (held || balance.eligible() == null || difference > balance.eligible())) {
            throw conflict("O aumento ultrapassa o limite elegível ou envolve unidades em reconciliação.");
        }
        return new Correction(row.lot(), row.revision(), row.variant(), row.effectiveQuantity(), quantity, difference, reason, held);
    }

    @Transactional(readOnly = true)
    public Entry original(UUID id) { return lot(id).entry(); }

    @Transactional(readOnly = true)
    public Entry last(String actor) {
        return repository.lastLot(actor).map(this::lot).map(ManufacturingRepository.Lot::entry)
            .orElseThrow(() -> missing("Você ainda não possui lançamentos de fabricação."));
    }

    @Transactional(readOnly = true)
    public List<Entry> corrections(UUID id) {
        var entries = repository.corrections(id);
        if (entries.isEmpty() || !entries.getFirst().id().equals(entries.getFirst().lot())) throw missing("Lote não encontrado.");
        return entries;
    }

    @Transactional(readOnly = true)
    public Receipt receipt(UUID key, String actor) {
        if (repository.identity(key).filter(identity -> identity.actor().equals(actor)).isEmpty()) {
            throw missing("A tentativa ainda não possui confirmação para este administrador.");
        }
        return repository.receipt(key);
    }

    private ManufacturingRepository.Lot lot(UUID id) {
        return repository.lot(required(id, "Informe o lote a corrigir.")).orElseThrow(() -> missing("Lote não encontrado."));
    }

    private boolean matches(UUID key, ManufacturingRepository.Identity identity) {
        var existing = repository.identity(key);
        if (existing.isEmpty()) return false;
        if (!existing.orElseThrow().equals(identity)) throw conflict("A identificação da tentativa já foi usada.");
        return true;
    }

    private static List<Checked> checked(List<Input> items) {
        if (items == null || items.isEmpty() || items.size() > 25) throw invalid("Informe entre 1 e 25 combinações.");
        var ids = new HashSet<Long>();
        var checked = new ArrayList<Checked>();
        for (var item : items) {
            if (item == null || item.variant() == null || item.variant() < 1 || !ids.add(item.variant())) {
                throw invalid("Informe variantes válidas sem repetições na mesma operação.");
            }
            checked.add(new Checked(item.variant(), quantity(item.quantity(), false), normalized(item.observation(), false)));
        }
        return checked;
    }

    private static int quantity(Object number, boolean allowZero) {
        if (!(number instanceof Integer || number instanceof Long)) throw invalid("Informe uma quantidade inteira.");
        long value = ((Number) number).longValue();
        if (value < (allowZero ? 0 : 1) || value > MAX_QUANTITY) {
            throw invalid("Informe uma quantidade entre " + (allowZero ? 0 : 1) + " e " + MAX_QUANTITY + ".");
        }
        return (int) value;
    }

    private static String normalized(String text, boolean required) {
        String value = text == null ? "" : text.strip();
        if (value.length() > 500 || required && value.isBlank()) throw invalid("Informe " + (required ? "a justificativa" : "a observação") + " com até 500 caracteres.");
        return value;
    }

    private static UUID required(UUID value, String message) { if (value == null) throw invalid(message); return value; }

    private static String digest(String... parts) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                sha.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                sha.update(bytes);
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static String label(Variant variant) { return variant.model() + " · " + variant.weight() + " g · Cor " + variant.color(); }

    static ResponseStatusException invalid(String reason) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason); }
    private static ResponseStatusException conflict(String reason) { return new ResponseStatusException(HttpStatus.CONFLICT, reason); }
    private static ResponseStatusException missing(String reason) { return new ResponseStatusException(HttpStatus.NOT_FOUND, reason); }
}
