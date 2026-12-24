package shop.billing;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
public class BillingListener {
    @KafkaListener(topics = "${billing.input-topic}")
    public void on(String order) {
        kafkaTemplate.send("invoices.issued", key, invoice);
    }
    @KafkaListener(topicPattern = "audit\\..*")
    public void audit(String any) { }
}
