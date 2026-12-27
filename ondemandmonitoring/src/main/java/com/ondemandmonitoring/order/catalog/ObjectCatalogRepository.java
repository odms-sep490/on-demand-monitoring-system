package com.ondemandmonitoring.order.catalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.order.catalog.ObjectCatalog.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ObjectCatalogRepository {
  private final JdbcTemplate db;
  private static final ObjectMapper JSON = new ObjectMapper();

  private static <T> T read(String json, Class<T> target) {
    try {
      return JSON.readValue(json, target);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Invalid catalog data", e);
    }
  }

  private static String write(Object value) {
    try {
      return JSON.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Cannot serialize catalog", e);
    }
  }

  ObjectCatalog load() {
    record State(long version, Limits limits) {}
    var state =
        db.queryForObject(
            "SELECT version,settings FROM monitoring_object_settings WHERE singleton",
            (r, i) -> new State(r.getLong(1), read(r.getString(2), Limits.class)));
    Map<String, List<Binding>> bindings = new HashMap<>();
    db.query(
        "SELECT type_code,field_code,required FROM monitoring_object_type_fields ORDER BY position",
        r -> {
          bindings
              .computeIfAbsent(r.getString(1), key -> new ArrayList<>())
              .add(new Binding(r.getString(2), r.getBoolean(3)));
        });
    var types =
        db.query(
            "SELECT * FROM monitoring_object_types ORDER BY display_order,code",
            (r, i) ->
                new ObjectType(
                    r.getString("code"),
                    r.getString("name_vi"),
                    r.getString("name_en"),
                    r.getString("description_vi"),
                    r.getString("description_en"),
                    r.getString("icon"),
                    r.getString("color"),
                    r.getInt("display_order"),
                    r.getBoolean("active"),
                    r.getBoolean("allow_manual"),
                    r.getBigDecimal("min_area_m2"),
                    r.getBigDecimal("warn_area_m2"),
                    bindings.getOrDefault(r.getString("code"), List.of())));
    var fields =
        db.query(
            "SELECT * FROM monitoring_object_field_definitions ORDER BY code",
            (r, i) ->
                new Field(
                    r.getString("code"),
                    r.getString("name_vi"),
                    r.getString("name_en"),
                    r.getString("hint_vi"),
                    r.getString("hint_en"),
                    Kind.valueOf(r.getString("kind")),
                    r.getString("unit"),
                    r.getBigDecimal("minimum"),
                    r.getBigDecimal("maximum"),
                    List.of(read(r.getString("options"), Option[].class)),
                    r.getBoolean("active")));
    var mappings =
        db.query(
            "SELECT * FROM monitoring_object_osm_rules ORDER BY priority,rule_code",
            (r, i) ->
                new Mapping(
                    Rule.valueOf(r.getString("rule_code")),
                    r.getString("type_code"),
                    r.getInt("priority"),
                    r.getBoolean("active")));
    var relations =
        db.query(
            "SELECT * FROM monitoring_object_relation_rules ORDER BY parent_code,child_code",
            (r, i) ->
                new Relation(r.getString(1), r.getString(2), Decision.valueOf(r.getString(3))));
    return new ObjectCatalog(state.version(), types, fields, mappings, relations, state.limits());
  }

  boolean advance(long version) {
    return db.update(
            "UPDATE monitoring_object_settings SET version=version+1 WHERE singleton AND version=?",
            version)
        == 1;
  }

  void log(ObjectCatalog snapshot, String actor, String operation) {
    db.update(
        """
        INSERT INTO monitoring_object_config_history(version,actor_id,operation,snapshot)
        VALUES (?,?,?,?::jsonb)
        """,
        snapshot.version(),
        actor,
        operation,
        write(snapshot));
  }

  void saveType(ObjectType type) {
    db.update(
        """
INSERT INTO monitoring_object_types
(code,name_vi,name_en,description_vi,description_en,icon,color,display_order,active,allow_manual,min_area_m2,warn_area_m2)
VALUES (?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(code) DO UPDATE SET
name_vi=excluded.name_vi,name_en=excluded.name_en,description_vi=excluded.description_vi,
description_en=excluded.description_en,icon=excluded.icon,color=excluded.color,
display_order=excluded.display_order,active=excluded.active,allow_manual=excluded.allow_manual,
min_area_m2=excluded.min_area_m2,warn_area_m2=excluded.warn_area_m2
""",
        type.code(),
        type.nameVi(),
        type.nameEn(),
        type.descriptionVi(),
        type.descriptionEn(),
        type.icon(),
        type.color(),
        type.displayOrder(),
        type.active(),
        type.allowManual(),
        type.minAreaM2(),
        type.warnAreaM2());
    db.update("DELETE FROM monitoring_object_type_fields WHERE type_code=?", type.code());
    for (int i = 0; i < type.fields().size(); i++) {
      var field = type.fields().get(i);
      db.update(
          "INSERT INTO monitoring_object_type_fields(type_code,field_code,required,position) VALUES"
              + " (?,?,?,?)",
          type.code(),
          field.fieldCode(),
          field.required(),
          i);
    }
  }

  void saveField(Field field) {
    db.update(
        """
INSERT INTO monitoring_object_field_definitions
(code,name_vi,name_en,hint_vi,hint_en,kind,unit,minimum,maximum,options,active)
VALUES (?,?,?,?,?,?,?,?,?,?::jsonb,?) ON CONFLICT(code) DO UPDATE SET
name_vi=excluded.name_vi,name_en=excluded.name_en,hint_vi=excluded.hint_vi,hint_en=excluded.hint_en,
unit=excluded.unit,minimum=excluded.minimum,maximum=excluded.maximum,options=excluded.options,active=excluded.active
""",
        field.code(),
        field.nameVi(),
        field.nameEn(),
        field.hintVi(),
        field.hintEn(),
        field.kind().name(),
        field.unit(),
        field.minimum(),
        field.maximum(),
        write(field.options()),
        field.active());
  }

  void saveRules(Rules rules) {
    db.update("DELETE FROM monitoring_object_osm_rules");
    db.update("DELETE FROM monitoring_object_relation_rules");
    db.batchUpdate(
        "INSERT INTO monitoring_object_osm_rules(rule_code,type_code,priority,active) VALUES"
            + " (?,?,?,?)",
        rules.mappings().stream()
            .map(m -> new Object[] {m.ruleCode().name(), m.typeCode(), m.priority(), m.active()})
            .toList());
    db.batchUpdate(
        "INSERT INTO monitoring_object_relation_rules(parent_code,child_code,decision) VALUES"
            + " (?,?,?)",
        rules.relations().stream()
            .map(r -> new Object[] {r.parentCode(), r.childCode(), r.decision().name()})
            .toList());
  }

  Integer servicePerOrderLimit() {
    if (Boolean.FALSE.equals(
        db.queryForObject("SELECT to_regclass('order_service_settings') IS NOT NULL", Boolean.class))) {
      return null;
    }
    return db.query(
        "SELECT per_order FROM order_service_settings WHERE singleton",
        r -> r.next() ? r.getInt(1) : null);
  }

  void saveLimits(Limits settings) {
    db.update(
        "UPDATE monitoring_object_settings SET settings=?::jsonb WHERE singleton", write(settings));
  }

  private void checkDrafts(String code, boolean type) {
    String condition = type ? "item->>'typeCode' = ?" : "jsonb_exists(item->'answers', ?)";
    if (Boolean.TRUE.equals(db.queryForObject(
        "SELECT EXISTS(SELECT FROM order_drafts, jsonb_array_elements(body->'objects') item "
            + "WHERE status='ACTIVE' AND expires_at>now() AND " + condition + ")",
        Boolean.class, code))) {
      throw new com.ondemandmonitoring.common.exception.ApiException(
          com.ondemandmonitoring.common.exception.ErrorCode.INVALID_REQUEST,
          "Đang được sử dụng trong bản nháp. Hãy ngừng sử dụng thay vì xóa.");
    }
  }

  void deleteType(String code) {
    checkDrafts(code, true);
    db.update("DELETE FROM monitoring_object_type_fields WHERE type_code=?", code);
    db.update("DELETE FROM monitoring_object_types WHERE code=?", code);
  }

  void deleteField(String code) {
    checkDrafts(code, false);
    db.update("DELETE FROM monitoring_object_field_definitions WHERE code=?", code);
  }
}
