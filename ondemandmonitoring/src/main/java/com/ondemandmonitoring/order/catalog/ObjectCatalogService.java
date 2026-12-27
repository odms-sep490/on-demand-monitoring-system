package com.ondemandmonitoring.order.catalog;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.catalog.ObjectCatalog.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class ObjectCatalogService {
  private static final Set<String> SYSTEM = Set.of("WHOLE_AREA", "OTHER");
  private final ObjectCatalogRepository repository;
  private final AuthenticatedUserResolver actor;

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public ObjectCatalog catalog() {
    return repository.load();
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Selection selection() {
    var all = repository.load();
    var fields = all.fields().stream().filter(Field::active).toList();
    var codes = fields.stream().map(Field::code).collect(Collectors.toSet());
    var types =
        all.types().stream()
            .filter(ObjectType::active)
            .map(
                t ->
                    new ObjectType(
                        t.code(),
                        t.nameVi(),
                        t.nameEn(),
                        t.descriptionVi(),
                        t.descriptionEn(),
                        t.icon(),
                        t.color(),
                        t.displayOrder(),
                        true,
                        t.allowManual(),
                        t.minAreaM2(),
                        t.warnAreaM2(),
                        t.fields().stream().filter(b -> codes.contains(b.fieldCode())).toList()))
            .toList();
    return new Selection(all.version(), types, fields, all.settings());
  }

  private static void require(boolean valid, String message) {
    if (!valid) throw new ApiException(ErrorCode.INVALID_REQUEST, message);
  }

  private static void checkIdentity(String existingCode, String code, boolean exists) {
    if (existingCode == null) {
      require(!exists, "Mã đã được sử dụng.");
    } else {
      require(existingCode.equals(code), "Không được đổi mã đã lưu.");
      if (!exists) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
    }
  }

  // One compare-and-swap serializes all writes, including dependent bindings and audit snapshots.
  private ObjectCatalog change(long version, String operation, Consumer<ObjectCatalog> mutation) {
    String userId = actor.getCurrentUserId();
    if (!repository.advance(version)) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    mutation.accept(repository.load());
    var updated = repository.load();
    repository.log(updated, userId, operation);
    return updated;
  }

  public ObjectCatalog saveType(long version, String existingCode, ObjectType type) {
    return change(
        version,
        "TYPE " + type.code(),
        current -> {
          var previous =
              current.types().stream().filter(t -> t.code().equals(type.code())).findFirst();
          checkIdentity(existingCode, type.code(), previous.isPresent());
          if (SYSTEM.contains(type.code())) {
            require(previous.orElseThrow().equals(type), "Không được thay đổi loại hệ thống.");
          } else {
            require(type.minAreaM2().signum() > 0, "Diện tích gợi ý phải lớn hơn 0.");
          }
          require(
              type.fields().size() <= current.settings().fieldsPerType(),
              "Quá số trường cho phép.");
          var used = new HashSet<String>();
          for (var field : type.fields()) {
            require(used.add(field.fieldCode()), "Trường bị trùng.");
            boolean assigned =
                previous.stream()
                    .flatMap(t -> t.fields().stream())
                    .anyMatch(b -> b.fieldCode().equals(field.fieldCode()));
            require(
                current.fields().stream()
                    .anyMatch(f -> f.code().equals(field.fieldCode()) && (assigned || f.active())),
                "Trường không tồn tại hoặc đã ngừng sử dụng.");
          }
          repository.saveType(type);
        });
  }

  public ObjectCatalog saveField(long version, String existingCode, Field field) {
    return change(
        version,
        "FIELD " + field.code(),
        current -> {
          var previous =
              current.fields().stream().filter(f -> f.code().equals(field.code())).findFirst();
          checkIdentity(existingCode, field.code(), previous.isPresent());
          previous.ifPresent(
              old ->
                  require(
                      old.kind() == field.kind() && old.unit().equals(field.unit()),
                      "Hãy tạo trường mới khi đổi kiểu hoặc đơn vị."));
          boolean choices = field.kind() == Kind.SINGLE || field.kind() == Kind.MULTIPLE;
          require(
              choices == !field.options().isEmpty(),
              "Danh sách lựa chọn không phù hợp với kiểu dữ liệu.");
          require(
              field.options().stream().map(Option::code).distinct().count()
                  == field.options().size(),
              "Mã lựa chọn bị trùng.");
          boolean numeric = field.kind() == Kind.INTEGER || field.kind() == Kind.DECIMAL;
          require(
              numeric
                  || (field.unit().isEmpty() && field.minimum() == null && field.maximum() == null),
              "Chỉ cấu hình giới hạn số và đơn vị cho trường số.");
          if (field.kind() == Kind.INTEGER) {
            for (var bound : Arrays.asList(field.minimum(), field.maximum()))
              require(
                  bound == null || bound.stripTrailingZeros().scale() <= 0,
                  "Giới hạn phải là số nguyên.");
          }
          require(
              field.minimum() == null
                  || field.maximum() == null
                  || field.minimum().compareTo(field.maximum()) <= 0,
              "Giá trị tối thiểu vượt giá trị tối đa.");
          repository.saveField(field);
        });
  }

  public ObjectCatalog saveRules(long version, Rules rules) {
    return change(
        version,
        "RULES",
        current -> {
          var codes = current.types().stream().map(ObjectType::code).collect(Collectors.toSet());
          var seen = EnumSet.noneOf(Rule.class);
          for (var mapping : rules.mappings()) {
            require(
                seen.add(mapping.ruleCode())
                    && codes.contains(mapping.typeCode())
                    && !SYSTEM.contains(mapping.typeCode()),
                "Ánh xạ OSM trùng hoặc không hợp lệ.");
          }
          var pairs = new HashSet<String>();
          for (var row : rules.relations()) {
            require(
                pairs.add(row.parentCode() + ":" + row.childCode())
                    && codes.contains(row.parentCode())
                    && codes.contains(row.childCode())
                    && !"WHOLE_AREA".equals(row.parentCode())
                    && !"WHOLE_AREA".equals(row.childCode()),
                "Cặp cha – con trùng hoặc không hợp lệ.");
          }
          repository.saveRules(rules);
        });
  }

  public ObjectCatalog saveLimits(long version, Limits limits) {
    var normalized = limits.withAutoWarnAt();
    return change(
        version,
        "SETTINGS",
        current -> {
          require(
              normalized.partial() < normalized.almost()
                  && normalized.notice() < normalized.confirm()
                  && normalized.confirm() < normalized.duplicate(),
              "Các ngưỡng cùng nhóm phải tăng dần.");
          require(
              normalized.warnAt() <= normalized.objectLimit()
                  && normalized.photosPerObject() <= normalized.photosPerOrder()
                  && normalized.photoMb() <= normalized.totalMb(),
              "Giới hạn thành phần vượt giới hạn tổng.");
          Integer perOrder = repository.servicePerOrderLimit();
          require(
              perOrder == null || normalized.objectLimit() <= perOrder,
              "Giới hạn đối tượng mỗi đơn không được vượt quá giới hạn lượt dịch vụ mỗi đơn ("
                  + perOrder
                  + ").");
          require(
              current.types().stream().allMatch(t -> t.fields().size() <= normalized.fieldsPerType()),
              "Một số loại đã gán nhiều trường hơn giới hạn mới.");
          repository.saveLimits(normalized);
        });
  }

  public ObjectCatalog delete(long version, String code, boolean type) {
    return change(
        version,
        (type ? "DELETE TYPE " : "DELETE FIELD ") + code,
        current -> {
          if (type) {
            require(
                current.types().stream().anyMatch(t -> t.code().equals(code)),
                "Không tìm thấy loại.");
            require(!SYSTEM.contains(code), "Không được xóa loại hệ thống.");
            require(
                current.mappings().stream().noneMatch(m -> m.typeCode().equals(code))
                    && current.relations().stream()
                        .noneMatch(r -> r.parentCode().equals(code) || r.childCode().equals(code)),
                "Hãy gỡ ánh xạ và quan hệ trước khi xóa.");
            repository.deleteType(code);
          } else {
            require(
                current.fields().stream().anyMatch(f -> f.code().equals(code)),
                "Không tìm thấy trường.");
            require(
                current.types().stream()
                    .flatMap(t -> t.fields().stream())
                    .noneMatch(b -> b.fieldCode().equals(code)),
                "Trường đang được sử dụng. Hãy ngừng áp dụng hoặc gỡ khỏi các loại.");
            repository.deleteField(code);
          }
        });
  }
}
