package servicesImpl;

import com.paymentservice.commondtos.OrderResponse;
import com.paymentservice.commondtos.PaymentEvent;
import com.paymentservice.commondtos.UpdateAmountRequest;
import com.paymentservice.dtos.PaymentRequest;
import com.paymentservice.dtos.PaymentResponse;
import com.paymentservice.enums.PaymentMethod;
import com.paymentservice.enums.PaymentStatus;
import com.paymentservice.exceptions.ResourceNotFoundException;
import com.paymentservice.feignClient.OrderFeignClient;
import com.paymentservice.models.Payment;
import com.paymentservice.repositories.PaymentRepository;
import com.paymentservice.servicesImpl.PaymentServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("PaymentServiceImpl Tests")
class PaymentServiceImplTest {

	@Mock private PaymentRepository paymentRepository;
	@Mock private StreamBridge streamBridge;
	@Mock private OrderFeignClient orderFeignClient;

	@InjectMocks
	private PaymentServiceImpl paymentService;

	// ─────────────────────────────────────────────────────────────────────────
	// Helpers
	// ─────────────────────────────────────────────────────────────────────────

	/** Payment model assumed fields: id, userId, orderId, amount, method (PaymentMethod),
	 *  status (PaymentStatus), transactionId, createdAt, updatedAt */
	private Payment buildPayment(Long id, Long userId, Long orderId,
	                             double amount, PaymentMethod method, PaymentStatus status) {
		return Payment.builder()
				.id(id)
				.userId(userId)
				.orderId(orderId)
				.amount(amount)
				.method(method)
				.status(status)
				.transactionId("TXN-" + id)
				.createdAt(LocalDateTime.now())
				.updatedAt(LocalDateTime.now())
				.build();
	}

	/** OrderResponse assumed fields: id, userId, totalAmount, status, shippingAddress */
	private OrderResponse buildOrderResponse(Long orderId, Long userId, double totalAmount) {
		OrderResponse order = new OrderResponse();
		order.setId(orderId);
		order.setUserId(userId);
		order.setTotalAmount(totalAmount);
		return order;
	}

	/** PaymentRequest fields: orderId (Long), amount (Double), method (String) */
	private PaymentRequest buildPaymentRequest(Long orderId, double amount, String method) {
		PaymentRequest req = new PaymentRequest();
		req.setOrderId(orderId);
		req.setAmount(amount);
		req.setMethod(method);
		return req;
	}

	// =========================================================================
	// createPayment
	// =========================================================================

	@Nested
	@DisplayName("createPayment()")
	class CreatePayment {

		@Test
		@DisplayName("Full payment → status SUCCESS, confirmOrder called, event published")
		void fullPayment_successAndConfirms() {
			PaymentRequest request = buildPaymentRequest(1L, 1000.0, "UPI");
			OrderResponse order = buildOrderResponse(1L, 5L, 1000.0);

			when(orderFeignClient.getOrderById(1L)).thenReturn(order);

			Payment saved = buildPayment(1L, 5L, 1L, 0.0, PaymentMethod.UPI, PaymentStatus.SUCCESS);
			when(paymentRepository.save(any(Payment.class))).thenReturn(saved);
			when(streamBridge.send(anyString(), any())).thenReturn(true);

			PaymentResponse response = paymentService.createPayment(5L, request);

			// Full payment → storedAmount = 0, status = SUCCESS
			assertThat(response.getStatus()).isEqualTo("SUCCESS");
			verify(orderFeignClient).confirmOrder(1L);
			verify(streamBridge).send(eq("paymentNotification-out-0"), any(PaymentEvent.class));
		}

		@Test
		@DisplayName("Partial payment → PENDING status, updateOrderAmount called, event published")
		void partialPayment_pendingAndUpdatesAmount() {
			PaymentRequest request = buildPaymentRequest(1L, 600.0, "WALLET");
			OrderResponse order = buildOrderResponse(1L, 5L, 1000.0);

			when(orderFeignClient.getOrderById(1L)).thenReturn(order);

			// storedAmount = 1000 - 600 = 400, status = PENDING
			Payment saved = buildPayment(1L, 5L, 1L, 400.0, PaymentMethod.CREDIT_CARD, PaymentStatus.PENDING);
			when(paymentRepository.save(any(Payment.class))).thenReturn(saved);
			when(streamBridge.send(anyString(), any())).thenReturn(true);

			PaymentResponse response = paymentService.createPayment(5L, request);

			assertThat(response.getStatus()).isEqualTo("PENDING");

			// updateOrderAmount should be called with remainingAmount = 400.0
			ArgumentCaptor<UpdateAmountRequest> updateCaptor =
					ArgumentCaptor.forClass(UpdateAmountRequest.class);
			verify(orderFeignClient).updateOrderAmount(eq(1L), updateCaptor.capture());
			assertThat(updateCaptor.getValue().getRemainingAmount()).isEqualTo(400.0);

			verify(streamBridge).send(eq("paymentNotification-out-0"), any(PaymentEvent.class));
			verify(orderFeignClient, never()).confirmOrder(any());
			verify(orderFeignClient, never()).cancelOrder(any());
		}

		@Test
		@DisplayName("Order not found → RuntimeException")
		void orderNotFound_throwsException() {
			PaymentRequest request = buildPaymentRequest(99L, 500.0, "UPI");
			when(orderFeignClient.getOrderById(99L)).thenReturn(null);

			assertThatThrownBy(() -> paymentService.createPayment(1L, request))
					.isInstanceOf(RuntimeException.class)
					.hasMessageContaining("Order not found: 99");

			verifyNoInteractions(paymentRepository);
		}

		@Test
		@DisplayName("Invalid payment method → RuntimeException")
		void invalidMethod_throwsException() {
			PaymentRequest request = buildPaymentRequest(1L, 500.0, "BITCOIN");
			OrderResponse order = buildOrderResponse(1L, 1L, 1000.0);
			when(orderFeignClient.getOrderById(1L)).thenReturn(order);

			assertThatThrownBy(() -> paymentService.createPayment(1L, request))
					.isInstanceOf(RuntimeException.class)
					.hasMessageContaining("Invalid payment method: BITCOIN");

			verifyNoInteractions(paymentRepository);
		}

		@Test
		@DisplayName("Amount exceeds order total → RuntimeException")
		void amountExceedsTotal_throwsException() {
			PaymentRequest request = buildPaymentRequest(1L, 1500.0, "UPI");
			OrderResponse order = buildOrderResponse(1L, 1L, 1000.0);
			when(orderFeignClient.getOrderById(1L)).thenReturn(order);

			assertThatThrownBy(() -> paymentService.createPayment(1L, request))
					.isInstanceOf(RuntimeException.class)
					.hasMessageContaining("exceeds order total");

			verifyNoInteractions(paymentRepository);
		}

		@Test
		@DisplayName("FAILED payment → cancelOrder called, no event published")
		void failedPayment_cancelOrderCalled() {
			PaymentRequest request = buildPaymentRequest(1L, 1000.0, "UPI");
			OrderResponse order = buildOrderResponse(1L, 5L, 1000.0);

			when(orderFeignClient.getOrderById(1L)).thenReturn(order);

			// Simulate FAILED status saved
			Payment saved = buildPayment(1L, 5L, 1L, 0.0, PaymentMethod.UPI, PaymentStatus.FAILED);
			when(paymentRepository.save(any(Payment.class))).thenReturn(saved);

			PaymentResponse response = paymentService.createPayment(5L, request);

			assertThat(response.getStatus()).isEqualTo("FAILED");
			verify(orderFeignClient).cancelOrder(1L);
			verify(orderFeignClient, never()).confirmOrder(any());
			verifyNoInteractions(streamBridge);
		}

		@Test
		@DisplayName("Payment method is case-insensitive (lowercase input)")
		void methodCaseInsensitive_parsed() {
			PaymentRequest request = buildPaymentRequest(1L, 1000.0, "upi");
			OrderResponse order = buildOrderResponse(1L, 5L, 1000.0);

			when(orderFeignClient.getOrderById(1L)).thenReturn(order);
			Payment saved = buildPayment(1L, 5L, 1L, 0.0, PaymentMethod.UPI, PaymentStatus.SUCCESS);
			when(paymentRepository.save(any(Payment.class))).thenReturn(saved);
			when(streamBridge.send(anyString(), any())).thenReturn(true);

			assertThatNoException().isThrownBy(() -> paymentService.createPayment(5L, request));
		}

		@Test
		@DisplayName("PaymentEvent published contains correct fields")
		void paymentEvent_hasCorrectFields() {
			PaymentRequest request = buildPaymentRequest(1L, 1000.0, "WALLET");
			OrderResponse order = buildOrderResponse(1L, 5L, 1000.0);

			when(orderFeignClient.getOrderById(1L)).thenReturn(order);

			Payment saved = buildPayment(10L, 5L, 1L, 0.0, PaymentMethod.CREDIT_CARD, PaymentStatus.SUCCESS);
			when(paymentRepository.save(any(Payment.class))).thenReturn(saved);

			ArgumentCaptor<PaymentEvent> eventCaptor = ArgumentCaptor.forClass(PaymentEvent.class);
			when(streamBridge.send(eq("paymentNotification-out-0"), eventCaptor.capture()))
					.thenReturn(true);

			paymentService.createPayment(5L, request);

			PaymentEvent event = eventCaptor.getValue();
			assertThat(event.getPaymentId()).isEqualTo(10L);
			assertThat(event.getOrderId()).isEqualTo(1L);
			assertThat(event.getUserId()).isEqualTo(5L);
			assertThat(event.getStatus()).isEqualTo("SUCCESS");
			assertThat(event.getMethod()).isEqualTo("CREDIT_CARD");
		}
	}

	// =========================================================================
	// createPaymentFallback
	// =========================================================================

	@Nested
	@DisplayName("createPaymentFallback()")
	class CreatePaymentFallback {

		@Test
		@DisplayName("Returns FAILED PaymentResponse with correct fields")
		void returnsFallbackResponse() {
			PaymentRequest request = buildPaymentRequest(1L, 500.0, "UPI");
			Exception ex = new RuntimeException("CB triggered");

			PaymentResponse response = paymentService.createPaymentFallback(3L, request, ex);

			// PaymentResponse fields: id, orderId, userId, amount, status (String), method, transactionId
			assertThat(response.getId()).isNull();
			assertThat(response.getOrderId()).isEqualTo(1L);
			assertThat(response.getUserId()).isEqualTo(3L);
			assertThat(response.getAmount()).isEqualTo(500.0);
			assertThat(response.getStatus()).isEqualTo("FAILED");
			assertThat(response.getMethod()).isEqualTo("UPI");
			assertThat(response.getTransactionId()).isNull();
		}
	}

	// =========================================================================
	// getById
	// =========================================================================

	@Nested
	@DisplayName("getById()")
	class GetById {

		@Test
		@DisplayName("Existing payment → returns mapped PaymentResponse")
		void existingPayment_returnsResponse() {
			Payment payment = buildPayment(1L, 2L, 3L, 500.0, PaymentMethod.UPI, PaymentStatus.SUCCESS);
			when(paymentRepository.findById(1L)).thenReturn(Optional.of(payment));

			PaymentResponse response = paymentService.getById(1L);

			assertThat(response.getId()).isEqualTo(1L);
			assertThat(response.getUserId()).isEqualTo(2L);
			assertThat(response.getOrderId()).isEqualTo(3L);
			assertThat(response.getAmount()).isEqualTo(500.0);
			assertThat(response.getStatus()).isEqualTo("SUCCESS");
			assertThat(response.getMethod()).isEqualTo("UPI");
		}

		@Test
		@DisplayName("Non-existent payment → ResourceNotFoundException")
		void notFound_throwsException() {
			when(paymentRepository.findById(99L)).thenReturn(Optional.empty());

			assertThatThrownBy(() -> paymentService.getById(99L))
					.isInstanceOf(ResourceNotFoundException.class)
					.hasMessageContaining("Payment not found: 99");
		}
	}

	// =========================================================================
	// getPaymentsByUserId
	// =========================================================================

	@Nested
	@DisplayName("getPaymentsByUserId()")
	class GetPaymentsByUserId {

		@Test
		@DisplayName("Returns all payments for given userId")
		void returnsPaymentsForUser() {
			Payment p1 = buildPayment(1L, 5L, 10L, 500.0, PaymentMethod.UPI, PaymentStatus.SUCCESS);
			Payment p2 = buildPayment(2L, 5L, 11L, 300.0, PaymentMethod.CREDIT_CARD, PaymentStatus.PENDING);
			when(paymentRepository.findByUserId(5L)).thenReturn(List.of(p1, p2));

			List<PaymentResponse> responses = paymentService.getPaymentsByUserId(5L);

			assertThat(responses).hasSize(2);
			assertThat(responses.get(0).getStatus()).isEqualTo("SUCCESS");
			assertThat(responses.get(1).getStatus()).isEqualTo("PENDING");
		}

		@Test
		@DisplayName("No payments for user → returns empty list")
		void noPayments_returnsEmptyList() {
			when(paymentRepository.findByUserId(99L)).thenReturn(List.of());

			List<PaymentResponse> responses = paymentService.getPaymentsByUserId(99L);

			assertThat(responses).isEmpty();
		}
	}

	// =========================================================================
	// getPaymentsByOrderId
	// =========================================================================

	@Nested
	@DisplayName("getPaymentsByOrderId()")
	class GetPaymentsByOrderId {

		@Test
		@DisplayName("Returns all payments for given orderId")
		void returnsPaymentsForOrder() {
			Payment p1 = buildPayment(1L, 5L, 10L, 600.0, PaymentMethod.UPI, PaymentStatus.SUCCESS);
			Payment p2 = buildPayment(2L, 5L, 10L, 400.0, PaymentMethod.CREDIT_CARD, PaymentStatus.PENDING);
			when(paymentRepository.findByOrderId(10L)).thenReturn(List.of(p1, p2));

			List<PaymentResponse> responses = paymentService.getPaymentsByOrderId(10L);

			assertThat(responses).hasSize(2);
			assertThat(responses.get(0).getOrderId()).isEqualTo(10L);
			assertThat(responses.get(1).getOrderId()).isEqualTo(10L);
		}

		@Test
		@DisplayName("No payments for order → returns empty list")
		void noPayments_returnsEmptyList() {
			when(paymentRepository.findByOrderId(99L)).thenReturn(List.of());

			List<PaymentResponse> responses = paymentService.getPaymentsByOrderId(99L);

			assertThat(responses).isEmpty();
		}
	}

	// =========================================================================
	// getAllPayments
	// =========================================================================

	@Nested
	@DisplayName("getAllPayments()")
	class GetAllPayments {

		@Test
		@DisplayName("Returns paged PaymentResponse list")
		void returnsMappedPage() {
			Payment payment = buildPayment(1L, 1L, 1L, 500.0, PaymentMethod.UPI, PaymentStatus.SUCCESS);
			Page<Payment> page = new PageImpl<>(List.of(payment));
			Pageable pageable = PageRequest.of(0, 10);

			when(paymentRepository.findAll(pageable)).thenReturn(page);

			Page<PaymentResponse> result = paymentService.getAllPayments(pageable);

			assertThat(result.getContent()).hasSize(1);
			assertThat(result.getContent().get(0).getStatus()).isEqualTo("SUCCESS");
		}

		@Test
		@DisplayName("Empty repository → returns empty page")
		void emptyRepository_returnsEmptyPage() {
			Page<Payment> emptyPage = new PageImpl<>(List.of());
			Pageable pageable = PageRequest.of(0, 10);

			when(paymentRepository.findAll(pageable)).thenReturn(emptyPage);

			Page<PaymentResponse> result = paymentService.getAllPayments(pageable);

			assertThat(result.getContent()).isEmpty();
		}
	}

	// =========================================================================
	// refund
	// =========================================================================

	@Nested
	@DisplayName("refund()")
	class Refund {

		@Test
		@DisplayName("Existing payment → status set to REFUNDED, event published")
		void refundsSuccessfully() {
			Payment payment = buildPayment(1L, 2L, 3L, 500.0, PaymentMethod.UPI, PaymentStatus.SUCCESS);
			Payment saved   = buildPayment(1L, 2L, 3L, 500.0, PaymentMethod.UPI, PaymentStatus.REFUNDED);

			when(paymentRepository.findById(1L)).thenReturn(Optional.of(payment));
			when(paymentRepository.save(any(Payment.class))).thenReturn(saved);

			ArgumentCaptor<PaymentEvent> eventCaptor = ArgumentCaptor.forClass(PaymentEvent.class);
			when(streamBridge.send(eq("paymentNotification-out-0"), eventCaptor.capture()))
					.thenReturn(true);

			PaymentResponse response = paymentService.refund(1L);

			assertThat(response.getStatus()).isEqualTo("REFUNDED");
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
			verify(paymentRepository).save(payment);

			PaymentEvent event = eventCaptor.getValue();
			assertThat(event.getStatus()).isEqualTo("REFUNDED");
		}

		@Test
		@DisplayName("Non-existent payment → ResourceNotFoundException")
		void notFound_throwsException() {
			when(paymentRepository.findById(99L)).thenReturn(Optional.empty());

			assertThatThrownBy(() -> paymentService.refund(99L))
					.isInstanceOf(ResourceNotFoundException.class)
					.hasMessageContaining("Payment not found: 99");
		}

		@Test
		@DisplayName("updatedAt is refreshed on refund")
		void updatedAt_refreshedOnRefund() {
			Payment payment = buildPayment(1L, 1L, 1L, 200.0, PaymentMethod.CREDIT_CARD, PaymentStatus.SUCCESS);
			LocalDateTime before = payment.getUpdatedAt();

			when(paymentRepository.findById(1L)).thenReturn(Optional.of(payment));
			when(paymentRepository.save(any())).thenReturn(payment);
			when(streamBridge.send(anyString(), any())).thenReturn(true);

			paymentService.refund(1L);

			assertThat(payment.getUpdatedAt()).isAfterOrEqualTo(before);
		}
	}

	// =========================================================================
	// cancelPaymentByOrder
	// =========================================================================

	@Nested
	@DisplayName("cancelPaymentByOrder()")
	class CancelPaymentByOrder {

		@Test
		@DisplayName("SUCCESS payment → set to REFUNDED and event published")
		void successPayment_refunded() {
			Payment payment = buildPayment(1L, 2L, 10L, 500.0, PaymentMethod.UPI, PaymentStatus.SUCCESS);
			Payment saved   = buildPayment(1L, 2L, 10L, 500.0, PaymentMethod.UPI, PaymentStatus.REFUNDED);

			when(paymentRepository.findByOrderId(10L)).thenReturn(List.of(payment));
			when(paymentRepository.save(any())).thenReturn(saved);
			when(streamBridge.send(anyString(), any())).thenReturn(true);

			PaymentResponse response = paymentService.cancelPaymentByOrder(10L);

			assertThat(response.getStatus()).isEqualTo("REFUNDED");
			assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
			verify(paymentRepository).save(payment);
			verify(streamBridge).send(eq("paymentNotification-out-0"), any(PaymentEvent.class));
		}

		@Test
		@DisplayName("PENDING payment → set to REFUNDED and event published")
		void pendingPayment_refunded() {
			Payment payment = buildPayment(1L, 2L, 10L, 300.0, PaymentMethod.CREDIT_CARD, PaymentStatus.PENDING);
			Payment saved   = buildPayment(1L, 2L, 10L, 300.0, PaymentMethod.CREDIT_CARD, PaymentStatus.REFUNDED);

			when(paymentRepository.findByOrderId(10L)).thenReturn(List.of(payment));
			when(paymentRepository.save(any())).thenReturn(saved);
			when(streamBridge.send(anyString(), any())).thenReturn(true);

			PaymentResponse response = paymentService.cancelPaymentByOrder(10L);

			assertThat(response.getStatus()).isEqualTo("REFUNDED");
		}

		@Test
		@DisplayName("Already REFUNDED payment → returned as-is without saving")
		void alreadyRefunded_noSave() {
			Payment payment = buildPayment(1L, 2L, 10L, 500.0, PaymentMethod.UPI, PaymentStatus.REFUNDED);
			when(paymentRepository.findByOrderId(10L)).thenReturn(List.of(payment));

			PaymentResponse response = paymentService.cancelPaymentByOrder(10L);

			assertThat(response.getStatus()).isEqualTo("REFUNDED");
			verify(paymentRepository, never()).save(any());
			verifyNoInteractions(streamBridge);
		}

		@Test
		@DisplayName("FAILED payment → returned as-is without saving")
		void failedPayment_noSave() {
			Payment payment = buildPayment(1L, 2L, 10L, 500.0, PaymentMethod.UPI, PaymentStatus.FAILED);
			when(paymentRepository.findByOrderId(10L)).thenReturn(List.of(payment));

			PaymentResponse response = paymentService.cancelPaymentByOrder(10L);

			assertThat(response.getStatus()).isEqualTo("FAILED");
			verify(paymentRepository, never()).save(any());
			verifyNoInteractions(streamBridge);
		}

		@Test
		@DisplayName("No payment for orderId → ResourceNotFoundException")
		void notFound_throwsException() {
			when(paymentRepository.findByOrderId(99L)).thenReturn(List.of());

			assertThatThrownBy(() -> paymentService.cancelPaymentByOrder(99L))
					.isInstanceOf(ResourceNotFoundException.class)
					.hasMessageContaining("Payment not found for orderId: 99");
		}
	}

	// =========================================================================
	// cancelPaymentByOrderFallback
	// =========================================================================

	@Nested
	@DisplayName("cancelPaymentByOrderFallback()")
	class CancelPaymentByOrderFallback {

		@Test
		@DisplayName("Returns FAILED PaymentResponse with orderId and zeroed amount")
		void returnsFallbackResponse() {
			Exception ex = new RuntimeException("CB triggered");

			PaymentResponse response = paymentService.cancelPaymentByOrderFallback(55L, ex);

			assertThat(response.getOrderId()).isEqualTo(55L);
			assertThat(response.getStatus()).isEqualTo("FAILED");
			assertThat(response.getMethod()).isEqualTo("UNKNOWN");
			assertThat(response.getTransactionId()).isNull();
			assertThat(response.getAmount()).isEqualTo(0.0);
		}
	}
}