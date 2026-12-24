package shop.notifier;
import org.apache.kafka.clients.consumer.KafkaConsumer;
public class Notifier {
    void run(KafkaConsumer<String, String> consumer) {
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "notifier");
        consumer.subscribe(List.of("invoices.issued", "orders.created"));
        consumer.subscribe(topicsFromCaller);
    }
}
