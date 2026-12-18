package com.sandbox.scanner.service;

import com.sandbox.scanner.entity.OutboxEventEntity;
import com.sandbox.scanner.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxRelayService {

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, byte[]> kafkaTemplate;
    private final TransactionTemplate transactionTemplate;

    @Scheduled(fixedDelay = 300)
    public void relayPendingEvents() {
        List<OutboxEventEntity> pending = outboxEventRepository.findTop50ByPublishedFalseOrderByCreatedAtAsc();
        for (OutboxEventEntity event : pending) {
            try {
                kafkaTemplate.send(event.getTopic(), event.getAggregateId().toString(), event.getPayload()).get();

                transactionTemplate.executeWithoutResult(status -> {
                    event.setPublished(true);
                    outboxEventRepository.save(event);
                });

                log.info("Relayed outbox event {} for document {} to topic {}", event.getId(), event.getAggregateId(), event.getTopic());
            } catch (Exception e) {
                log.error("Failed to relay outbox event {}", event.getId(), e);
                break;
            }
        }
    }
}