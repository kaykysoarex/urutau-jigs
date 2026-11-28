package br.com.urutau.jigs.ai;

import static br.com.urutau.jigs.ai.AssistantTools.*;
import static br.com.urutau.jigs.ai.AssistantTools.Tool.*;
import static br.com.urutau.jigs.ai.AssistantLanguage.*;

import br.com.urutau.jigs.catalog.CatalogService;
import br.com.urutau.jigs.catalog.CatalogDtos.ProductView;
import br.com.urutau.jigs.production.ProductionDemandService;
import br.com.urutau.jigs.production.ProductionDtos.*;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
class AssistantDemand {
    private static final Action OPEN = new Action("nav", "fabricacao-consolidada", "Abrir fabricação consolidada");
    private static final DateTimeFormatter CONFIRMATION = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm")
        .withZone(ZoneId.of("America/Sao_Paulo"));
    private final ProductionDemandService production;
    private final CatalogService catalog;

    AssistantDemand(ProductionDemandService production, CatalogService catalog) {
        this.production = production;
        this.catalog = catalog;
    }

    static boolean unsupported(String text) {
        return has(text, "estoque", "materia prima", "pronto para entrega", "pronta para entrega", "ordem fifo",
            "unidades produzidas", "unidades fabricadas", "distribua unidades", "distribuir unidades",
            "registre a producao", "conclua a fabricacao", "altere a prioridade", "consumo de material")
            && has(text, "registre", "controle", "distribu", "marque", "lance", "conclua", "altere", "quantas", "estoque", "materia prima");
    }

    static Tool intent(AdministrativeAssistant.Section section, String text, boolean contextual) {
        if (has(text, "cancele", "confirme", "cadastre", "altere", "vincule", "entregue o", "preco", "rascunho")) return null;
        if (has(text, "consolidada", "consolidado") && has(text, "abra", "abrir", "ir para")) return DEMAND_LINK;
        if (has(text, "primeiro pedido", "pedido da vez")) return null;
        if (has(text, "consolidad", "maior demanda", "menor demanda", "demanda por", "demanda total", "compare a demanda",
            "demandad", "preciso fabricar", "preciso produzir", "pedidos precisam", "pedidos relacionados", "pedido relacionado",
            "clientes estao aguardando", "necessidades dos pedidos", "iscas estao nos pedidos", "quantas") &&
            (has(text, "consolidad", "demanda", "fabric", "produ", "precisam", "relacionad", "aguardando", "iscas estao", "necessidades")
             || section == AdministrativeAssistant.Section.PRODUCTION && has(text, "gramatura", "cor"))) return DEMAND;
        return contextual && followUp(text) ? DEMAND : null;
    }

    private static boolean followUp(String text) {
        return text.startsWith("e ") && has(text, "cor", "gramatura", " g", "cliente", "pedido", "prazo") || has(text, "separe por", "dessa combinacao", "essa combinacao",
            "desse modelo", "clientes pediram", "pedidos pediram");
    }

    Reply answer(Actor actor, Tool tool, String raw, String text, AssistantCoordinator.Context context) {
        actor.name();
        if (tool == DEMAND_LINK) return new Reply("Abra a fabricação consolidada na página Produção.",
            List.of(new Card("Fabricação consolidada", List.of(), List.of(OPEN))));

        var products = catalog.list();
        String normalized = " " + text + " ";
        var matched = products.stream().filter(model -> normalized.contains(" " + AssistantCatalog.normalize(model.name()) + " ")).toList();
        var models = matched.stream().filter(candidate -> matched.stream().noneMatch(other ->
            other.id() != candidate.id() && (" " + AssistantCatalog.normalize(other.name()) + " ")
                .contains(" " + AssistantCatalog.normalize(candidate.name()) + " ") && other.name().length() > candidate.name().length()))
            .map(ProductView::id).toList();
        var grams = weights(raw);
        var explicitShade = match(raw, "\\bcor\\b\\s*[:#]?\\s*([A-Za-z0-9-]{1,16})\\b");
        var shades = explicitShade == null ? List.<String>of() : List.of(explicitShade.matches("[0-9]") ? "0" + explicitShade : explicitShade);
        if (grams.size() > 1 || shades.size() > 1) return new Reply("Informe uma gramatura e uma cor por consulta específica.");
        var prior = context.manufacturing;
        boolean follow = followUp(text) || has(text, "pedido relacionado", "pedidos relacionados") && models.isEmpty();
        if (follow && prior == null && models.isEmpty()) return new Reply("Informe o modelo, a gramatura ou a cor da demanda que deseja consultar.");
        if (models.isEmpty() && follow && prior != null) models = prior.models();
        if (follow && models.size() > 1 && has(text, "essa combinacao", "desse modelo", "dessa combinacao")) {
            return new Reply("Qual dos modelos deseja consultar? Informe o nome, a gramatura e a cor.");
        }
        if (models.isEmpty() && has(text, "um modelo", "compare") && !has(text, "maior demanda", "menor demanda")) {
            return new Reply("Informe os nomes dos modelos que deseja consultar.");
        }
        if (models.isEmpty() && text.matches(".*quantas (?!iscas\\b|unidades\\b|cores\\b).+ (preciso|estao|devem) .*")
            && !has(text, "cor ", "gramatura")) {
            return new Reply("Informe o nome completo do modelo cadastrado para consultar a demanda.");
        }
        Integer weight = grams.isEmpty() ? follow && prior != null ? prior.weight() : null : grams.getFirst();
        String color = shades.isEmpty() ? follow && prior != null && grams.isEmpty() ? prior.color() : "" : shades.getFirst();
        var deadline = AssistantProduction.deadline(text);
        if (deadline == null && follow && prior != null) deadline = prior.deadline();
        boolean ranking = has(text, "maior demanda", "menor demanda");
        var filter = new DemandFilter("", models, weight, color, deadline, null,
            ranking ? has(text, "menor demanda") ? DemandSort.MENOR : DemandSort.MAIOR : DemandSort.MODELO);
        context.manufacturing = filter;
        if (has(text, "clientes", "pedidos precisam", "pedido relacionado", "pedidos relacionados") &&
                (models.size() > 0 || weight != null || !color.isEmpty())) return related(filter);
        var report = production.load(filter, 0);
        var m = report.metrics();
        if (m.combinations() == 0) return new Reply("Nenhuma isca demandada no recorte informado.",
            List.of(new Card("Fabricação consolidada", List.of(), List.of(OPEN))));
        var cards = new ArrayList<Card>();
        var lines = new ArrayList<>(List.of(m.models() + " modelos · " + m.combinations() + " combinações"));
        if (deadline != null) lines.add("Prazo: " + AssistantProduction.label(deadline));
        if (m.topModel() != null) lines.add("Modelo com maior demanda: " + m.topModel().name() + " · " + m.topModel().units() + " unidades");
        if (m.topCombination() != null) lines.add("Combinação com maior demanda: " + describe(m.topCombination()));
        cards.add(new Card("Fabricação consolidada", lines, List.of(OPEN)));
        if (has(text, "compare", "comparacao") && models.size() > 1) {
            return new Reply(comparison(report) + (report.pages() > 1 ? "\n\nAbra a fabricação consolidada para ver os demais modelos." : ""), cards);
        }
        for (var model : report.content().stream().limit(6).toList()) {
            var detail = has(text, "separe por gramatura", "por gramatura") ? model.weights().stream().limit(16)
                .map(row -> row.weight() + " g · " + row.units() + " unidades").toList()
                : model.batches().stream().limit(16).map(AssistantDemand::describe).toList();
            cards.add(new Card(model.name() + " · " + model.units() + " unidades", detail));
        }
        return new Reply(m.units() + " iscas demandadas em " + m.orders() + " pedidos ativos no recorte informado."
            + (m.models() > 6 || report.content().stream().anyMatch(entry -> entry.batches().size() > 16)
                ? " Abra a fabricação consolidada para consultar o detalhamento completo e aplicar os filtros." : ""), cards);
    }

    private static String comparison(Demand report) {
        var body = new StringBuilder("Demanda por modelo no recorte informado.\n\n| Modelo | Iscas demandadas |\n| --- | --- |\n");
        for (var model : report.content()) {
            String name = model.name().replace('|', '·').replaceAll("\\R", " ");
            body.append("| ").append(name).append(" | ").append(model.units()).append(" |\n");
        }
        return body.toString();
    }

    private Reply related(DemandFilter filter) {
        var report = production.related(filter, 0);
        var cards = report.content().stream().map(row -> new Card(
            row.position() + "º na fila · Pedido nº " + row.orderNumber() + " · " + row.clientName(),
            List.of(row.units() + " unidades no recorte", "Confirmação: " + CONFIRMATION.format(row.confirmedAt()),
                AssistantProduction.label(row.deadline()) + (row.expectedOn() == null ? "" : " · " + row.expectedOn())),
            List.of(new Action("order", Long.toString(row.quoteNumber()), "Abrir pedido")), "EM_PRODUCAO")).toList();
        var all = new ArrayList<>(cards);
        all.add(new Card("Fabricação consolidada", List.of(), List.of(OPEN)));
        return new Reply(report.orders() == 0 ? "Nenhum pedido ativo corresponde ao recorte."
            : report.orders() + " pedidos relacionados · " + report.units() + " unidades."
                + (report.orders() > 1 ? " Selecione o pedido que deseja abrir." : "")
                + (report.orders() > cards.size() ? " Abra a fabricação consolidada para ver os demais." : ""), all);
    }

    private static String describe(DemandBatch row) {
        return row.model() + " · " + row.combination().weight() + " g · Cor " + row.combination().color()
            + " · " + row.units() + " unidades" + (row.available() ? "" : " · Desativada no catálogo");
    }
}
