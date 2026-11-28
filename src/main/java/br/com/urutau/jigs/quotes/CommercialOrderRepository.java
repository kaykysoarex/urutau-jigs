
package br.com.urutau.jigs.quotes;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface CommercialOrderRepository extends JpaRepository<CommercialOrder, Long> {
    Optional<CommercialOrder> findByQuoteId(long quoteId);

    @org.springframework.data.jpa.repository.Query("""
        select new br.com.urutau.jigs.quotes.CommercialReadModel$Confirmation(o.number, o.confirmedAt)
        from CommercialOrder o where o.number in :numbers
        """)
    java.util.List<CommercialReadModel.Confirmation> confirmations(
        @org.springframework.data.repository.query.Param("numbers") java.util.Collection<Long> numbers);
    @org.springframework.data.jpa.repository.Query("""
        select new br.com.urutau.jigs.quotes.CommercialOrderRepository$Delivery(o.quote.id, o.deliveredAt)
        from CommercialOrder o where o.quote.id in :quoteIds
        """)
    java.util.List<Delivery> deliveries(@org.springframework.data.repository.query.Param("quoteIds") java.util.Collection<Long> quoteIds);

    record Delivery(long quoteId, java.time.Instant deliveredAt) {}

    long countByQuoteStatusAndDeliveredAtIsNotNull(QuoteDtos.Status status);
}
