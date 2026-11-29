package com.ondemandmonitoring.mission.inspection;

import static org.assertj.core.api.Assertions.*;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.media.domain.MediaAsset;
import com.ondemandmonitoring.media.enums.MediaStatus;
import com.ondemandmonitoring.mission.domain.*;
import com.ondemandmonitoring.mission.inspection.domain.*;
import com.ondemandmonitoring.mission.inspection.service.impl.InspectionReplacementPolicy;
import com.ondemandmonitoring.mission.service.impl.ChecklistEvidencePolicy;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class InspectionReplacementPolicyTest {
  final ChecklistEvidencePolicy eligibility = new ChecklistEvidencePolicy();
  final MissionChecklistExecution execution = new MissionChecklistExecution();
  final InspectionCorrectionItem item = new InspectionCorrectionItem();
  InspectionReplacementPolicyTest() {
    execution.setId("exec"); item.setExecution(execution);
    item.setRejectionSnapshot(new InspectionRejectionSnapshot("Blurred", List.of(
        new InspectionRejectionSnapshot.File("bad-1", "IMAGE", "old-1"),
        new InspectionRejectionSnapshot.File("bad-2", "IMAGE", "old-2"),
        new InspectionRejectionSnapshot.File("bad-video", "VIDEO", "old-video"))));
  }
  MissionChecklistEvidence file(String id, String type, String checksum) {
    var asset = new MediaAsset(); asset.setId(id); asset.setType(type); asset.setChecksumSha256(checksum);
    asset.setSourceType("DRONE_CAMERA"); asset.setMediaStatus(MediaStatus.AVAILABLE); asset.setValidatedAt(Instant.now());
    var link = new MissionChecklistEvidence(); link.setMediaAsset(asset); link.setMissionChecklistExecution(execution); return link;
  }
  @Test void requiresExactImageAndVideoReplacementCountsIndependently() {
    var a=file("a","IMAGE","a"); var b=file("b","IMAGE","b"); var v=file("v","VIDEO","v");
    assertThat(InspectionReplacementPolicy.progress(item,List.of(a,v),Set.of("a","v"),eligibility).ready()).isFalse();
    var result=InspectionReplacementPolicy.progress(item,List.of(a,b,v),Set.of("a","b","v"),eligibility);
    assertThat(result.requiredImages()).isEqualTo(2); assertThat(result.requiredVideos()).isEqualTo(1);
    assertThat(result.ready()).isTrue();
  }
  @Test void duplicatesAndReuploadedRejectedContentDoNotCount() {
    var result=InspectionReplacementPolicy.progress(item,List.of(file("a","IMAGE","same"),file("b","IMAGE","same"),
        file("old-copy","VIDEO","OLD-VIDEO")),Set.of("a","b","old-copy"),eligibility);
    assertThat(result.attachedImages()).isEqualTo(1); assertThat(result.attachedVideos()).isZero(); assertThat(result.ready()).isFalse();
  }
  @Test void rejectsRetainedBadLinksEvenIfNewCountsAreSufficient() {
    var links=List.of(file("a","IMAGE","a"),file("b","IMAGE","b"),file("v","VIDEO","v"),file("bad-1","IMAGE","old-1"));
    var result=InspectionReplacementPolicy.progress(item,links,Set.of("a","b","v"),eligibility);
    assertThat(result.rejectedFilesDetached()).isFalse(); assertThat(result.ready()).isFalse();
  }
  @Test void ignoresOtherChecklistUnvalidatedDetachedAndUnrelatedUploads() {
    var wrong=file("a","IMAGE","a"); var other=new MissionChecklistExecution();other.setId("other");wrong.setMissionChecklistExecution(other);
    var pending=file("b","IMAGE","b");pending.getMediaAsset().setValidatedAt(null);
    var detached=file("v","VIDEO","v");detached.setDetachedAt(Instant.now());
    var result=InspectionReplacementPolicy.progress(item,List.of(wrong,pending,detached,file("old","IMAGE","old")),Set.of("a","b","v"),eligibility);
    assertThat(result.attachedImages()).isZero();assertThat(result.attachedVideos()).isZero();assertThat(result.ready()).isFalse();
  }
  @Test void capturesTypesAndChecksumsAndRejectsMissingOrForeignSelections() {
    var a=file("a","IMAGE","a");
    var snapshot=InspectionReplacementPolicy.snapshot("exec"," Blurred ",List.of("a"),List.of(a),true);
    a.getMediaAsset().setType("VIDEO");
    assertThat(snapshot.files().getFirst().mediaType()).isEqualTo("IMAGE");
    assertThat(snapshot.reason()).isEqualTo("Blurred"); assertThat(snapshot.files().getFirst().checksumSha256()).isEqualTo("a");
    assertThatThrownBy(()->InspectionReplacementPolicy.snapshot("exec","Blurred",List.of(),List.of(a),true)).isInstanceOf(ApiException.class);
    assertThatThrownBy(()->InspectionReplacementPolicy.snapshot("exec","Blurred",List.of("foreign"),List.of(a),true)).isInstanceOf(ApiException.class);
  }
}
