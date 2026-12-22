package com.ondemandmonitoring.order.draft;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class OrderDraftRepository {
  private final JdbcTemplate db;
  private static final ObjectMapper JSON = new ObjectMapper();
  @org.springframework.beans.factory.annotation.Value("${odms.object-services.read-enabled:false}")
  private boolean readV2;
  @org.springframework.beans.factory.annotation.Value("${odms.object-checklists.enabled:false}")
  private boolean listV3;

  private String live() {
    return live(false);
  }

  private String live(boolean includeChecklistDrafts) {
    return "user_id=? and status='ACTIVE' and expires_at>now() and schema_version "
        + (!readV2 ? "=1" : includeChecklistDrafts && listV3 ? "in (1,2,3)" : "in (1,2)");
  }

  static Body decode(String value) {
    try {
      return JSON.readValue(value, Body.class);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  String encode(Body body) {
    try {
      return JSON.writeValueAsString(body);
    } catch (JsonProcessingException e) {
      throw new ApiException(ErrorCode.INVALID_REQUEST);
    }
  }

  void convert(UUID draft, UUID id) {
    db.update(
        "update order_draft_object_origins set converted_at=now() where draft_id=? and object_id=?"
            + " and osm_key is not null and converted_at is null",
        draft,
        id);
  }

  void remember(UUID draft, Item item, DraftGeometry.Origin origin) {
    try {
      db.update(
          "insert into"
              + " order_draft_object_origins(draft_id,object_id,initial_type,original,split_from,osm_key,osm_fetched_at)"
              + " values(?,?,?,?::jsonb,?,?,?) on conflict do nothing",
          draft,
          item.id(),
          item.typeCode(),
          JSON.writeValueAsString(item.geometry()),
          item.splitFrom(),
          origin == null ? null : origin.osmKey(),
          origin == null || origin.fetchedAt() == null
              ? null
              : java.sql.Timestamp.from(origin.fetchedAt()));
    } catch (JsonProcessingException e) {
      throw new ApiException(ErrorCode.INVALID_REQUEST);
    }
  }

  Map<UUID, DraftGeometry.Origin> origins(UUID draft) {
    var result = new HashMap<UUID, DraftGeometry.Origin>();
    db.query(
        "select object_id,initial_type,original,split_from,osm_key,osm_fetched_at,converted_at from"
            + " order_draft_object_origins where draft_id=?",
        rs -> {
          try {
            result.put(
                rs.getObject(1, UUID.class),
                new DraftGeometry.Origin(
                    rs.getString(2),
                    JSON.readValue(
                        rs.getString(3),
                        new com.fasterxml.jackson.core.type.TypeReference<
                            Map<String, Object>>() {}),
                    rs.getObject(4, UUID.class),
                    rs.getString(5),
                    rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant(),
                    rs.getTimestamp(7) != null));
          } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
          }
        },
        draft);
    return result;
  }

  void lockCatalog(long version) {
    if (db.queryForList(
            "select version from monitoring_object_settings where singleton and version=? for"
                + " share",
            Long.class,
            version)
        .isEmpty())
      throw new ApiException(
          ErrorCode.CONCURRENT_UPDATE, "Danh mục đã thay đổi. Vui lòng đối chiếu bản nháp.");
  }

  boolean allMeetMinimum(List<String> polygons, int minimum) {
    if (polygons.isEmpty()) return true;
    // Bind WKT as values. One PostGIS round trip even at the configured object limit.
    String parameters = String.join(",", Collections.nCopies(polygons.size(), "(?::text)"));
    List<Object> values = new ArrayList<>();
    values.add(minimum);
    values.addAll(polygons);
    return Boolean.TRUE.equals(
        db.queryForObject(
            "select min(ST_Area(ST_GeomFromText(wkt,4326)::geography)) >= ? from (values "
                + parameters
                + ") as shapes(wkt)",
            Boolean.class,
            values.toArray()));
  }

  List<Summary> list(String owner) {
    return db.query(
        "select"
            + " id,version,updated_at,expires_at,body->'area'->>'address',jsonb_array_length(body->'objects'),schema_version"
            + " from order_drafts where "
            + live(true)
            + " and not transient_session order by updated_at desc",
        (rs, n) ->
            new Summary(
                rs.getObject(1, UUID.class),
                rs.getLong(2),
                rs.getTimestamp(3).toInstant(),
                rs.getTimestamp(4).toInstant(),
                rs.getString(5),
                rs.getInt(6),rs.getInt(7)),
        owner);
  }

  OrderDraft get(String owner, UUID id) {
    return db
        .query(
            "select id,version,updated_at,expires_at,body from order_drafts where "
                + live()
                + " and id=?",
            (rs, n) ->
                new OrderDraft(
                    id,
                    rs.getLong(2),
                    rs.getTimestamp(3).toInstant(),
                    rs.getTimestamp(4).toInstant(),
                    decode(rs.getString(5))),
            owner,
            id)
        .stream()
        .findFirst()
        .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
  }

  void requireReadable(String owner,UUID id) {
    if(db.queryForList("select id from order_drafts where "+live(true)+" and id=?",UUID.class,owner,id).isEmpty())
      throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
  }

  void insert(String owner, UUID id, String body, int schema, boolean creationSession) {
    db.query("select pg_advisory_xact_lock(20148130,hashtext(?))", rs -> {}, owner);
    db.update(
        "update order_drafts set status='EXPIRED' where user_id=? and status='ACTIVE' and"
            + " expires_at<=now()",
        owner);
    // Only user-visible saved drafts count toward the legacy quota.
    if (!creationSession && db.queryForObject(
            "select count(*) from order_drafts where user_id=? and status='ACTIVE' and not transient_session",
            Integer.class,
            owner)
        >= 5)
      throw new ApiException(
          ErrorCode.INVALID_REQUEST, "Bạn đã có 5 bản nháp. Hãy bỏ một bản trước khi tạo mới.");
    if (db.update(
            "insert into order_drafts(id,user_id,version,body,schema_version) values (?,?,1,?::jsonb,?) on conflict"
                + " do nothing",
            id,
            owner,
            body, schema)
        != 1) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
  }

  void startSession(String owner, UUID id) {
    if (db.update("update order_drafts set transient_session=true where id=? and user_id=?"
        + " and version=1 and status='ACTIVE' and order_id is null", id, owner) != 1)
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
  }

  // Only a live creation session may be renewed. Never revive a submitted or expired order.
  int resumeSession(String owner, UUID id) {
    return db.query("""
        UPDATE order_drafts SET expires_at=now()+interval '30 minutes'
        WHERE id=? AND user_id=? AND transient_session AND order_id IS NULL
          AND status='ACTIVE' AND expires_at>now() AND schema_version IN (1,2,3)
        RETURNING schema_version
        """, rs -> rs.next() ? rs.getInt(1) : 0, id, owner);
  }

  boolean session(String owner, UUID id, boolean leave) {
    if (!leave) return resumeSession(owner, id) != 0;
    String action = "status='DISCARDED',version=version+1,updated_at=now()";
    return db.update("update order_drafts set " + action
        + " where id=? and user_id=? and transient_session and order_id is null"
        + " and status='ACTIVE' and expires_at>now()", id, owner) == 1;
  }

  void change(String owner, UUID id, long version, String body, int schema) {
    int rows =
        body == null
            ? db.update(
                "update order_drafts set status='DISCARDED',version=version+1,updated_at=now()"
                    + " where "
                    + live()
                    + " and id=? and version=?",
                owner,
                id,
                version)
            : db.update(
                "update order_drafts set"
                    + " body=?::jsonb,schema_version=?,version=version+1,updated_at=now(),expires_at=now()+interval"
                    + " '30 days' where "
                    + live()
                    + " and id=? and version=? and schema_version<=?",
                body, schema,
                owner,
                id,
                version, schema);
    if (rows != 1) {
      get(owner, id);
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    }
  }
}
