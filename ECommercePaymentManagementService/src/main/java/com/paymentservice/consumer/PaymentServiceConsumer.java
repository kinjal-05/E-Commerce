package com.paymentservice.consumer;

import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;
import com.paymentservice.commondtos.UserDeletedEvent;
import com.paymentservice.enums.PaymentStatus;
import com.paymentservice.models.Payment;
import com.paymentservice.repositories.PaymentRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Service;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentServiceConsumer {

	private final PaymentRepository paymentRepository;

	@Bean
	public Consumer<UserDeletedEvent> userDeleted() {
		return event -> {
			log.info("📩 Payment Service received user-deleted for userId: {}", event.getUserId());

			List<Payment> payments = paymentRepository.findByUserId(event.getUserId());

			payments.forEach(payment -> {
				if (payment.getStatus() == PaymentStatus.PENDING) {
					paymentRepository.save(
							payment.toBuilder().status(PaymentStatus.FAILED).updatedAt(LocalDateTime.now()).build());
					log.info("✅ Payment #{} cancelled", payment.getId());
				}

				if (payment.getStatus() == PaymentStatus.SUCCESS) {
					paymentRepository.save(
							payment.toBuilder().status(PaymentStatus.REFUNDED).updatedAt(LocalDateTime.now()).build());
					log.info("✅ Payment #{} refunded", payment.getId());
				}
			});
		};
	}
}
