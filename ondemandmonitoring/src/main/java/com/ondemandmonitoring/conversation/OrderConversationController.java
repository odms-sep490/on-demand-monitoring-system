package com.ondemandmonitoring.conversation;

import com.ondemandmonitoring.common.api.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/customer/order-conversations")
@PreAuthorize("hasRole('CUSTOMER')") @RequiredArgsConstructor
public class OrderConversationController {
    private final OrderConversationService service;
    private final MimiLlmRouterService mimiLlmRouterService;

    @PostMapping("/mimi-route")
    public ApiResponse<MimiLlmRouterService.RouteResponse> mimiRoute(
            @RequestHeader(value = "X-MiMi-Trace-Id", required = false) String traceId,
            @Valid @RequestBody MimiLlmRouterService.RouteRequest input) {
        return ApiResponse.ok(mimiLlmRouterService.route(input, traceId));
    }
    public record Speech(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max=1500) String text) {}
    @PostMapping(value="/{id}/speech")
    public org.springframework.http.ResponseEntity<byte[]> speech(@PathVariable String id, @Valid @RequestBody Speech input) {
        var audio = service.speech(id, input.text());
        return org.springframework.http.ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .header("Content-Type", audio.contentType())
                .header("X-TTS-Provider", audio.provider())
                .header("X-TTS-Model", audio.modelId())
                .header("X-TTS-Cache", audio.cacheHit() ? "HIT" : "MISS")
                .header("X-TTS-Latency-Ms", String.valueOf(audio.latencyMs()))
                .body(audio.bytes());
    }
    @PostMapping(value="/{id}/speech/stream")
    public org.springframework.http.ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> speechStream(
            @PathVariable String id, @Valid @RequestBody Speech input) {
        var stream = service.speechStream(id, input.text());
        return org.springframework.http.ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .header("Content-Type", stream.contentType())
                .header("X-TTS-Provider", stream.provider())
                .header("X-TTS-Model", stream.modelId())
                .header("X-TTS-Cache", stream.cacheHit() ? "HIT" : "MISS")
                .header("X-TTS-TTFB-Ms", String.valueOf(stream.ttfbMs()))
                .body(stream.body());
    }
    @PostMapping(value="/transcribe",consumes="multipart/form-data")
    public ApiResponse<java.util.Map<String,Object>> transcribe(@RequestParam("audio") org.springframework.web.multipart.MultipartFile audio) {return ApiResponse.ok(service.transcribe(audio));}
    @PostMapping public ApiResponse<OrderConversationService.View> create() {return ApiResponse.ok(service.create());}
    @GetMapping("/{id}") public ApiResponse<OrderConversationService.View> read(@PathVariable String id) {return ApiResponse.ok(service.read(id));}
    @PostMapping("/{id}/description-review") public ApiResponse<OrderConversationService.View> descriptionReview(@PathVariable String id,@Valid @RequestBody OrderConversationService.DescriptionReview input) {return ApiResponse.ok(service.reviewDescription(id,input));}
    @DeleteMapping("/{id}") public ApiResponse<Void> delete(@PathVariable String id) {service.delete(id);return ApiResponse.ok("Conversation deleted",null);}
    @PostMapping("/{id}/messages") public ApiResponse<OrderConversationService.View> message(@PathVariable String id,@Valid @RequestBody OrderConversationService.Message input) {return ApiResponse.ok(service.message(id,input));}
    @PostMapping("/{id}/confirm") public ApiResponse<OrderConversationService.View> confirm(@PathVariable String id,@Valid @RequestBody OrderConversationService.Revision input) {return ApiResponse.ok(service.confirm(id,input.revision()));}
    @PostMapping("/{id}/validate") public ApiResponse<OrderConversationService.View> validate(@PathVariable String id,@Valid @RequestBody OrderConversationService.Validation input) {return ApiResponse.ok(service.validate(id,input));}
}
