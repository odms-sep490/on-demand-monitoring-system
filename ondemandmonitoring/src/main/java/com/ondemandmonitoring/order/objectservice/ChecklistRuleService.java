package com.ondemandmonitoring.order.objectservice;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

@Service
@RequiredArgsConstructor
public class ChecklistRuleService {
  private final JdbcTemplate db;
  private final AuthenticatedUserResolver actor;
  private static final ObjectMapper JSON = new ObjectMapper();

  public enum State { DRAFT, PUBLISHED, RETIRED }
  public enum Library { SERVICE_ONLY, ADD_ON_ALLOWED, REVIEW_REQUIRED, INTERNAL_ONLY }
  public enum Mode { REQUIRED, RECOMMENDED, OPTIONAL, CONDITIONAL, NOT_APPLICABLE }
  public enum Outcome { REQUIRED, RECOMMENDED, OPTIONAL, NOT_APPLICABLE, CONSULT }
  public enum Op { EQ, GTE, LTE }
  public record Range(int min, int standard, int max) {
    void check(int limit) {
      require(min >= 1 && min <= standard && standard <= max && max <= limit,
          "Cần 1 ≤ tối thiểu ≤ mặc định ≤ tối đa ≤ " + limit);
    }
  }
  public record Condition(@NotBlank @Size(max=48) String field, @NotNull Op op, @NotNull Object value) {
    public Outcome evaluate(JsonNode actual) {
      JsonNode value = JSON.valueToTree(this.value);
      if (actual == null || actual.isNull() || actual.isMissingNode()) return Outcome.CONSULT;
      boolean match;
      if (value.isNumber() && actual.isNumber()) {
        int cmp = actual.decimalValue().compareTo(value.decimalValue());
        match = switch (op) { case GTE -> cmp >= 0; case LTE -> cmp <= 0; case EQ -> cmp == 0; };
      } else {
        if (value.getNodeType() != actual.getNodeType() || op != Op.EQ) return Outcome.CONSULT;
        match = actual.equals(value);
      }
      return match ? Outcome.REQUIRED : Outcome.NOT_APPLICABLE;
    }
  }
  public record Policy(@NotNull Mode mode, @NotNull Range count, Range seconds, @Valid Condition condition,
                       @Size(max=10) List<EvidencePlan.Group> groups, Library library, boolean allowException) {
    public Policy {
      if(library==null) library=Library.SERVICE_ONLY;
    }
    public Policy(Mode mode,Range count,Range seconds,Condition condition,List<EvidencePlan.Group> groups) {
      this(mode,count,seconds,condition,groups,Library.SERVICE_ONLY,false);
    }
    public Policy(Mode mode,Range count,Range seconds,Condition condition) {
      this(mode,count,seconds,condition,null);
    }
    public Outcome evaluate(JsonNode actual) {
      return mode == Mode.CONDITIONAL ? condition.evaluate(actual) : Outcome.valueOf(mode.name());
    }
  }
  public record Key(@NotNull UUID profileId, @NotBlank @Size(max=20) String code,
                    @Positive int revision, @Size(max=48) String typeCode) {}
  public record Command(@Valid @NotNull Key key, @PositiveOrZero long version, @NotNull State state,
                        @Valid Policy policy, String previewToken) {}
  public record Event(long id, int revision, State state, Policy policy, String actorId, String changedAt) {}
  public record Field(String code, String nameVi, String nameEn, String kind,
                      BigDecimal minimum, BigDecimal maximum, List<?> options) {}
  public record View(long version, Event published, Event fallback, List<Event> history, List<Field> fields) {}
  public record Impact(View before, Policy next, List<String> affectedTypes,
                       List<String> warnings, String previewToken) {}
  private record Source(String media, String stage, boolean pilot, boolean active, String title) {}

  private static void require(boolean ok, String message) {
    if (!ok) throw new ApiException(ErrorCode.INVALID_REQUEST, message);
  }

  private static String json(Object value) {
    try { return JSON.writeValueAsString(value); }
    catch (JsonProcessingException ex) { throw new IllegalStateException(ex); }
  }

  private static <T> T read(String value, Class<T> type) {
    try { return JSON.readValue(value, type); }
    catch (JsonProcessingException ex) { throw new IllegalStateException(ex); }
  }

  private Source source(Key k) {
    var rows = db.query("""
        SELECT v.media_type,v.stage,p.pilot,p.active,v.title_vi FROM object_service_checklist_candidates c
        JOIN checklist_definition_versions v USING(code,revision)
        JOIN object_service_profiles p ON p.id=c.profile_id
        WHERE c.profile_id=? AND c.code=? AND c.revision=?
          AND (CAST(? AS text) IS NULL OR EXISTS (SELECT FROM monitoring_object_types WHERE code=?))
        """, (r,i) -> new Source(r.getString(1),r.getString(2),r.getBoolean(3),r.getBoolean(4),r.getString(5)),
        k.profileId(), k.code(), k.revision(),k.typeCode(),k.typeCode());
    require(!rows.isEmpty(), "Công việc không thuộc dịch vụ.");
    return rows.getFirst();
  }

  private List<Event> events(Key k, String type, boolean published) {
    return db.query("SELECT id,revision,state,policy,actor_id,changed_at FROM "
        + (published ? "published_service_checklist_rules" : "service_checklist_object_rules")
        + " WHERE profile_id=? AND code=? AND type_code IS NOT DISTINCT FROM ? ORDER BY id DESC LIMIT 20",
        (r,i) -> new Event(r.getLong(1),r.getInt(2),State.valueOf(r.getString(3)),
            read(r.getString(4),Policy.class),r.getString(5),r.getTimestamp(6).toInstant().toString()),
        k.profileId(), k.code(), type);
  }

  @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public View get(Key k) {
    source(k);
    var history = events(k,k.typeCode(),false);
    var fields = db.query("""
        SELECT f.code,f.name_vi,f.name_en,f.kind,f.minimum,f.maximum,f.options
        FROM monitoring_object_type_fields tf JOIN monitoring_object_field_definitions f ON f.code=tf.field_code
        WHERE tf.type_code=? AND f.active AND f.kind IN ('BOOLEAN','INTEGER','DECIMAL','SINGLE')
        ORDER BY tf.position,f.code
        """, (r,i) -> new Field(r.getString(1),r.getString(2),r.getString(3),r.getString(4),
            r.getBigDecimal(5),r.getBigDecimal(6),read(r.getString(7),List.class)), k.typeCode());
    return new View(history.isEmpty()?0:history.getFirst().id(),
        events(k,k.typeCode(),true).stream().findFirst().orElse(null),
        k.typeCode()==null ? null : events(k,null,true).stream().findFirst().orElse(null), history, fields);
  }

  static void validate(Policy p, boolean video, List<Field> fields) {
    require(p != null && p.mode()!=null && p.count()!=null, "Thiếu cấu hình.");
    EvidencePlan.validate(p.groups());
    require(p.library()==Library.SERVICE_ONLY || p.mode()==Mode.OPTIONAL,
        "Chỉ cấu hình thư viện cho công việc tùy chọn.");
    require(!p.allowException() || p.mode()==Mode.REQUIRED || p.mode()==Mode.CONDITIONAL,
        "Chỉ cho phép ngoại lệ với công việc bắt buộc.");
    p.count().check(video ? 5 : 50);
    require(video == (p.seconds()!=null), "Kiểm tra thời lượng theo loại bằng chứng.");
    if (video) p.seconds().check(300);
    var c = p.condition();
    require((p.mode()==Mode.CONDITIONAL)==(c!=null), "Điều kiện không phù hợp.");
    if (c == null) return;
    Field f = fields.stream().filter(x -> x.code().equals(c.field())).findFirst()
        .orElseThrow(() -> new ApiException(ErrorCode.INVALID_REQUEST,"Trường không thuộc đối tượng."));
    JsonNode v = JSON.valueToTree(c.value());
    require(v!=null && c.op()!=null, "Điều kiện còn thiếu.");
    boolean valid = switch (f.kind()) {
      case "BOOLEAN" -> c.op()==Op.EQ && v.isBoolean();
      case "SINGLE" -> c.op()==Op.EQ && v.isTextual()
          && f.options().stream().anyMatch(o -> o instanceof Map<?,?> m && v.textValue().equals(m.get("code")));
      case "INTEGER","DECIMAL" -> v.isNumber() && (f.kind().equals("DECIMAL") || v.isIntegralNumber())
          && (f.minimum()==null || f.minimum().compareTo(v.decimalValue())<=0)
          && (f.maximum()==null || f.maximum().compareTo(v.decimalValue())>=0);
      default -> false;
    };
    require(valid,"Sai kiểu, toán tử hoặc giá trị nằm ngoài phạm vi.");
  }

  @Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public Impact preview(Command command) {
    return inspect(command,actor.getCurrentUserId());
  }

  private Impact inspect(Command c, String user) {
    Key k = c.key();
    Source s = source(k);
    View view = get(k);
    if (view.version()!=c.version()) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    var warnings = new ArrayList<String>();
    var affected = db.queryForList("""
        SELECT t.code FROM monitoring_object_types t LEFT JOIN monitoring_object_type_services m
        ON m.object_type_code=t.code AND m.service_id=?
        WHERE t.active AND coalesce(m.compatibility,'REVIEW_REQUIRED')<>'NOT_SUPPORTED'
          AND (t.code=? OR (CAST(? AS text) IS NULL AND NOT EXISTS (
            SELECT FROM published_service_checklist_rules x WHERE x.profile_id=? AND x.code=? AND x.type_code=t.code)))
        ORDER BY t.code
        """, String.class,k.profileId(),k.typeCode(),k.typeCode(),k.profileId(),k.code());
    Policy next = c.policy();
    if (c.state()==State.RETIRED) {
      require(view.published()!=null && view.published().revision()==k.revision(),"Chưa phát hành phiên bản này.");
      next = view.published().policy();
    } else {
      validate(next,s.media().equals("VIDEO"),view.fields());
      if (c.state()==State.PUBLISHED) {
        require(s.pilot() && s.stage().equals("PROPOSED") && !affected.isEmpty(),
            "Dịch vụ, loại đối tượng hoặc công việc chưa thể áp dụng.");
        require(k.revision()==db.queryForObject("SELECT max(revision) FROM checklist_definition_versions WHERE code=?",
            Integer.class,k.code()),"Đã có định nghĩa mới hơn.");
      }
      if (next.count().max()>(s.media().equals("VIDEO")?3:20)
          || next.seconds()!=null && next.seconds().max()>120) warnings.add("SOFT_LIMIT");
      var peers = db.query("""
          SELECT r.code,r.policy,v.title_vi FROM published_service_checklist_rules r
          JOIN checklist_definition_versions v USING(code,revision)
          WHERE (r.type_code IS NULL OR r.type_code=? OR CAST(? AS text) IS NULL)
            AND (r.profile_id<>? OR r.code<>?) AND v.media_type=?
          ORDER BY r.code,r.profile_id,r.type_code
          """, (r,i) -> new Peer(r.getString(1),read(r.getString(2),Policy.class),r.getString(3)),
          k.typeCode(),k.typeCode(),k.profileId(),k.code(),s.media());
      for (var peer : peers) {
        if (peer.policy.mode()==Mode.NOT_APPLICABLE || next.mode()==Mode.NOT_APPLICABLE) continue;
        if (peer.code.equals(k.code()) || similar(peer.title,s.title())) {
          warnings.add("SIMILAR:"+peer.code);
          if (conflict(next.count(),peer.policy.count()) || conflict(next.seconds(),peer.policy.seconds()))
            warnings.add("CONFLICT:"+peer.code);
        }
      }
    }
    if (!s.active()) warnings.add("INACTIVE");
    if (k.typeCode()!=null && view.fallback()!=null) warnings.add("OVERRIDE");
    var unique = warnings.stream().distinct().toList();
    var payload = json(List.of(user,k,c.state(),view,next,affected,unique,s));
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      return new Impact(view,next,affected,unique,
          HexFormat.of().formatHex(digest.digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static boolean similar(String left,String right) {
    var words = new HashSet<>(Arrays.asList(left.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")));
    var other = new HashSet<>(Arrays.asList(right.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")));
    int total = words.size()+other.size();
    words.retainAll(other);
    return 8*words.size() >= 3*total;
  }

  private record Peer(String code,Policy policy,String title) {}
  private boolean conflict(Range a, Range b) {
    return a!=null && b!=null && (a.max()<b.min() || b.max()<a.min());
  }

  @Transactional
  public View apply(Command c) {
    String user = actor.getCurrentUserId();
    db.execute("LOCK TABLE service_checklist_object_rules IN SHARE ROW EXCLUSIVE MODE");
    Impact impact = inspect(c,user);
    if (!impact.previewToken().equals(c.previewToken())) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    var k = c.key();
    db.update("""
        INSERT INTO service_checklist_object_rules(profile_id,code,revision,type_code,state,policy,actor_id)
        VALUES (?,?,?,?,?,?::jsonb,?)
        """, k.profileId(),k.code(),k.revision(),k.typeCode(),c.state().name(),json(impact.next()),user);
    return get(k);
  }
}
