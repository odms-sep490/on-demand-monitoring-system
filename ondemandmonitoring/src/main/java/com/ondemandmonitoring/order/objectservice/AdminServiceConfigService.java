package com.ondemandmonitoring.order.objectservice;

import static com.ondemandmonitoring.order.objectservice.AdminServiceConfig.*;
import static com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class AdminServiceConfigService {
  private final AdminConfigRepository repository;
  private final AuthenticatedUserResolver actor;
  private final PlatformTransactionManager manager;
  private static final ObjectMapper JSON = new ObjectMapper();

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public View get() {
    return repository.load();
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new ApiException(ErrorCode.INVALID_REQUEST, message);
  }

  private static String json(Object value) {
    try {
      return JSON.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String token(View before, List<Change> changes, String user) {
    try {
      var state = List.of(before.catalogVersion(), before.settings().version(), before.sources(),
          before.profiles().stream().map(p -> List.of(p.id(), p.version(),
              p.blockers().stream().sorted().toList())).toList(), changes, user);
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(json(state).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public Result change(Command command, boolean preview) {
    String user = actor.getCurrentUserId();
    var transaction = new TransactionTemplate(manager);
    transaction.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
    try {
      return transaction.execute(status -> {
        if (!repository.lock(command.catalogVersion(), command.expectedVersion()))
          throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        var before = repository.load();
        var changes = apply(command, before);
        require(!changes.isEmpty(), "Không có thay đổi.");
        String token = token(before, changes, user);
        if (!preview && !token.equals(command.previewToken()))
          throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        if (preview) status.setRollbackOnly();
        else repository.log(user, json(changes));
        var next = repository.load();
        for (var profile : next.profiles()) {
          require(!profile.active() || profile.selectable(),
              profile.nameVi() + " chưa đủ điều kiện kích hoạt. " + profile.blockers());
        }
        UUID defaultId = next.settings().defaultServiceId();
        require(defaultId == null || next.profiles().stream()
            .anyMatch(p -> p.id().equals(defaultId) && p.selectable()),
            "Dịch vụ mặc định phải đang hoạt động.");
        return new Result(next, changes, preview ? token : null);
      });
    } catch (ConcurrencyFailureException e) {
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    } catch (DataIntegrityViolationException e) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "Cấu hình trùng hoặc liên kết không hợp lệ.");
    }
  }

  private static <T> void update(List<Change> changes, String key, T old, T next, Consumer<T> save) {
    if (!Objects.equals(old, next)) {
      save.accept(next);
      changes.add(new Change(key, old, next));
    }
  }

  private List<Change> apply(Command command, View before) {
    var changes = new ArrayList<Change>();
    Set<String> seen = new HashSet<>();
    var profiles = before.profiles().stream().collect(Collectors.toMap(Profile::id, p -> p));
    var types = before.types().stream().map(Type::code).collect(Collectors.toSet());
    var cells = before.cells().stream().collect(Collectors.toMap(c -> c.typeCode()+"/"+c.serviceId(), c -> c));
    for (var c : command.cells()) {
      String key = c.typeCode()+"/"+c.serviceId();
      require(types.contains(c.typeCode()) && profiles.containsKey(c.serviceId()) && seen.add(key),
          "Liên kết trùng hoặc không tồn tại.");
      require(c.compatibility() != Compatibility.NOT_SUPPORTED ||
          (!c.reasonVi().isBlank() && !c.reasonEn().isBlank()), "Cần lý do hạn chế bằng cả hai ngôn ngữ.");
      update(changes, key, cells.get(key), c, repository::save);
    }
    var rules = before.rules().stream().collect(Collectors.toMap(r -> new Pair(r.a(),r.b()), r -> r));
    for (var r : command.rules()) {
      require(!r.a().equals(r.b()) && profiles.containsKey(r.a()) && profiles.containsKey(r.b()),
          "Cần hai dịch vụ khác nhau.");
      var pair = new Pair(r.a(),r.b());
      String key = "pair/"+pair.a()+"/"+pair.b();
      require(seen.add(key), "Trùng cặp dịch vụ.");
      update(changes, key, rules.get(pair), new Combination(pair.a(),pair.b(),r.action(),
          r.messageVi(),r.messageEn(),r.active()), repository::save);
    }
    for (var p : command.profiles()) {
      String key = "profile/"+p.id();
      var old = profiles.get(p.id());
      require(old != null && seen.add(key), "Dịch vụ không tồn tại hoặc bị trùng.");
      update(changes, key, new Edit(old.id(),old.catalogServiceId(),old.nameVi(),old.nameEn(),
          old.descriptionVi(),old.descriptionEn(),old.active()), p, repository::save);
    }
    var s = before.settings();
    var previous = new Options(s.defaultServiceId(),s.limits(),s.allowCustom(),s.allowBulk(),
        s.checklistAdvice(),s.outputAdvice(),s.allowPhotos());
    var options = command.settings() == null ? previous : command.settings();
    try {
      options.limits().validateForActivation(before.objectLimit());
    } catch (IllegalArgumentException e) {
      throw new ApiException(ErrorCode.INVALID_REQUEST,
          "Giới hạn lượt dịch vụ phải đủ cho số đối tượng và không vượt 50.");
    }
    update(changes, "settings", previous, options, repository::save);
    return changes;
  }
}
