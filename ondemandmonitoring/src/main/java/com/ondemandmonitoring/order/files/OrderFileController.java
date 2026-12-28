package com.ondemandmonitoring.order.files;

import com.ondemandmonitoring.common.exception.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import static com.ondemandmonitoring.order.files.OrderFiles.*;

@RestController
@org.springframework.security.access.prepost.PreAuthorize("hasAnyRole('CUSTOMER','MANAGER')")
@RequestMapping("/api/order-files/{round}/items/{item}")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.files-enabled"},havingValue="true")
public class OrderFileController {
    private final OrderFiles files;
    public OrderFileController(OrderFiles files) { this.files=files; }

    @GetMapping
    public List<Receipt> list(@PathVariable UUID round,@PathVariable UUID item) {
        return files.list(new Slot(round,item));
    }

    @PostMapping
    public Receipt start(@PathVariable UUID round,@PathVariable UUID item,@RequestBody Metadata metadata) {
        return files.start(new Slot(round,item),metadata);
    }

    @PostMapping("/{id}/parts/{index}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void part(@PathVariable UUID round,@PathVariable UUID item,@PathVariable UUID id,
                     @PathVariable int index,@RequestParam("file") MultipartFile file) throws IOException {
        if (file.getSize()>OrderFileContent.PART) throw new ApiException(ErrorCode.INVALID_REQUEST);
        files.part(new Slot(round,item),id,index,file.getBytes());
    }

    @PostMapping("/{id}/complete")
    public Receipt complete(@PathVariable UUID round,@PathVariable UUID item,@PathVariable UUID id) {
        return files.complete(new Slot(round,item),id);
    }

    @GetMapping("/{id}")
    public ResponseEntity<byte[]> download(@PathVariable UUID round,@PathVariable UUID item,@PathVariable UUID id)
            throws IOException {
        var file=files.download(new Slot(round,item),id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
                        .filename(file.metadata().filename(),StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(file.metadata().mime())).body(file.bytes());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID round,@PathVariable UUID item,@PathVariable UUID id) {
        files.remove(new Slot(round,item),id);
    }
}
