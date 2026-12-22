package com.ondemandmonitoring.order.files;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.contract.template.ContractDocxValidator;
import com.ondemandmonitoring.contract.validation.ContractPdfValidator;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

final class OrderFileContent {
    static final int MIB = 1024 * 1024;
    static final int PART = MIB / 2;
    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final Map<String,String> TYPES = Map.of("jpg","image/jpeg","jpeg","image/jpeg",
            "png","image/png","pdf","application/pdf","docx",DOCX);

    static void check(OrderFiles.Metadata m) {
        String name = m.filename();
        if (name == null || name.length()>180 || name.lastIndexOf('.')<1 || !name.equals(name.strip())
                || name.matches(".*[/\\\\\"<>:|?*].*") || name.chars().anyMatch(Character::isISOControl)
                || m.mime()==null || !m.mime().equals(TYPES.get(name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT)))
                || m.size()<1 || m.size()>MIB*(m.mime().startsWith("image/")?10:20)
                || m.sha256()==null || !m.sha256().matches("[0-9a-f]{64}")) throw invalid();
    }

    static void verify(OrderFiles.Metadata m, byte[] bytes) {
        check(m);
        try {
            if (bytes.length!=m.size() || !HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(bytes)).equals(m.sha256())) throw invalid();
            switch (m.mime()) {
                case DOCX -> ContractDocxValidator.inspect(bytes);
                case "application/pdf" -> {
                    if (bytes.length<5 || !Arrays.equals(bytes,0,5,new byte[]{37,80,68,70,45},0,5)) throw invalid();
                    ContractPdfValidator.inspect(bytes);
                }
                default -> image(m.mime(),bytes);
            }
        } catch (Exception e) {
            throw invalid();
        }
    }

    private static void image(String mime, byte[] bytes) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var reader = ImageIO.getImageReadersByMIMEType(mime).next();
            try {
                reader.setInput(input,true,true);
                if ((long)reader.getWidth(0)*reader.getHeight(0)>24_000_000L) throw invalid();
                reader.addIIOReadWarningListener((r, warning)->{ throw invalid(); });
                reader.read(0).flush();
            } finally {
                reader.dispose();
            }
        }
    }

    private static ApiException invalid() { return new ApiException(ErrorCode.INVALID_REQUEST); }
}
