package com.ondemandmonitoring.order.workflow;

import java.io.*;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

/** Render the customer-visible confirmation only, never the editable manager draft. */
final class ScopeConfirmationPdf {
    private final PDDocument doc;
    private final PDType0Font regular,bold;
    private PDPageContentStream stream;
    private float y;

    private ScopeConfirmationPdf(PDDocument doc) throws IOException {
        this.doc=doc;
        try(var plain=getClass().getResourceAsStream("/fonts/NotoSans-Regular.ttf");
            var strong=getClass().getResourceAsStream("/fonts/NotoSans-Bold.ttf")){
            regular=PDType0Font.load(doc,plain);
            bold=PDType0Font.load(doc,strong);
        }
    }

    static byte[] render(String order,ScopeOffers.Published offer,Instant confirmed,String statement) throws IOException {
        return render(order,offer,confirmed,statement,false);
    }

    static byte[] render(String order,ScopeOffers.Published offer,Instant confirmed,String statement,boolean signing) throws IOException {
        try(var pdf=new PDDocument();var bytes=new ByteArrayOutputStream()){
            var page=new ScopeConfirmationPdf(pdf);
            try{
                boolean proposal=confirmed==null;
                page.text(proposal?"ĐỀ XUẤT PHẠM VI GIÁM SÁT":"XÁC NHẬN PHẠM VI GIÁM SÁT",true);
                page.text("Đơn "+order+" · Phương án "+offer.number()+" · Checklist "+offer.checklist(),false);
                page.text("Phạm vi gốc "+offer.scope(),false);
                if(signing){
                    page.text("Phiếu ký trực tiếp. Chỉ ký khi đã kiểm tra toàn bộ đề xuất và mã phiên bản.",true);
                }else if(proposal){
                    page.text("Bản tham khảo theo phiên bản. Tài liệu này không xác nhận phạm vi hay giá.",true);
                    page.text("Kiểm tra phiên bản hiện hành và hạn phản hồi trong hệ thống.",false);
                }else{
                    page.text("Xác nhận lúc "+DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy")
                        .withZone(ZoneId.of("Asia/Ho_Chi_Minh")).format(confirmed)+" (GMT+7)",false);
                    page.text(statement,true);
                }
                page.text(proposal?"Nội dung đề xuất so với phạm vi gốc":"Các thay đổi đã thống nhất so với phạm vi gốc",false);
                int index=0;
                for(var line:offer.changes()){
                    if(page.y<155)page.y=0;
                    page.text(++index+". "+line.label(),true);
                    page.text("Ban đầu · "+Objects.toString(line.original(),"—"),false);
                    page.text((proposal?"Đề xuất · ":"Đã xác nhận · ")+line.proposed(),false);
                    page.text("Lý do · "+line.reason(),false);
                }
                for(var answer:offer.explanations()){
                    page.text("Phản hồi vòng trước · "+answer.label(),true);
                    page.text("Khách hàng · "+answer.note(),false);
                    page.text("Quản lý · "+answer.text(),false);
                }
                if(signing && page.y<260)page.y=0;
                page.text("Mã đối chiếu phiên bản",true);
                page.text(offer.fingerprint(),false);
                if(signing){
                    page.text(offer.statement(),true);
                    page.text("Thời điểm ký ........ giờ ........ phút, ngày ....... / ....... / ............",false);
                    page.text("Khách hàng (ký, ghi rõ họ tên)                       Quản lý chứng kiến (ký, ghi rõ họ tên)",false);
                }
            }finally{if(page.stream!=null)page.stream.close();}
            pdf.save(bytes);
            return bytes.toByteArray();
        }
    }

    private void text(String value,boolean heading)throws IOException{
        var font=heading?bold:regular;
        float size=heading?13:10;
        StringBuilder buffer=new StringBuilder();
        float width=0;
        for(int cp:value.codePoints().toArray()){
            if(cp=='\n'){line(buffer.toString(),font,size);buffer.setLength(0);width=0;continue;}
            String glyph=Character.isISOControl(cp)?" ":Character.toString(cp);
            float next;
            try{next=font.getStringWidth(glyph)*size/1000;}
            catch(IllegalArgumentException unsupported){
                glyph="[U+"+Integer.toHexString(cp)+"]";
                next=font.getStringWidth(glyph)*size/1000;
            }
            if(width+next>495){
                int split=buffer.lastIndexOf(" ");
                int end=split<1?buffer.length():split+1;
                line(buffer.substring(0,end),font,size);
                buffer.delete(0,end);
                width=font.getStringWidth(buffer.toString())*size/1000;
            }
            buffer.append(glyph);
            width+=next;
        }
        line(buffer.toString(),font,size);
        y-=5;
    }
    private void line(String line,PDType0Font font,float size)throws IOException{
        if(y<55){
            if(stream!=null)stream.close();
            var page=new PDPage(PDRectangle.A4);
            doc.addPage(page);
            stream=new PDPageContentStream(doc,page);
            stream.setNonStrokingColor(new java.awt.Color(28,67,118));
            stream.beginText();
            stream.setFont(bold,10);
            stream.newLineAtOffset(50,797);
            stream.showText("ODMS    /    "+doc.getNumberOfPages());
            stream.endText();
            y=764;
        }
        stream.beginText();
        stream.setNonStrokingColor(font==bold?new java.awt.Color(28,67,118):new java.awt.Color(35,46,61));
        stream.setFont(font,size);
        stream.newLineAtOffset(50,y);
        stream.showText(line);
        stream.endText();
        y-=size+6;
    }
}
