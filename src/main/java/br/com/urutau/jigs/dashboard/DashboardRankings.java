package br.com.urutau.jigs.dashboard;

import static br.com.urutau.jigs.dashboard.DashboardCommercial.*;
import static br.com.urutau.jigs.dashboard.DashboardData.*;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DashboardRankings {
    private static final int PAGE_SIZE = 5;
    private final DashboardCommercial queries;

    DashboardRankings(DashboardCommercial queries) {
        this.queries = queries;
    }

    public Ranked<Product> products(DashboardPeriods.Window window, Dimension dimension, Sort sort, int page) {
        int offset = offset(page);
        String cols = switch (dimension) {
            case MODELO -> "v.product_id, null, min(i.model_name), null, null";
            case GRAMATURA -> "null, null, null, i.weight_grams, null";
            case COR -> "null, null, null, null, i.color_code";
            case COMBINACAO -> "v.product_id, i.variant_id, min(i.model_name), i.weight_grams, i.color_code";
        };
        String group = switch (dimension) {
            case MODELO -> "v.product_id";
            case GRAMATURA -> "i.weight_grams";
            case COR -> "i.color_code";
            case COMBINACAO -> "v.product_id, i.variant_id, i.weight_grams, i.color_code";
        };
        String sql = "select " + cols + ", sum(i.quantity) as units, sum(i.subtotal) as amount "
            + CONFIRMED + """
            join commercial_quote_item i on i.quote_id = q.id join catalog_variant v on v.id = i.variant_id
            """ + PERIOD + " group by " + group + " order by " + (sort == Sort.VALOR ? "amount" : "units")
            + " desc, " + group + " limit :limit offset :offset";
        var rows = queries.at(sql, window).param("limit", PAGE_SIZE + 1).param("offset", offset)
            .query((rs, row) -> new Product(rs.getObject(1, Long.class), rs.getObject(2, Long.class),
                rs.getString(3), rs.getObject(4, Integer.class), rs.getString(5), rs.getLong("units"),
                rs.getBigDecimal("amount"))).list();
        return ranked(rows, page);
    }

    public Ranked<Customer> customers(DashboardPeriods.Window window, Sort sort, int page) {
        int offset = offset(page);
        String column = switch (sort) { case VALOR -> "amount"; case PEDIDOS -> "orders"; case ISCAS -> "units"; };
        var rows = queries.at("""
            select c.id, case when c.id is null then q.id else null end as unlinked_quote,
                max(coalesce(c.name, q.client_name)) as name, count(*) as orders, sum(q.total_quantity) as units,
                sum(q.total) as amount, max(o.confirmed_at) as last_order
            """ + CONFIRMED + " left join commercial_customer c on c.id = q.customer_id " + PERIOD + """
            group by c.id, case when c.id is null then q.id else null end
            order by
            """ + column + " desc, name, c.id, unlinked_quote limit :limit offset :offset", window)
            .param("limit", PAGE_SIZE + 1).param("offset", offset).query((rs, row) ->
                new Customer(rs.getObject("id", Long.class), rs.getObject("unlinked_quote", Long.class),
                    rs.getString("name"), rs.getLong("orders"), rs.getLong("units"), rs.getBigDecimal("amount"),
                    DashboardPeriods.instant(rs.getObject("last_order", LocalDateTime.class)))).list();
        return ranked(rows, page);
    }

    public LargestOrder highest(DashboardPeriods.Window window) {
        return queries.at("""
            select o.number, q.id, q.client_name, q.total_quantity, q.total, o.confirmed_at
            """ + CONFIRMED + PERIOD + " order by q.total desc, o.number limit 1", window)
            .query((rs, row) -> new LargestOrder(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4),
                rs.getBigDecimal(5), DashboardPeriods.instant(rs.getObject(6, LocalDateTime.class)))).optional().orElse(null);
    }

    private static int offset(int page) {
        if (page < 0 || page > Integer.MAX_VALUE / PAGE_SIZE) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
            "Informe uma página válida.");
        return page * PAGE_SIZE;
    }

    private static <T> Ranked<T> ranked(List<T> rows, int page) {
        return new Ranked<>(rows.stream().limit(PAGE_SIZE).toList(), page, rows.size() > PAGE_SIZE);
    }
}
