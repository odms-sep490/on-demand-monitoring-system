package com.ondemandmonitoring.order.policy;

import com.ondemandmonitoring.common.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/order-policies")
@RequiredArgsConstructor
public class OrderPolicyController {
    private final OrderPolicyService policies;

    @GetMapping("/current")
    public ResponseEntity<ApiResponse<OrderPolicyService.Catalog>> current() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(policies.current()));
    }

    @GetMapping("/{version}")
    public ResponseEntity<ApiResponse<OrderPolicyService.Catalog>> version(@PathVariable String version) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(policies.version(version)));
    }

    @GetMapping(value = "/{version}/{locale}/{document}.pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> download(@PathVariable String version, @PathVariable String locale, @PathVariable String document) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(document + "-" + version + "-" + locale + ".pdf").build().toString())
                .cacheControl(CacheControl.noStore()).body(policies.pdf(version, locale, document));
    }
}
