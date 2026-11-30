package br.com.urutau.jigs.ai;

import static br.com.urutau.jigs.ai.AssistantLanguage.*;
import static br.com.urutau.jigs.ai.AssistantTools.*;
import static br.com.urutau.jigs.production.ManufacturingDtos.*;

import br.com.urutau.jigs.catalog.CatalogDtos.ProductView;
import br.com.urutau.jigs.catalog.CatalogService;
import br.com.urutau.jigs.production.ManufacturingReports;
import br.com.urutau.jigs.production.ManufacturingService;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
class AssistantManufacturing {
    private static final Pattern LABELED_COLOR = Pattern.compile("(?iu)\\bcor\\s*[:#]?\\s*([a-z0-9][a-z0-9-]{0,15})(?![a-z0-9-])");
    private static final Action HISTORY = new Action("nav", "historico-fabricacao", "Abrir histórico de fabricação");
    private static final Action DEMAND = new Action("nav", "fabricacao-consolidada", "Abrir fabricação consolidada");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
        .withZone(ZoneId.of("America/Sao_Paulo"));
    private final ManufacturingService manufacturing;
    private final ManufacturingReports reports;
    private final CatalogService catalog;

    AssistantManufacturing(ManufacturingService manufacturing, ManufacturingReports reports, CatalogService catalog) {
        this.manufacturing = manufacturing;
        this.reports = reports;
        this.catalog = catalog;
    }

    record Selection(Long model, Integer weight, String color) {}

    static boolean handles(String text, AssistantCoordinator.Context context) {
        if (has(text, "estoque", "materia prima", "distribua", "distribuir", "pronto para entrega", "pronto para a entrega",
            "ordem fifo", "conclua", "altere a prioridade", "consumo de material")) return false;
        if (text.startsWith("motivo ") && context.manufacturingCorrection != null) return true;
        if (has(text, "corrija", "corrigir") && has(text, "lote", "registro", "fabricacao")) return true;
        if (has(text, "fabriquei", "produzi ", "acabei de produzir", "registre a fabricacao", "registre a producao", "registros que fiz",
            "historico de fabricacao", "foram fabricadas", "fabricamos", "maior producao",
            "fabricadas hoje", "progresso da fabricacao", "quanto ainda precisamos fabricar", "produtividade")) return true;
        if (has(text, "quantas", "quanto") && has(text, "unidades fabricadas", "unidades produzidas",
            "foram produzidas")) return true;
        return text.startsWith("registre ") && (has(text, " cor ", "producao", "fabricacao", "combinacao")
            || context.fabrication != null && has(text, " mais ", "unidades"));
    }

    Reply answer(Actor actor, String raw, String text, AssistantCoordinator.Context context) {
        var user = actor.name();
        if (has(text, "corrija", "corrigir") || text.startsWith("motivo ") && context.manufacturingCorrection != null) {
            return correct(user, raw, text, context);
        }
        if (has(text, "fabriquei", "produzi ", "acabei de produzir", "registre")) return register(user, raw, context);
        if (has(text, "progresso da fabricacao", "quanto ainda precisamos fabricar")) {
            var result = reports.productivity(new HistoryFilter(Period.MES, null, null, null, null, null, null, null, null)).current();
            var facts = new ArrayList<>(List.of(result.demand() + " unidades de demanda ativa",
                result.recorded() + " unidades fabricadas no histórico", result.available() + " disponíveis para futura distribuição",
                result.held() + " em reconciliação"));
            if (result.provisionalPercent() != null) facts.add(result.provisionalPercent() + "% de progresso consolidado provisório");
            else facts.add("Sem base segura para um percentual consolidado.");
            if (result.eligible() != null) facts.add(result.eligible() + " unidades de necessidade elegível consolidada.");
            return new Reply("O atendimento por pedido depende da distribuição individual.", List.of(new Card("Fabricação", facts, List.of(DEMAND))));
        }

        var period = has(text, "hoje") ? Period.HOJE : has(text, "ontem") ? Period.ONTEM
            : has(text, "semana") ? Period.SEMANA : Period.MES;
        var products = catalog.list();
        var product = model(text, products);
        var weights = weights(raw);
        if (weights.size() > 1) throw invalid("Informe uma gramatura por consulta.");
        Integer weight = weights.isEmpty() ? null : weights.getFirst();
        String color = color(raw);
        if (product == null && has(text, "mesma combinacao", "desse modelo") && context.fabrication != null) {
            var previous = context.fabrication;
            product = products.stream().filter(row -> row.id() == previous.model()).findFirst().orElse(null);
            if (weight == null) weight = previous.weight();
            if (color == null) color = previous.color();
        }
        if (product == null && text.matches(".*quantas (?!iscas\\b|unidades\\b|foram\\b)\\S+.*")
                && has(text, "fabricamos", "foram fabricadas", "foram produzidas")) {
            throw invalid("Informe o nome completo do modelo cadastrado para consultar a fabricação.");
        }
        Long model = product == null ? null : product.id();
        if (model != null) context.fabrication = new Selection(model, weight, color);
        var search = new HistoryFilter(period, null, null, model, null, weight, color,
            has(text, "que fiz", "meus registros") ? user : null, null);
        if (has(text, "historico", "registros que fiz", "meus registros")) {
            var history = reports.history(search, 0);
            var cards = history.content().stream().limit(8).map(row -> new Card(ManufacturingService.label(row.variant()),
                List.of((row.difference() > 0 ? "+" : "") + row.difference() + " unidades · " + row.status(),
                        DATE.format(row.at()) + " · " + row.actor(), row.origin().name()), List.of(HISTORY))).toList();
            return new Reply(cards.isEmpty() ? "Nenhum lançamento neste período." : "Lançamentos mais recentes no recorte.",
                cards.isEmpty() ? List.of(new Card("Histórico", List.of(), List.of(HISTORY))) : cards);
        }
        var productivity = reports.productivity(search);
        if (has(text, "maior producao") && !productivity.models().isEmpty()) {
            long best = productivity.models().getFirst().units();
            var leaders = productivity.models().stream().takeWhile(row -> row.units() == best)
                .map(Model::name).toList();
            return new Reply(String.join(", ", leaders) + " · " + best + " unidades por modelo no período.",
                List.of(new Card("Maior produção", List.of(), List.of(HISTORY))));
        }
        var details = new ArrayList<String>();
        if (model != null && color == null) reports.colors(search).forEach((key, units) -> details.add("Cor " + key + " · " + units + " unidades"));
        else productivity.models().stream().limit(8).forEach(row -> details.add(row.name() + " · " + row.units() + " unidades"));
        return new Reply(productivity.selected() + " unidades fabricadas no período de " + productivity.from() + " a " + productivity.through() + ".",
            List.of(new Card("Produção registrada", details.isEmpty() ? List.of("Nenhum lote efetivo no recorte.") : details, List.of(HISTORY))));
    }

    private Reply register(String user, String raw, AssistantCoordinator.Context context) {
        var products = catalog.list();
        var segments = raw.split("(?iu)\\s*(?:[;,\\n]|\\be\\s+(?=\\d+\\s))\\s*");
        var items = new ArrayList<Input>();
        Variant last = null;
        for (var segment : segments) {
            var text = AssistantCatalog.normalize(segment);
            var named = model(text, products);
            var grams = weights(segment);
            String color = color(segment);
            String number = match(segment, "^\\s*(?:(?:hoje|acabei de|registre|mais|fabriquei|produzi|produzir)\\s+)*(\\d{1,8})(?![\\d.,])\\b");
            if (number == null) number = match(segment, "\\b(?:fabriquei|produzi|registre\\s+(?:mais\\s+)?|quantidade\\s*[:=]?)\\s*(\\d{1,8})(?![\\d.,])\\b");
            if (number == null || grams.size() > 1) throw invalid("Informe uma quantidade inteira por combinação, além do modelo, da gramatura e da cor.");
            var previous = context.fabrication;
            boolean usesContext = named == null && previous != null && segments.length == 1
                && has(text, "mesma combinacao", "mais " + number + " da cor", "mais " + number + " unidades da cor");
            if (named == null && usesContext) named = products.stream().filter(row -> row.id() == previous.model()).findFirst().orElse(null);
            if (color == null && usesContext && has(text, "mesma combinacao")) color = previous.color();
            Integer weight = grams.isEmpty() ? usesContext ? previous.weight() : null : grams.getFirst();
            if (named == null || weight == null || color == null) throw invalid("Informe modelo, gramatura e cor de cada combinação. Referências ambíguas exigem revisão.");
            var keyColor = color;
            if (text.matches(".*\\bcor\\s+[a-z0-9-]+\\s+(?:ou|e)\\s+(?:cor\\s+)?\\d+.*")
                || text.matches(".*\\bou\\b.*")) throw invalid("Indique uma única combinação em cada lançamento.");
            var variants = named.variants().stream().filter(row -> row.weight() == weight && row.color().equalsIgnoreCase(keyColor)).toList();
            if (variants.size() != 1) throw invalid("A combinação de " + named.name() + ", " + weight + " g, cor " + color + " não existe.");
            var variant = variants.getFirst();
            last = new Variant(variant.id(), named.id(), named.name(), weight, variant.color());
            items.add(new Input(variant.id(), Integer.valueOf(number), ""));
        }
        var expected = manufacturing.preview(items);
        var details = expected.stream().map(row -> ManufacturingService.label(row.variant()) + " · " + row.recorded()
            + " anteriores + " + row.quantity() + " novas = " + row.projected() + " unidades"
            + (row.warning() == null ? "" : " · " + row.warning())).toList();
        if (expected.stream().anyMatch(row -> row.warning() != null)) {
            return new Reply("Revise as combinações sinalizadas antes do registro.", List.of(new Card("Lotes", details, List.of(DEMAND))));
        }
        if (expected.size() == 1 && last != null) context.fabrication = new Selection(last.productId(), last.weight(), last.color());
        else context.fabrication = null;
        return new Proposal(Tool.MANUFACTURING_REGISTER, "FABRICACAO", "lotes", new Card("Registrar fabricação", details),
            expected.stream().map(row -> row.variant().id() + "=" + row.recorded()).toList().toString(),
            expected.stream().map(row -> row.variant().id() + "=" + row.projected()).toList().toString(),
            id -> {
                var result = manufacturing.register(new LotRequest(id, items, expected), user, Origin.URUTAU_AI);
                return new Reply("Fabricação registrada.", List.of(new Card("Lotes confirmados",
                    result.entries().stream().map(row -> ManufacturingService.label(row.variant()) + " · " + row.quantity() + " unidades").toList(),
                    List.of(HISTORY))));
            }).preview();
    }

    private Reply correct(String user, String raw, String text, AssistantCoordinator.Context context) {
        CorrectionRequest pending = context.manufacturingCorrection;
        if (!text.startsWith("motivo ") || pending == null) {
            UUID id = uuid(raw);
            if (id == null && !has(text, "meu ultimo", "meu lote mais recente")) {
                throw invalid("Identifique o lote ou indique que deseja corrigir seu último registro.");
            }
            var lot = id == null ? manufacturing.last(user) : manufacturing.original(id);
            var next = match(raw, "\\bpara\\s+(\\d{1,8})(?![\\d.,])\\b");
            if (next == null) throw invalid("Informe a nova quantidade inteira do lote.");
            var prior = match(raw, "\\bde\\s+(\\d{1,8})\\s+para\\b");
            if (prior != null && Integer.parseInt(prior) != lot.effectiveQuantity()) throw invalid("A quantidade atual do lote é " + lot.effectiveQuantity() + ". Confira o histórico.");
            pending = new CorrectionRequest(null, lot.lot(), lot.revision(), Integer.valueOf(next), "");
        }
        String reason = textAfter(raw, "motivo|justificativa|porque");
        if (reason == null) {
            context.manufacturingCorrection = pending;
            return new Reply("Informe o motivo da correção. Exemplo: Motivo: contagem revisada.");
        }
        var request = new CorrectionRequest(null, pending.lot(), pending.revision(), pending.quantity(), reason);
        var change = manufacturing.previewCorrection(request);
        context.manufacturingCorrection = null;
        return new Proposal(Tool.MANUFACTURING_CORRECT, "FABRICACAO", change.lot().toString(),
            new Card("Corrigir lote de fabricação", List.of(ManufacturingService.label(change.variant()),
                change.previous() + " → " + change.quantity() + " unidades", "Justificativa: " + change.reason(),
                change.held() ? "Unidades em reconciliação não ficam disponíveis." : "O lançamento original permanece no histórico.")),
            Integer.toString(change.previous()), Integer.toString(change.quantity()), id -> {
                manufacturing.correct(new CorrectionRequest(id, change.lot(), change.revision(), change.quantity(), change.reason()), user, Origin.URUTAU_AI);
                return new Reply("Correção registrada no histórico.", List.of(new Card("Histórico", List.of(), List.of(HISTORY))));
            }).preview();
    }

    private static ProductView model(String text, List<ProductView> products) {
        var normalized = " " + text + " ";
        var matches = products.stream().filter(row -> normalized.contains(" " + AssistantCatalog.normalize(row.name()) + " ")).toList();
        var specific = matches.stream().filter(row -> matches.stream().noneMatch(other -> other.id() != row.id()
            && other.name().length() > row.name().length() && (" " + AssistantCatalog.normalize(other.name()) + " ")
                .contains(" " + AssistantCatalog.normalize(row.name()) + " "))).toList();
        if (specific.size() > 1) throw invalid("Identifique cada modelo em uma combinação separada.");
        return specific.isEmpty() ? null : specific.getFirst();
    }

    private static String color(String raw) {
        var codes = LABELED_COLOR.matcher(raw).results().map(result -> result.group(1).toUpperCase(Locale.ROOT))
            .map(value -> value.matches("[0-9]") ? "0" + value : value).distinct().toList();
        if (codes.size() > 1) throw invalid("Indique uma única cor em cada combinação.");
        return codes.isEmpty() ? null : codes.getFirst();
    }
}
