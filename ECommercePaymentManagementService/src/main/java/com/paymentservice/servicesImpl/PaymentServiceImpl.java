package com.paymentservice.servicesImpl;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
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
import com.paymentservice.services.PaymentService;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;

@Service
@Transactional
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {

	private final PaymentRepository paymentRepository;
	private final StreamBridge streamBridge;
	private final OrderFeignClient orderFeignClient;

	@Override
	@CircuitBreaker(name = "paymentServiceCB", fallbackMethod = "createPaymentFallback")
	public PaymentResponse createPayment(Long userId, PaymentRequest request) {

		OrderResponse order = orderFeignClient.getOrderById(request.getOrderId());
		if (order == null) {
			throw new RuntimeException("Order not found: " + request.getOrderId());
		}

		PaymentMethod method;
		try {
			method = PaymentMethod.valueOf(request.getMethod().toUpperCase());
		} catch (Exception e) {
			throw new RuntimeException("Invalid payment method: " + request.getMethod());
		}

		double requestedAmount = request.getAmount();
		double orderAmount = order.getTotalAmount();

		if (requestedAmount > orderAmount) {
			throw new RuntimeException(
					"Payment amount (" + requestedAmount + ") exceeds order total (" + orderAmount + "). Cannot process."
			);
		}

		boolean isFullPayment = Double.compare(requestedAmount, orderAmount) == 0;
		System.out.println(isFullPayment);
		System.out.println(orderAmount);
		System.out.println(requestedAmount);
		double storedAmount = isFullPayment ? 0 : (orderAmount - requestedAmount);


		Payment payment = Payment.builder()
				.userId(userId)
				.orderId(request.getOrderId())
				.amount(storedAmount)
				.method(method)
				.status(PaymentStatus.PENDING)
				.transactionId(UUID.randomUUID().toString())
				.createdAt(LocalDateTime.now())
				.updatedAt(LocalDateTime.now())
				.build();

		if (isFullPayment) {
			try {
				payment.setStatus(PaymentStatus.SUCCESS);
				processPayment(payment);
			} catch (Exception e) {
				payment.setStatus(PaymentStatus.FAILED);
			}
		}
		Payment saved = paymentRepository.save(payment);

		if (PaymentStatus.SUCCESS.equals(saved.getStatus())) {
			publishPaymentEvent(saved);
			orderFeignClient.confirmOrder(saved.getOrderId());

		} else if (PaymentStatus.FAILED.equals(saved.getStatus())) {
			orderFeignClient.cancelOrder(saved.getOrderId());

		} else {
			double remainingAmount = orderAmount - requestedAmount;

			UpdateAmountRequest updateRequest = new UpdateAmountRequest(remainingAmount);
			orderFeignClient.updateOrderAmount(saved.getOrderId(), updateRequest);  // ✅ update order amount

			publishPaymentEvent(saved);
		}

		return mapToResponse(saved);
	}
	public PaymentResponse createPaymentFallback(Long UserId,PaymentRequest request, Exception ex) {

		return PaymentResponse.builder()
				.id(null)
				.orderId(request.getOrderId())
				.userId(UserId)
				.amount(request.getAmount())
				.status("FAILED")
				.method(request.getMethod())
				.transactionId(null)
				.build();
	}

	private void publishPaymentEvent(Payment payment) {
		try {
			PaymentEvent event = PaymentEvent.builder().paymentId(payment.getId()).orderId(payment.getOrderId())
					.userId(payment.getUserId()).amount(payment.getAmount()).status(payment.getStatus().name())
					.method(payment.getMethod().name()).transactionId(payment.getTransactionId()).build();
			streamBridge.send("paymentNotification-out-0", event);
		} catch (Exception e) {
			System.out.println("❌ Failed to publish payment event: " + e.getMessage());
		}
	}

	private void processPayment(Payment payment) {
		System.out.println("💳 Processing payment of ₹" + payment.getAmount() + " via " + payment.getMethod());
	}

	@Override
	@CircuitBreaker(name = "paymentServiceCB", fallbackMethod = "getByIdFallback")
	public PaymentResponse getById(Long id) {
		Payment payment = paymentRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + id));
		return mapToResponse(payment);
	}

	public PaymentResponse getByIdFallback(Long id, Throwable t) {
		throw new RuntimeException("Unable to fetch payment. Please try again later.", t);
	}

	@Override
	@CircuitBreaker(name = "paymentServiceCB", fallbackMethod = "getPaymentsByUserIdFallback")
	public List<PaymentResponse> getPaymentsByUserId(Long userId) {
		return paymentRepository.findByUserId(userId).stream().map(this::mapToResponse).collect(Collectors.toList());
	}

	public List<PaymentResponse> getPaymentsByUserIdFallback(Long userId, Throwable t) {
		throw new RuntimeException("Unable to fetch user payments. Please try again later.", t);
	}

	@Override
	@CircuitBreaker(name = "paymentServiceCB", fallbackMethod = "getPaymentsByOrderIdFallback")
	public List<PaymentResponse> getPaymentsByOrderId(Long orderId) {
		return paymentRepository.findByOrderId(orderId).stream().map(this::mapToResponse).collect(Collectors.toList());
	}

	public List<PaymentResponse> getPaymentsByOrderIdFallback(Long orderId, Throwable t) {
		throw new RuntimeException("Unable to fetch order payments. Please try again later.", t);
	}

	@Override
	@CircuitBreaker(name = "paymentServiceCB", fallbackMethod = "getAllPaymentsFallback")
	public Page<PaymentResponse> getAllPayments(Pageable pageable) {
		return paymentRepository.findAll(pageable).map(this::mapToResponse);
	}

	public Page<PaymentResponse> getAllPaymentsFallback(Pageable pageable, Throwable t) {
		throw new RuntimeException("Unable to fetch payments list. Please try again later.", t);
	}

	@Override
	@CircuitBreaker(name = "paymentServiceCB", fallbackMethod = "refundFallback")
	public PaymentResponse refund(Long id) {
		Payment payment = paymentRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + id));
		payment.setStatus(PaymentStatus.REFUNDED);
		payment.setUpdatedAt(LocalDateTime.now());
		Payment saved = paymentRepository.save(payment);
		publishPaymentEvent(saved);
		return mapToResponse(saved);
	}

	public PaymentResponse refundFallback(Long id, Throwable t) {
		throw new RuntimeException("Refund service unavailable. Please try again later.", t);
	}

	private PaymentResponse mapToResponse(Payment payment) {
		PaymentResponse response = PaymentResponse.builder().id(payment.getId()).orderId(payment.getOrderId())
				.userId(payment.getUserId()).amount(payment.getAmount()).status(payment.getStatus().name())
				.method(payment.getMethod().name()).transactionId(payment.getTransactionId())
				.build();
		return response;
	}

	@Override
	@CircuitBreaker(name = "paymentServiceCB", fallbackMethod = "cancelPaymentByOrderFallback")
	public PaymentResponse cancelPaymentByOrder(Long orderId) {
		Payment payment = paymentRepository.findByOrderId(orderId).stream().findFirst()
				.orElseThrow(() -> new ResourceNotFoundException("Payment not found for orderId: " + orderId));
		if (PaymentStatus.SUCCESS.equals(payment.getStatus()) || PaymentStatus.PENDING.equals(payment.getStatus())) {
			payment.setStatus(PaymentStatus.REFUNDED);
			payment.setUpdatedAt(LocalDateTime.now());
			Payment saved = paymentRepository.save(payment);
			publishPaymentEvent(saved);
			return mapToResponse(saved);
		}
		return mapToResponse(payment);
	}

	public PaymentResponse cancelPaymentByOrderFallback(Long orderId, Exception ex) {

		System.out.println("Circuit Breaker triggered for cancelPaymentByOrder: " + ex.getMessage());

		return PaymentResponse.builder()
				.orderId(orderId)
				.status("FAILED")
				.method("UNKNOWN")
				.transactionId(null)
				.amount(0.0)
				.build();
	}


}