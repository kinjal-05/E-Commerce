package com.paymentservice.feignClient;

import com.paymentservice.commondtos.OrderResponse;
import com.paymentservice.commondtos.UpdateAmountRequest;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name = "ORDER-SERVICE")
public interface OrderFeignClient {

	@GetMapping("/api/orders/v1/getById/{orderId}")
	OrderResponse getOrderById( @PathVariable Long orderId);

	@PostMapping("/api/orders/v1/confirm/{orderId}")
	void confirmOrder(@PathVariable Long orderId);

	@DeleteMapping("/api/orders/v1/cancel/{orderId}")
	void cancelOrder(@PathVariable Long orderId);

	@PutMapping("/api/orders/v1/updateAmount/{id}")
	void updateOrderAmount(@PathVariable("id") Long id, @RequestBody UpdateAmountRequest request);
}
