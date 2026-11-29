package br.com.urutau.jigs.dashboard;

import static br.com.urutau.jigs.dashboard.DashboardData.*;
import static br.com.urutau.jigs.production.ProductionDtos.*;

import br.com.urutau.jigs.catalog.CatalogService;
import br.com.urutau.jigs.production.ProductionDemandService;
import br.com.urutau.jigs.production.ProductionService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardOperations {
    private final JdbcClient jdbc;
    private final CatalogService catalog;
    private final ProductionService fifo;
    private final ProductionDemandService demand;

    DashboardOperations(JdbcClient jdbc, CatalogService catalog, ProductionService fifo, ProductionDemandService demand) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.fifo = fifo;
        this.demand = demand;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Operations current() {
        var queue = fifo.queue("", null, 0);
        var top = queue.indicators().orders() == 0 ? null
            : demand.load(new DemandFilter("", List.of(), null, "", null, null, DemandSort.MAIOR), 0).metrics().topModel();
        return new Operations(queue.indicators(), top, queue.checkedAt());
    }

    public List<Alert> attention(String admin) {
        long pending = jdbc.sql("select count(*) from commercial_quote where status = 'PENDENTE'").query(Long.class).single();
        long drafts = jdbc.sql("select count(*) from quote_draft where owner = :owner and content is not null")
            .param("owner", admin).query(Long.class).single();
        long prices = catalog.list().stream().filter(model -> model.active()).filter(model -> {
            var weights = model.variants().stream().filter(variant -> variant.active())
                .map(variant -> variant.weight()).collect(Collectors.toSet());
            return model.weightPrices().stream().anyMatch(weight -> weights.contains(weight.weight())
                && (weight.retailPrice() == null || weight.wholesalePrice() == null));
        }).count();
        return List.of(new Alert("PENDENTE", pending), new Alert("PRECOS", prices), new Alert("RASCUNHOS", drafts));
    }

    public List<Event> events() {
        return jdbc.sql("""
            select activity_type, reference, label, activity_at, admin from (
                select * from (
                    select 'ORCAMENTO' as activity_type, cast(q.id as char(120)) as reference,
                        q.client_name as label, q.created_at as activity_at, q.created_by as admin
                    from commercial_quote q order by q.created_at desc, q.id desc limit 10
                ) quotes_recent
                union all
                select * from (
                    select e.action, cast(e.quote_id as char(120)),
                        concat(q.client_name, ' · ', case when o.number is null then 'Orçamento nº ' else 'Pedido nº ' end,
                            coalesce(o.number, q.id)), e.occurred_at, e.actor
                    from commercial_event e join commercial_quote q on q.id = e.quote_id
                    left join commercial_order o on o.quote_id = q.id
                    where e.action in ('CONFIRMACAO', 'ENTREGA', 'CANCELAMENTO')
                    order by e.occurred_at desc, e.id desc limit 10
                ) orders_recent
                union all
                select * from (
                    select 'CLIENTE', cast(c.id as char(120)), c.name, e.occurred_at, e.actor
                    from customer_audit_event e join commercial_customer c on c.id = e.customer_id
                    where e.action = 'CADASTRO' order by e.occurred_at desc, e.id desc limit 10
                ) customers_recent
                union all
                select * from (
                    select a.tool, a.entity_ref, coalesce(p.name, a.entity_ref), a.occurred_at, a.actor
                    from assistant_audit a left join catalog_product p
                        on a.tool = 'PRODUCT_CREATE' and cast(p.id as char(120)) = a.entity_ref
                    where a.tool in ('PRODUCT_CREATE', 'PRICE_UPDATE') and a.result = 'SUCESSO'
                    order by a.occurred_at desc, a.correlation_id desc limit 10
                ) catalog_recent
            ) events
            order by activity_at desc, activity_type, reference limit 10
            """).query((rs, row) -> new Event(rs.getString("activity_type"), rs.getString("reference").strip(),
                rs.getString("label").strip(), DashboardPeriods.instant(rs.getObject("activity_at", LocalDateTime.class)),
                rs.getString("admin"))).list();
    }
}
