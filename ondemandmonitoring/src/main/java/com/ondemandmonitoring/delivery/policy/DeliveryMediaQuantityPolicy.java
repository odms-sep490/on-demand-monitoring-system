package com.ondemandmonitoring.delivery.policy;

import com.ondemandmonitoring.media.domain.MediaAsset;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.enums.ChecklistReviewStatus;
import com.ondemandmonitoring.delivery.domain.ResultReviewRoundEvidence;
import java.util.*;

/** Evidence may be shared; each delivered file can fulfil only one paid quantity slot. */
public final class DeliveryMediaQuantityPolicy {
    private DeliveryMediaQuantityPolicy() {}
    public record File(String key, String type) {}
    public record Requirement(String checklistId, int images, int videos, int total) {}
    public record Context(List<Requirement> requirements, Map<String, List<File>> fixedSelections,
                          int minimumImages, int minimumVideos) {}
    public record Shortfall(String checklistId, int missingImages, int missingVideos, int missingFiles) {}
    public record Summary(int requiredImages, int requiredVideos, int requiredFiles, int distinctImages,
                          int distinctVideos, int missingImages, int missingVideos, int missingFiles,
                          List<Shortfall> checklists, boolean ready) {}
    private record Slot(String checklistId, String type) {}

    public static String contentKey(MediaAsset asset) {
        String hash = asset.getChecksumSha256();
        return hash == null || hash.isBlank() ? "id:" + asset.getId() : "sha:" + hash.trim().toLowerCase(Locale.ROOT);
    }
    public static File file(MediaAsset asset) { return new File(contentKey(asset), asset.getType()); }
    public static boolean executable(OrderChecklistItem item) {
        return item.getReviewStatus() != ChecklistReviewStatus.DUPLICATE && item.getReviewStatus() != ChecklistReviewStatus.REJECTED;
    }
    public static Requirement requirement(OrderChecklistItem item) {
        int images = Math.max(0, item.getMinimumImageCount()), videos = Math.max(0, item.getMinimumVideoCount());
        int total = images + videos;
        if (item.getEvidencePolicyVersion() != 3 && total == 0) {
            total = Math.max(0, item.getMinimumEvidenceCount());
            var type = item.getEvidencePolicyVersion() == 1 ? com.ondemandmonitoring.order.enums.RequiredEvidenceType.IMAGE_OR_VIDEO : item.getRequiredEvidenceType();
            if (type == com.ondemandmonitoring.order.enums.RequiredEvidenceType.IMAGE) images = total;
            if (type == com.ondemandmonitoring.order.enums.RequiredEvidenceType.VIDEO) videos = total;
            if (type == com.ondemandmonitoring.order.enums.RequiredEvidenceType.IMAGE_AND_VIDEO) { images = 1; videos = 1; total = Math.max(2, total); }
        }
        return new Requirement(item.getId(), images, videos, total);
    }
    public static Context context(Order order, List<OrderChecklistItem> all, List<OrderChecklistItem> scope,
                                  List<ResultReviewRoundEvidence> published) {
        Set<String> editable = new HashSet<>(); scope.forEach(i -> editable.add(i.getId()));
        Map<String, List<File>> fixed = new LinkedHashMap<>();
        for (var row : published) {
            String id = row.getRoundItem().getOrderChecklistItem().getId();
            if (!editable.contains(id)) fixed.computeIfAbsent(id, ignored -> new ArrayList<>()).add(file(row.getMediaAsset()));
        }
        List<OrderChecklistItem> active = all.stream().filter(DeliveryMediaQuantityPolicy::executable).toList();
        var requirements = active.stream().filter(i -> editable.contains(i.getId()) || fixed.containsKey(i.getId()))
                .map(DeliveryMediaQuantityPolicy::requirement).toList();
        Set<String> included = new HashSet<>(); requirements.forEach(r -> included.add(r.checklistId()));
        fixed.keySet().retainAll(included);
        int images = 0, videos = 0;
        if (!active.isEmpty() && active.stream().allMatch(i -> included.contains(i.getId()))) {
            for (var deliverable : order.getDeliverables()) {
                var value = deliverable.getRequirement();
                if (value != null) { images += quantity(value.get("imageQuantity")); videos += quantity(value.get("videoQuantity")); }
            }
        }
        return new Context(requirements, fixed, images, videos);
    }
    private static int quantity(Object value) {
        if (value instanceof Number number) return Math.max(0, number.intValue());
        try { return Math.max(0, Integer.parseInt(Objects.toString(value, "0"))); }
        catch (NumberFormatException ignored) { return 0; }
    }
    public static Summary evaluate(Context context, Map<String, List<File>> selection) {
        Map<String, List<File>> bundles = new LinkedHashMap<>(context.fixedSelections()); bundles.putAll(selection);
        List<Slot> slots = new ArrayList<>();
        int minImages = 0, minVideos = 0, minFiles = 0;
        Map<String, File> unique = new LinkedHashMap<>();
        Set<String> allowed = new HashSet<>(); context.requirements().forEach(r -> allowed.add(r.checklistId()));
        bundles.forEach((id, files) -> { if (allowed.contains(id)) for (var f : files)
            if ("IMAGE".equals(f.type()) || "VIDEO".equals(f.type())) unique.putIfAbsent(f.key(), f); });
        for (var r : context.requirements()) {
            minImages += r.images(); minVideos += r.videos(); minFiles += r.total();
            for (int i=0; i<r.images(); i++) slots.add(new Slot(r.checklistId(), "IMAGE"));
            for (int i=0; i<r.videos(); i++) slots.add(new Slot(r.checklistId(), "VIDEO"));
            for (int i=r.images()+r.videos(); i<r.total(); i++) slots.add(new Slot(r.checklistId(), null));
        }
        minImages = Math.max(minImages, context.minimumImages()); minVideos = Math.max(minVideos, context.minimumVideos());
        minFiles = Math.max(minFiles, minImages + minVideos);
        Map<String, Integer> assigned = new HashMap<>();
        for (int i=0; i<slots.size(); i++) assign(i, slots, bundles, assigned, new HashSet<>());
        Set<Integer> matched = new HashSet<>(assigned.values());
        List<Shortfall> shortfalls = new ArrayList<>();
        int missingImageSlots=0, missingVideoSlots=0;
        for (var r : context.requirements()) {
            int images=0, videos=0, total=0;
            for (int i=0; i<slots.size(); i++) if (!matched.contains(i) && slots.get(i).checklistId().equals(r.checklistId())) {
                total++; if ("IMAGE".equals(slots.get(i).type())) images++; if ("VIDEO".equals(slots.get(i).type())) videos++;
            }
            missingImageSlots += images; missingVideoSlots += videos;
            if (total>0) shortfalls.add(new Shortfall(r.checklistId(), images, videos, total));
        }
        int images=(int)unique.values().stream().filter(f -> "IMAGE".equals(f.type())).count();
        int videos=(int)unique.values().stream().filter(f -> "VIDEO".equals(f.type())).count();
        int missingImages=Math.max(missingImageSlots, Math.max(0,minImages-images));
        int missingVideos=Math.max(missingVideoSlots, Math.max(0,minVideos-videos));
        int missingFiles=Math.max(Math.max(0,minFiles-unique.size()), Math.max(slots.size()-matched.size(),missingImages+missingVideos));
        return new Summary(minImages,minVideos,minFiles,images,videos,missingImages,missingVideos,missingFiles,
                List.copyOf(shortfalls),missingFiles==0);
    }
    /** Maximum matching also supplies a concrete, non-overlapping allocation for staff review. */
    public static Map<String, List<File>> allocate(Context context, Map<String, List<File>> bundles) {
        List<Slot> slots = new ArrayList<>();
        for (var r : context.requirements()) {
            for (int i=0;i<r.images();i++) slots.add(new Slot(r.checklistId(), "IMAGE"));
            for (int i=0;i<r.videos();i++) slots.add(new Slot(r.checklistId(), "VIDEO"));
            for (int i=r.images()+r.videos();i<r.total();i++) slots.add(new Slot(r.checklistId(), null));
        }
        Map<String,Integer> assigned = new LinkedHashMap<>();
        for (int i=0;i<slots.size();i++) assign(i,slots,bundles,assigned,new HashSet<>());
        Map<String,List<File>> result = new LinkedHashMap<>();
        for (var r : context.requirements()) result.put(r.checklistId(),new ArrayList<>());
        assigned.forEach((key,index) -> {
            var slot=slots.get(index);
            result.get(slot.checklistId()).add(bundles.get(slot.checklistId()).stream().filter(f -> f.key().equals(key)).findFirst().orElseThrow());
        });
        return result;
    }
    public static boolean repeatedSelections(Map<String, List<File>> bundles) {
        Set<String> seen=new HashSet<>();
        for (var files:bundles.values()) for (var file:files) if (!seen.add(file.key())) return true;
        return false;
    }
    private static boolean assign(int index, List<Slot> slots, Map<String,List<File>> bundles,
                                  Map<String,Integer> assigned, Set<String> visited) {
        var slot=slots.get(index);
        for (var f : bundles.getOrDefault(slot.checklistId(), List.of())) {
            if ((!"IMAGE".equals(f.type()) && !"VIDEO".equals(f.type())) || slot.type()!=null && !slot.type().equals(f.type()) || !visited.add(f.key())) continue;
            Integer previous=assigned.get(f.key());
            if (previous==null || assign(previous,slots,bundles,assigned,visited)) { assigned.put(f.key(),index); return true; }
        }
        return false;
    }
}
