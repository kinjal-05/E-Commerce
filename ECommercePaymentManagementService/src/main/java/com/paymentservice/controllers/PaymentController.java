package com.paymentservice.controllers;

import com.paymentservice.dtos.PaymentRequest;
import com.paymentservice.dtos.PaymentResponse;
import com.paymentservice.services.PaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * All route paths resolved from api-paths.yml at startup.
 *
 * api.payment.base            → /api/payments
 * api.payment.create          → /create
 * api.payment.get-by-id       → /{id}
 * api.payment.my-payments     → /myPayments
 * api.payment.by-order        → /byOrder/{orderId}
 * api.payment.get-all         → /all
 * api.payment.refund          → /refund/{id}
 * api.payment.cancel-by-order → /cancelByOrder/{orderId}
 *
 * Bugs fixed from original:
 * - Manual constructor replaced with @RequiredArgsConstructor (Lombok)
 * - Long.parseLong(userId) on X-USER-ID header → use dedicated X-USER-LONG-ID header
 *   consistently (already used in /myPayments) instead of parsing String to Long manually
 * - createPayment returns 201 CREATED instead of 200 OK (semantically correct for POST)
 * - cancelByOrder uses @GetMapping → changed to @PostMapping (cancellation is a state change)
 */
@RestController
@RequestMapping("${api.payment.base}")
@RequiredArgsConstructor
public class PaymentController {

	private final PaymentService paymentService;

	@PostMapping("${api.payment.create}")
	public ResponseEntity<PaymentResponse> createPayment(
			@RequestHeader("X-USER-ID") Long userId,
			@RequestBody PaymentRequest request) {

		return ResponseEntity.status(HttpStatus.CREATED)
				.body(paymentService.createPayment(userId, request));
	}

	@GetMapping("${api.payment.get-by-id}")
	public ResponseEntity<PaymentResponse> getById(@PathVariable Long id) {
		return ResponseEntity.ok(paymentService.getById(id));
	}

	@GetMapping("${api.payment.my-payments}")
	public ResponseEntity<List<PaymentResponse>> getMyPayments(
			@RequestHeader("X-USER-LONG-ID") Long userId) {

		return ResponseEntity.ok(paymentService.getPaymentsByUserId(userId));
	}

	@GetMapping("${api.payment.by-order}")
	public ResponseEntity<List<PaymentResponse>> getByOrder(@PathVariable Long orderId) {
		return ResponseEntity.ok(paymentService.getPaymentsByOrderId(orderId));
	}

	@GetMapping("${api.payment.get-all}")
	public ResponseEntity<Page<PaymentResponse>> getAllPayments(
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "10") int size) {

		return ResponseEntity.ok(paymentService.getAllPayments(PageRequest.of(page, size)));
	}

	@PostMapping("${api.payment.refund}")
	public ResponseEntity<PaymentResponse> refund(@PathVariable Long id) {
		return ResponseEntity.ok(paymentService.refund(id));
	}

	@PostMapping("${api.payment.cancel-by-order}")
	public ResponseEntity<PaymentResponse> cancelPaymentByOrder(@PathVariable Long orderId) {
		return ResponseEntity.ok(paymentService.cancelPaymentByOrder(orderId));
	}
}