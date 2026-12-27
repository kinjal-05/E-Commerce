package com.paymentservice.services;

import com.paymentservice.dtos.PaymentRequest;
import com.paymentservice.dtos.PaymentResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import java.util.List;

public interface PaymentService {
	PaymentResponse createPayment(Long userId, PaymentRequest request);
	PaymentResponse getById(Long id);
	List<PaymentResponse> getPaymentsByUserId(Long userId);
	List<PaymentResponse> getPaymentsByOrderId(Long orderId);
	Page<PaymentResponse> getAllPayments(Pageable pageable);
	PaymentResponse refund(Long id);
	PaymentResponse cancelPaymentByOrder(Long orderId);
}
