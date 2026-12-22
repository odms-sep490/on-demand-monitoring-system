package com.ondemandmonitoring.order.files;

import com.ondemandmonitoring.common.exception.ApiException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ondemandmonitoring.order.files.OrderFileContent.*;

class OrderFilesTest {
    @Test void validateMediaAndDigest() throws Exception {
        var out=new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(3,3,BufferedImage.TYPE_INT_RGB),"png",out);
        byte[] data=out.toByteArray();
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        verify(new OrderFiles.Metadata("ảnh.PNG","image/png",data.length,hash),data);
        assertThrows(ApiException.class,()->verify(new OrderFiles.Metadata("a.jpg","image/jpeg",data.length,hash),data));
        assertThrows(ApiException.class,()->verify(new OrderFiles.Metadata("a.pdf","application/pdf",data.length,hash),data));
        assertThrows(ApiException.class,()->verify(new OrderFiles.Metadata("a.docx",DOCX,data.length,hash),data));
        assertThrows(ApiException.class,()->verify(new OrderFiles.Metadata("a.png","image/png",data.length,"0".repeat(64)),data));
    }

    @Test void quotaAndName() {
        String hash="a".repeat(64);
        check(new OrderFiles.Metadata("case.docx",DOCX,20*MIB,hash));
        check(new OrderFiles.Metadata("case.jpeg","image/jpeg",10*MIB,hash));
        assertThrows(ApiException.class,()->check(new OrderFiles.Metadata("../a.pdf","application/pdf",10,hash)));
        assertThrows(ApiException.class,()->check(new OrderFiles.Metadata("a.pdf","application/pdf",20*MIB+1,hash)));
        assertThrows(ApiException.class,()->check(new OrderFiles.Metadata("a.png","image/png",10*MIB+1,hash)));
        assertThrows(ApiException.class,()->check(new OrderFiles.Metadata("a.html","image/png",1,hash)));
    }
}
