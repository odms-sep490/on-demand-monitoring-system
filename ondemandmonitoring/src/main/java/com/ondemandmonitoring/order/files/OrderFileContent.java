package com.ondemandmonitoring.order.files;

import com.ondemandmonitoring.common.exception.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.xml.XMLConstants;
import javax.xml.stream.*;
import org.apache.pdfbox.Loader;

final class OrderFileContent {
    static final int MIB = 1024 * 1024;
    static final int PART = MIB / 2;
    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String DOCX_MAIN =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml";
    private static final int DOCX_MAX_EXPANDED = 40 * MIB;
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
                case DOCX -> docx(bytes);
                case "application/pdf" -> pdf(bytes);
                default -> image(m.mime(),bytes);
            }
        } catch (Exception e) {
            throw invalid();
        }
    }

    private static void pdf(byte[] bytes) throws IOException {
        if (bytes.length < 5 || !Arrays.equals(bytes, 0, 5, new byte[] {37, 80, 68, 70, 45}, 0, 5)) throw invalid();
        try (var pdf = Loader.loadPDF(bytes)) {
            if (pdf.isEncrypted() || pdf.getNumberOfPages() < 1 || pdf.getNumberOfPages() > 500) throw invalid();
        }
    }

    private static void docx(byte[] bytes) throws IOException, XMLStreamException {
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        var seen = new HashSet<String>();
        boolean types = false, document = false, root = false;
        int remaining = DOCX_MAX_EXPANDED;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                String path = entry.getName();
                String lower = path.toLowerCase(Locale.ROOT);
                if (!seen.add(lower) || seen.size() > 2048 || path.startsWith("/") || path.contains("../")
                        || path.contains("\\") || lower.contains("vbaproject") || lower.contains("activex/")
                        || lower.contains("embeddings/")) throw invalid();
                byte[] part = zip.readNBytes(remaining + 1);
                remaining -= part.length;
                if (remaining < 0) throw invalid();
                if (!lower.endsWith(".rels") && !lower.endsWith(".xml")) continue;
                var xml = factory.createXMLStreamReader(new ByteArrayInputStream(part));
                try {
                    int depth = 0;
                    boolean word = false;
                    while (xml.hasNext()) {
                        int event = xml.next();
                        if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE) throw invalid();
                        if (event == XMLStreamConstants.END_ELEMENT) depth--;
                        if (event != XMLStreamConstants.START_ELEMENT) continue;
                        if (++depth > 256) throw invalid();
                        String tag = xml.getLocalName();
                        if ("[Content_Types].xml".equals(path)) {
                            String type = xml.getAttributeValue(null, "ContentType");
                            if (type != null && (type.toLowerCase(Locale.ROOT).contains("macroenabled")
                                    || type.toLowerCase(Locale.ROOT).contains("vba"))) throw invalid();
                            if ("Override".equals(tag) && DOCX_MAIN.equals(type)
                                    && "/word/document.xml".equals(xml.getAttributeValue(null, "PartName"))) types = true;
                        }
                        if ("Relationship".equals(tag)) {
                            String rel = Objects.toString(xml.getAttributeValue(null, "Type"), "");
                            String target = xml.getAttributeValue(null, "Target");
                            if (rel.toLowerCase(Locale.ROOT).contains("vba")
                                    || ("External".equalsIgnoreCase(xml.getAttributeValue(null, "TargetMode"))
                                            && !rel.endsWith("/hyperlink"))) throw invalid();
                            if ("_rels/.rels".equals(path) && rel.endsWith("/officeDocument")
                                    && ("word/document.xml".equals(target) || "/word/document.xml".equals(target))) root = true;
                        }
                        if ("word/document.xml".equals(path)) {
                            if (depth == 1) word = "document".equals(tag) && wordNamespace(xml.getNamespaceURI());
                            if (word && depth == 2 && "body".equals(tag) && wordNamespace(xml.getNamespaceURI())) document = true;
                        }
                    }
                } finally {
                    xml.close();
                }
            }
        }
        if (!types || !document || !root) throw invalid();
    }

    private static boolean wordNamespace(String uri) {
        return "http://schemas.openxmlformats.org/wordprocessingml/2006/main".equals(uri)
                || "http://purl.oclc.org/ooxml/wordprocessingml/main".equals(uri);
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
