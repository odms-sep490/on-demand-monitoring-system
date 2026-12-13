package com.ondemandmonitoring.contract.template;

import static org.junit.jupiter.api.Assertions.*;
import com.ondemandmonitoring.common.exception.ApiException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class ContractDocxValidatorTest {
  static MockMultipartFile sample(String extra) throws IOException {
    var output = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(output)) {
      part(zip, "[Content_Types].xml", """
          <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
            <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
            <Override PartName="/word/document.xml"
              ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
          </Types>""");
      part(zip, "_rels/.rels", """
          <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Target="word/document.xml"
              Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"/>
          </Relationships>""");
      part(zip, "word/document.xml", """
          <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            <w:body><w:p><w:r><w:t>Hợp đồng</w:t></w:r></w:p></w:body>
          </w:document>""");
      if (extra != null) part(zip, extra, "invalid");
    }
    return new MockMultipartFile("file","sample.docx",ContractDocxValidator.MIME,output.toByteArray());
  }

  private static void part(ZipOutputStream zip, String path, String content) throws IOException {
    zip.putNextEntry(new ZipEntry(path));
    zip.write(content.getBytes(StandardCharsets.UTF_8));
    zip.closeEntry();
  }

  @Test void acceptsWordAndRejectsUnsafeOrFakeFiles() throws Exception {
    assertEquals(64, ContractDocxValidator.validate(sample(null)).hash().length());
    for (String path : new String[]{"word/vbaProject.bin","../payload","word/embeddings/file.bin","malformed.xml"})
      assertThrows(ApiException.class, () -> ContractDocxValidator.validate(sample(path)));
    for (byte[] bytes : new byte[][]{new byte[0], "%PDF".getBytes(),new byte[10485761]})
      assertThrows(ApiException.class, () -> ContractDocxValidator.validate(
          new MockMultipartFile("file","file.docx",ContractDocxValidator.MIME,bytes)));
    assertThrows(ApiException.class, () -> ContractDocxValidator.validate(
        new MockMultipartFile("file","x.docm",ContractDocxValidator.MIME,sample(null).getBytes())));
  }
}
