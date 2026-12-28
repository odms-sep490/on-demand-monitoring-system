package com.ondemandmonitoring.order.objectservice;

import static com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.*;

import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class ObjectServiceRepository {
  private final JdbcTemplate db;

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Catalog load() {
    Settings settings = db.queryForObject("SELECT * FROM order_service_settings WHERE singleton",
        (r, i) -> new Settings(r.getLong("version"), r.getObject("default_service_id", UUID.class),
            new Limits(r.getInt("per_object"), r.getInt("per_order"), r.getInt("custom_per_object"),
                r.getInt("custom_per_order"), r.getInt("warning_percent")),
            r.getBoolean("allow_custom"), r.getBoolean("allow_bulk"), r.getBoolean("checklist_advice"),
            r.getBoolean("output_advice"), r.getBoolean("allow_photos")));
    var profiles = db.query("""
        SELECT p.*, s.is_active AS enabled,
          EXISTS (SELECT 1 FROM monitoring_object_type_services m
            JOIN monitoring_object_types t ON t.code=m.object_type_code
            WHERE m.service_id=p.id AND t.active AND m.compatibility IN ('RECOMMENDED','AVAILABLE')) AS eligible,
          EXISTS (SELECT 1 FROM service_checklists l
            JOIN checklist_definitions c ON c.id=l.checklist_id
            WHERE l.service_id=s.id AND c.is_active AND btrim(c.content)<>'') AS checklist,
          EXISTS (SELECT 1 FROM service_deliverables d
            JOIN deliverable_types t ON t.id=d.deliverable_type_id
            WHERE d.service_id=s.id AND t.is_active AND btrim(t.name)<>'') AS output
        FROM object_service_profiles p LEFT JOIN services s ON s.id=p.catalog_service_id
        ORDER BY p.code
        """, (r, i) -> {
          String vi = r.getString("name_vi"), en = r.getString("name_en");
          String dv = r.getString("description_vi"), de = r.getString("description_en");
          return new Profile(r.getObject("id", UUID.class), r.getString("code"),
              r.getString("catalog_service_id"), vi, en, dv, de, r.getBoolean("pilot"),
              r.getBoolean("active"), r.getLong("version"),
              blockers(vi, en, dv, de, r.getBoolean("enabled"), r.getBoolean("eligible"),
                  r.getBoolean("checklist"), r.getBoolean("output")));
        });
    Map<String, Map<UUID, Link>> matrix = new HashMap<>();
    db.query("SELECT * FROM monitoring_object_type_services", r -> {
      matrix.computeIfAbsent(r.getString("object_type_code"), k -> new HashMap<>())
          .put(r.getObject("service_id", UUID.class),
              new Link(Compatibility.valueOf(r.getString("compatibility")), r.getInt("display_order"),
                  r.getString("guidance_vi"), r.getString("guidance_en"), r.getString("reason_vi"),
                  r.getString("reason_en"), r.getLong("version")));
    });
    Map<Pair, Rule> rules = new HashMap<>();
    db.query("SELECT * FROM service_combination_rules", r -> {
      rules.put(new Pair(r.getObject("a", UUID.class), r.getObject("b", UUID.class)),
          new Rule(Action.valueOf(r.getString("action")), r.getString("message_vi"),
              r.getString("message_en"), r.getBoolean("active")));
    });
    return new Catalog(settings, profiles, matrix, rules);
  }
}
