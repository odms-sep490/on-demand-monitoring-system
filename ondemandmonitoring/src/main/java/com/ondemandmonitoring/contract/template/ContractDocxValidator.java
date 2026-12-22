package com.ondemandmonitoring.contract.template;

import com.ondemandmonitoring.common.exception.*;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.XMLConstants;
import javax.xml.stream.*;
import org.springframework.web.multipart.MultipartFile;

public final class ContractDocxValidator {
  static final String MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
  private static final String MAIN_TYPE =
      "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml";
  private static final int MAX_BYTES = 10 * 1024 * 1024;
  private static final int MAX_EXPANDED = 40 * 1024 * 1024;

  record Document(String name, byte[] bytes, String hash) {}

  static Document validate(MultipartFile file) {
    String name = file == null ? null : file.getOriginalFilename();
    if (name == null || name.length() > 255 || !name.toLowerCase(Locale.ROOT).endsWith(".docx")
        || name.matches(".*[/\\\\].*") || name.chars().anyMatch(Character::isISOControl)
        || file.isEmpty() || file.getSize() > MAX_BYTES) throw invalid();
    try (var input = file.getInputStream()) {
      byte[] bytes = input.readNBytes(MAX_BYTES + 1);
      if (bytes.length > MAX_BYTES) throw invalid();
      inspect(bytes);
      return new Document(name, bytes,
          HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    } catch (IOException | XMLStreamException | NoSuchAlgorithmException | IllegalArgumentException e) {
      throw invalid();
    }
  }

  public static void inspect(byte[] bytes) throws IOException, XMLStreamException {
    var factory = XMLInputFactory.newFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
    var seen = new HashSet<String>();
    boolean types = false, document = false, root = false;
    int remaining = MAX_EXPANDED;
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
              if ("Override".equals(tag) && MAIN_TYPE.equals(type)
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

  private static ApiException invalid() {
    return new ApiException(ErrorCode.INVALID_REQUEST, "Tệp DOCX không hợp lệ hoặc vượt quá 10 MB.");
  }
}
