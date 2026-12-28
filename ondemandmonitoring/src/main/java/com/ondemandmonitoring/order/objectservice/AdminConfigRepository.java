package com.ondemandmonitoring.order.objectservice;

import static com.ondemandmonitoring.order.objectservice.AdminServiceConfig.*;

import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class AdminConfigRepository {
  private final JdbcTemplate db;
  private final ObjectServiceRepository catalog;

  View load() {
    var model = catalog.load();
    var types = db.query("""
        SELECT code,name_vi,name_en,active FROM monitoring_object_types ORDER BY display_order,code
        """, (r,i) -> new Type(r.getString(1),r.getString(2),r.getString(3),r.getBoolean(4)));
    var sources = db.query("SELECT id,name,is_active,version FROM services ORDER BY id",
        (r,i) -> new Source(r.getString(1),r.getString(2),r.getBoolean(3),r.getLong(4)));
    var cells = new ArrayList<Cell>();
    for (var type : types) {
      var links = model.matrix().getOrDefault(type.code(), Map.of());
      for (var profile : model.profiles()) {
        var l = links.get(profile.id());
        if (l != null) cells.add(new Cell(type.code(), profile.id(), l.compatibility(), l.displayOrder(),
            l.guidanceVi(), l.guidanceEn(), l.reasonVi(), l.reasonEn()));
      }
    }
    var rules = model.rules().entrySet().stream().map(entry -> {
      var pair = entry.getKey();
      var rule = entry.getValue();
      return new Combination(pair.a(), pair.b(), rule.action(), rule.messageVi(), rule.messageEn(), rule.active());
    }).sorted(Comparator.comparing(Combination::a).thenComparing(Combination::b)).toList();
    var history = db.query("""
        SELECT version,actor_id,changed_at,jsonb_array_length(diff)
        FROM order_service_config_history ORDER BY version DESC LIMIT 10
        """, (r,i) -> new Audit(r.getLong(1),r.getString(2),r.getTimestamp(3).toInstant().toString(),r.getInt(4)));
    return db.queryForObject("""
        SELECT version,(settings->>'objectLimit')::int FROM monitoring_object_settings WHERE singleton
        """, (r,i) -> new View(r.getLong(1), r.getInt(2), types, sources, model.settings(),
            model.profiles(), cells, rules, history));
  }

  boolean lock(long catalogVersion, long expectedVersion) {
    return !db.queryForList("""
        SELECT version FROM monitoring_object_settings WHERE singleton AND version=? FOR SHARE
        """, Long.class, catalogVersion).isEmpty()
        && !db.queryForList("""
        SELECT version FROM order_service_settings WHERE singleton AND version=? FOR UPDATE
        """, Long.class, expectedVersion).isEmpty();
  }

  void save(Cell c) {
    db.update("""
        INSERT INTO monitoring_object_type_services AS m
          (object_type_code,service_id,compatibility,display_order,guidance_vi,guidance_en,reason_vi,reason_en)
        VALUES (?,?,?,?,?,?,?,?)
        ON CONFLICT (object_type_code,service_id) DO UPDATE SET
          compatibility=excluded.compatibility,display_order=excluded.display_order,
          guidance_vi=excluded.guidance_vi,guidance_en=excluded.guidance_en,
          reason_vi=excluded.reason_vi,reason_en=excluded.reason_en,version=m.version+1
        """, c.typeCode(), c.serviceId(), c.compatibility().name(), c.displayOrder(),
        c.guidanceVi(), c.guidanceEn(), c.reasonVi(), c.reasonEn());
  }

  void save(Combination r) {
    db.update("""
        INSERT INTO service_combination_rules AS m (a,b,action,message_vi,message_en,active)
        VALUES (?,?,?,?,?,?) ON CONFLICT (a,b) DO UPDATE SET
          action=excluded.action,message_vi=excluded.message_vi,message_en=excluded.message_en,
          active=excluded.active,version=m.version+1
        """, r.a(), r.b(), r.action().name(), r.messageVi(), r.messageEn(), r.active());
  }

  void save(Edit p) {
    db.update("""
        UPDATE object_service_profiles SET catalog_service_id=?,name_vi=?,name_en=?,
          description_vi=?,description_en=?,active=?,version=version+1 WHERE id=?
        """, p.catalogServiceId(), p.nameVi(), p.nameEn(), p.descriptionVi(), p.descriptionEn(),
        p.active(), p.id());
  }

  void save(Options o) {
    var l = o.limits();
    db.update("""
        UPDATE order_service_settings SET default_service_id=?,per_object=?,per_order=?,
          custom_per_object=?,custom_per_order=?,warning_percent=?,allow_custom=?,allow_bulk=?,
          checklist_advice=?,output_advice=?,allow_photos=? WHERE singleton
        """, o.defaultServiceId(), l.perObject(), l.perOrder(), l.customPerObject(),
        l.customPerOrder(), l.warningPercent(), o.allowCustom(), o.allowBulk(),
        o.checklistAdvice(), o.outputAdvice(), o.allowPhotos());
  }

  void log(String actor, String changes) {
    db.update("""
        WITH next AS (
          UPDATE order_service_settings SET version=version+1 WHERE singleton RETURNING version
        )
        INSERT INTO order_service_config_history(version,actor_id,diff)
        SELECT version,?,?::jsonb FROM next
        """, actor, changes);
  }
}
