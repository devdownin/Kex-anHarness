package shop.orders;
import jakarta.persistence.EntityManager;
import org.springframework.kafka.core.KafkaTemplate;
public class OrderService {
    void place(KafkaTemplate<String, String> kafkaTemplate) {
        kafkaTemplate.send("orders.created", id, json);
    }
}
