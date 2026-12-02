package com.ondemandmonitoring.delivery.service;

import com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy;
import com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy.*;
import com.ondemandmonitoring.media.domain.MediaAsset;
import com.ondemandmonitoring.order.domain.*;
import com.ondemandmonitoring.order.enums.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class DeliveryMediaQuantityPolicyTest {
    File image(String id) { return new File(id,"IMAGE"); }
    Context context() { return new Context(List.of(new Requirement("photos",4,0,4),new Requirement("video",0,1,1),new Requirement("detail",1,0,1)),Map.of(),0,0); }
    Map<String,List<File>> shared() { return new LinkedHashMap<>(Map.of("photos",List.of(image("1"),image("2"),image("3"),image("4")),"video",List.of(new File("v","VIDEO")),"detail",List.of(image("1")))); }
    @Test void sharedEvidenceCannotCoverFivePaidImagesWithOnlyFourDistinctFiles() {
        var result=DeliveryMediaQuantityPolicy.evaluate(context(),shared());
        assertThat(result.ready()).isFalse(); assertThat(result.requiredImages()).isEqualTo(5);
        assertThat(result.distinctImages()).isEqualTo(4); assertThat(result.missingImages()).isEqualTo(1); assertThat(result.missingVideos()).isZero();
    }
    @Test void aNewDistinctImageCompletesDeliveryWithoutRemovingSharedEvidence() {
        var selection=shared();selection.put("detail",List.of(image("1"),image("5")));
        assertThat(DeliveryMediaQuantityPolicy.evaluate(context(),selection).ready()).isTrue();
    }
    @Test void surplusInAnUnrelatedChecklistDoesNotCoverAnOverlappingSubset() {
        var c=new Context(List.of(new Requirement("a",1,0,1),new Requirement("b",1,0,1),new Requirement("c",1,0,1)),Map.of(),0,0);
        var selection=Map.of("a",List.of(image("1")),"b",List.of(image("1")),"c",List.of(image("2"),image("3")));
        var result=DeliveryMediaQuantityPolicy.evaluate(c,selection); assertThat(result.distinctImages()).isEqualTo(3);assertThat(result.ready()).isFalse();
    }
    @Test void matchingReassignsSharedImagesInsteadOfGreedilyBlockingValidSelection() {
        var c=new Context(List.of(new Requirement("a",1,0,1),new Requirement("b",1,0,1)),Map.of(),0,0);
        assertThat(DeliveryMediaQuantityPolicy.evaluate(c,Map.of("a",List.of(image("1"),image("2")),"b",List.of(image("1")))).ready()).isTrue();
    }
    @Test void moreImagesCannotReplaceARequiredVideo() {
        var selection=shared();selection.put("video",List.of(image("6"),image("7")));selection.put("detail",List.of(image("5")));
        assertThat(DeliveryMediaQuantityPolicy.evaluate(context(),selection).missingVideos()).isEqualTo(1);
    }
    @Test void identicalBytesAcrossDifferentMediaIdsHaveOneCanonicalIdentity() {
        var a=new MediaAsset();a.setId("a");a.setChecksumSha256("ABCD");
        var b=new MediaAsset();b.setId("b");b.setChecksumSha256("abcd");
        assertThat(DeliveryMediaQuantityPolicy.contentKey(a)).isEqualTo(DeliveryMediaQuantityPolicy.contentKey(b));
        b.setChecksumSha256(null); assertThat(DeliveryMediaQuantityPolicy.contentKey(b)).isEqualTo("id:b");
    }
    @Test void orderMinimumAndPreviouslyPublishedMissionBothRemainAuthoritative() {
        var c=new Context(List.of(new Requirement("a",1,0,1),new Requirement("b",1,0,1)),Map.of("a",List.of(image("1"))),3,0);
        assertThat(DeliveryMediaQuantityPolicy.evaluate(c,Map.of("b",List.of(image("1")))).missingImages()).isEqualTo(2);
        assertThat(DeliveryMediaQuantityPolicy.evaluate(c,Map.of("b",List.of(image("2"),image("3")))).ready()).isTrue();
    }
    @Test void partialMissionDoesNotRequireUnpublishedMissionsButFinalScopeRequiresWholeOrder() {
        var order=new Order();var deliverable=new OrderDeliverable();deliverable.setRequirement(Map.of("imageQuantity",3));order.getDeliverables().add(deliverable);
        var a=item("a");var b=item("b");var rejected=item("rejected");rejected.setReviewStatus(ChecklistReviewStatus.REJECTED);
        var partial=DeliveryMediaQuantityPolicy.context(order,List.of(a,b,rejected),List.of(a),List.of());
        assertThat(partial.minimumImages()).isZero();assertThat(partial.requirements()).hasSize(1);
        var complete=DeliveryMediaQuantityPolicy.context(order,List.of(a,b,rejected),List.of(a,b),List.of());
        assertThat(complete.minimumImages()).isEqualTo(3);assertThat(complete.requirements()).hasSize(2);
    }
    @Test void flexibleLegacySlotsStillRequireDistinctFilesAndMixedTypes() {
        var item=item("a");item.setMinimumImageCount(0);item.setMinimumEvidenceCount(3);item.setRequiredEvidenceType(RequiredEvidenceType.IMAGE_AND_VIDEO);
        var c=new Context(List.of(DeliveryMediaQuantityPolicy.requirement(item)),Map.of(),0,0);
        assertThat(DeliveryMediaQuantityPolicy.evaluate(c,Map.of("a",List.of(image("1"),image("2"),new File("v","VIDEO")))).ready()).isTrue();
        assertThat(DeliveryMediaQuantityPolicy.evaluate(c,Map.of("a",List.of(image("1"),image("2"),image("3")))).ready()).isFalse();
    }
    OrderChecklistItem item(String id) {var i=new OrderChecklistItem();i.setId(id);i.setMinimumImageCount(1);return i;}
}
