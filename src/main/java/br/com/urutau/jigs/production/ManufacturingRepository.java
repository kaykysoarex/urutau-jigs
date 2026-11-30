package br.com.urutau.jigs.production;

import static br.com.urutau.jigs.production.ManufacturingDtos.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ManufacturingRepository {
    private static final String ENTRIES = """
        select e.*, o.actor, o.origin, o.created_at, coalesce(recent.id,e.id) as revision,
               coalesce(recent.new_quantity,e.new_quantity) as effective,
               coalesce(recent.revision_number,e.revision_number) as resolved_revision
        from manufacturing_entry e join manufacturing_operation o on o.id = e.operation_id
        left join manufacturing_entry recent on recent.original_id = coalesce(e.original_id,e.id)
            and recent.revision_number = (select max(c.revision_number) from manufacturing_entry c
                                          where c.original_id = coalesce(e.original_id,e.id))
        """;
    private final JdbcClient jdbc;

    ManufacturingRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record Identity(String actor, Origin origin, String hash) {}
    record State(Variant variant, long generation, long demand, long recorded, long available, long held) {}
    record Lot(Entry entry, long generation, int revisionNumber) {}
    record Output(long model, String name, String color, Instant at, long units) {}

    List<State> balances(List<Long> variants) {
        boolean all = variants == null;
        String activeFilter = all ? "" : " and i.variant_id in (:ids)";
        String postedFilter = all ? "" : " where e.variant_id in (:ids)";
        String subjects = all ? " where d.units is not null or posted.recorded is not null " : " where v.id in (:ids) ";
        var sql = """
            with first_departure as (
                select o.quote_id, min(e.id) as departure_id
                from commercial_order o join commercial_event e on e.quote_id = o.quote_id
                where e.action in ('ENTREGA','CANCELAMENTO')
                group by o.quote_id
            ), generation as (
                select i.variant_id, max(f.departure_id) as epoch
                from first_departure f join commercial_quote_item i on i.quote_id = f.quote_id
                %s group by i.variant_id
            ), active_demand as (
                select i.variant_id, sum(i.quantity) as units
                from commercial_order o join commercial_quote q on q.id = o.quote_id
                join commercial_quote_item i on i.quote_id = q.id
                where %s %s group by i.variant_id
            ), postings as (
                select e.variant_id, sum(e.quantity_delta) as recorded,
                    sum(case when e.departure_event = coalesce(g.epoch,0) then e.quantity_delta else 0 end) as available,
                    sum(case when e.departure_event <> coalesce(g.epoch,0) then e.quantity_delta else 0 end) as held
                from manufacturing_entry e left join generation g on g.variant_id = e.variant_id
                %s group by e.variant_id
            )
            select v.id as variant_id, v.product_id, p.name as model_name, v.weight_grams, v.color_code,
                coalesce(g.epoch,0) as epoch, coalesce(d.units,0) as demand,
                coalesce(posted.recorded,0) as recorded, coalesce(posted.available,0) as available,
                coalesce(posted.held,0) as held
            from catalog_variant v join catalog_product p on p.id = v.product_id
            left join active_demand d on d.variant_id = v.id
            left join generation g on g.variant_id = v.id
            left join postings posted on posted.variant_id = v.id
            %s order by v.id
            """.formatted(all ? "" : "where i.variant_id in (:ids)", ProductionRepository.ACTIVE_ORDER, activeFilter, postedFilter, subjects);
        var statement = jdbc.sql(sql);
        if (!all) statement.param("ids", variants);
        return statement.query((rs, row) -> new State(variant(rs), rs.getLong("epoch"), rs.getLong("demand"),
            rs.getLong("recorded"), rs.getLong("available"), rs.getLong("held"))).list();
    }

    Optional<Identity> identity(UUID id) {
        return jdbc.sql("select actor, origin, payload_hash from manufacturing_operation where id = :id")
            .param("id", id.toString()).query((rs, row) -> new Identity(rs.getString("actor"),
                Origin.valueOf(rs.getString("origin")), rs.getString("payload_hash"))).optional();
    }

    void operation(UUID id, Identity identity, Instant at) {
        jdbc.sql("""
            insert into manufacturing_operation (id, actor, origin, payload_hash, created_at)
            values (:id, :actor, :origin, :hash, :at)
            """).param("id", id.toString()).param("actor", identity.actor()).param("origin", identity.origin().name())
            .param("hash", identity.hash()).param("at", utc(at)).update();
    }

    void append(UUID operation, int line, UUID original, int revision, Variant variant, long generation,
                int previous, int quantity, String observation) {
        jdbc.sql("""
            insert into manufacturing_entry (id, operation_id, line_number, original_id, revision_number,
                variant_id, product_id, model_name, weight_grams, color_code, departure_event,
                previous_quantity, new_quantity, quantity_delta, observation)
            values (:id,:operation,:line,:original,:revision,:variant,:product,:name,:weight,:color,:generation,
                :previous,:quantity,:delta,:observation)
            """).param("id", UUID.randomUUID().toString()).param("operation", operation.toString()).param("line", line)
            .param("original", original == null ? null : original.toString()).param("revision", revision)
            .param("variant", variant.id()).param("product", variant.productId()).param("name", variant.model())
            .param("weight", variant.weight()).param("color", variant.color()).param("generation", generation)
            .param("previous", previous).param("quantity", quantity).param("delta", quantity - previous)
            .param("observation", observation).update();
    }

    Receipt receipt(UUID id) {
        return new Receipt(id, jdbc.sql(ENTRIES + " where e.operation_id = :id order by e.line_number")
            .param("id", id.toString()).query(ManufacturingRepository::entry).list());
    }

    Optional<Lot> lot(UUID id) {
        return jdbc.sql(ENTRIES + " where e.id = :id and e.original_id is null")
            .param("id", id.toString()).query((rs, row) -> new Lot(entry(rs,row), rs.getLong("departure_event"),
                rs.getInt("resolved_revision"))).optional();
    }

    Optional<UUID> lastLot(String actor) {
        return jdbc.sql(ENTRIES + """
            where e.original_id is null and o.actor = :actor
            order by o.created_at desc, o.sequence_number desc, e.line_number desc limit 1
            """).param("actor", actor).query((rs,row) -> uuid(rs,"id")).optional();
    }

    History history(HistoryFilter filter, Instant from, Instant until, int page) {
        int size = 12;
        var filters = new StringBuilder(" where o.created_at >= :from and o.created_at < :until");
        if (filter.model() != null) filters.append(" and e.product_id = :model");
        if (filter.variant() != null) filters.append(" and e.variant_id = :variant");
        if (filter.weight() != null) filters.append(" and e.weight_grams = :weight");
        if (!filter.color().isEmpty()) filters.append(" and upper(e.color_code) = :color");
        if (!filter.actor().isEmpty()) filters.append(" and lower(o.actor) = lower(:actor)");
        if (filter.origin() != null) filters.append(" and o.origin = :origin");
        var query = jdbc.sql(ENTRIES + filters + " order by o.created_at desc, o.sequence_number desc, e.line_number desc limit :size offset :offset")
            .param("from", utc(from)).param("until", utc(until)).param("size", size + 1).param("offset", (long) page * size);
        if (filter.model() != null) query.param("model", filter.model());
        if (filter.variant() != null) query.param("variant", filter.variant());
        if (filter.weight() != null) query.param("weight", filter.weight());
        if (!filter.color().isEmpty()) query.param("color", filter.color());
        if (!filter.actor().isEmpty()) query.param("actor", filter.actor());
        if (filter.origin() != null) query.param("origin", filter.origin().name());
        var rows = query.query(ManufacturingRepository::entry).list();
        return new History(rows.stream().limit(size).toList(), page, rows.size() > size);
    }

    List<Entry> corrections(UUID lot) {
        return jdbc.sql(ENTRIES + " where e.id = :lot or e.original_id = :lot order by e.revision_number")
            .param("lot", lot.toString()).query(ManufacturingRepository::entry).list();
    }

    java.util.stream.Stream<Output> output(Instant start, Instant end, Long model, Long variant, Integer weight, String color) {
        var filter = new StringBuilder();
        if (model != null) filter.append(" and lot.product_id = :model");
        if (variant != null) filter.append(" and lot.variant_id = :variant");
        if (weight != null) filter.append(" and lot.weight_grams = :weight");
        if (color != null && !color.isEmpty()) filter.append(" and upper(lot.color_code) = :color");
        var query = jdbc.sql("""
            select lot.product_id, lot.model_name, lot.color_code, o.created_at, coalesce(recent.new_quantity, lot.new_quantity) as units
            from manufacturing_entry lot join manufacturing_operation o on o.id = lot.operation_id
            left join manufacturing_entry recent on recent.original_id = lot.id and recent.revision_number =
                (select max(c.revision_number) from manufacturing_entry c where c.original_id = lot.id)
            where lot.original_id is null and o.created_at >= :start and o.created_at < :end
            """ + filter).param("start", utc(start)).param("end", utc(end));
        if (model != null) query.param("model", model);
        if (variant != null) query.param("variant", variant);
        if (weight != null) query.param("weight", weight);
        if (color != null && !color.isEmpty()) query.param("color", color);
        return query.query((rs, row) -> new Output(rs.getLong("product_id"), rs.getString("model_name"), rs.getString("color_code"),
            instant(rs,"created_at"), rs.getLong("units"))).stream();
    }

    private static Entry entry(ResultSet rs, int row) throws SQLException {
        var id = uuid(rs,"id");
        var root = uuid(rs,"original_id");
        var revision = uuid(rs,"revision");
        int effective = rs.getInt("effective");
        return new Entry(id, root == null ? id : root, uuid(rs,"operation_id"), variant(rs), instant(rs,"created_at"),
            rs.getString("actor"), Origin.valueOf(rs.getString("origin")), rs.getInt("previous_quantity"),
            rs.getInt("new_quantity"), rs.getInt("quantity_delta"), rs.getString("observation"),
            root != null ? "CORRECAO" : effective == 0 ? "ESTORNADO" : id.equals(revision) ? "REGISTRADO" : "CORRIGIDO",
            revision, effective);
    }

    private static Variant variant(ResultSet rs) throws SQLException {
        return new Variant(rs.getLong("variant_id"), rs.getLong("product_id"), rs.getString("model_name"),
            rs.getInt("weight_grams"), rs.getString("color_code"));
    }

    private static UUID uuid(ResultSet rs, String field) throws SQLException {
        var value = rs.getString(field);
        return value == null ? null : UUID.fromString(value);
    }

    private static Instant instant(ResultSet rs, String field) throws SQLException {
        return rs.getObject(field, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant at) { return LocalDateTime.ofInstant(at, ZoneOffset.UTC); }
}
