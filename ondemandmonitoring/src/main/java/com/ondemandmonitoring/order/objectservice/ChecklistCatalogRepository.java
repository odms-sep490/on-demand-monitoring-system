package com.ondemandmonitoring.order.objectservice;

import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Admin comparison only. No proposed row participates in live pricing or service selection. */
@Repository
@RequiredArgsConstructor
public class ChecklistCatalogRepository {
  private final JdbcTemplate db;
  private final AdminConfigRepository services;

  public record Origin(String seedCode, String decision, String definitionId, String content,
      boolean active, boolean imageAssessmentEnabled) {}

  public record Proposal(String code, int revision, String stage, String titleVi, String titleEn,
      String acceptanceVi, String acceptanceEn, String mediaType, String imageCriterionVi,
      List<Origin> origins, List<UUID> profileIds) {}

  public record View(List<AdminServiceConfig.Type> types, List<ObjectServicePolicy.Profile> profiles,
      List<AdminServiceConfig.Cell> cells, List<Proposal> proposals) {}

  private record Key(String code, int revision) {}

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public View load() {
    var config = services.load();
    Map<Key,List<Origin>> origins = new HashMap<>();
    db.query("""
        SELECT o.code,o.revision,o.seed_code,o.decision,d.id,d.content,d.is_active,d.image_assessment_enabled
        FROM checklist_definition_origins o LEFT JOIN checklist_definitions d ON d.seed_code=o.seed_code
        ORDER BY o.seed_code
        """, r -> {
          var key = new Key(r.getString(1), r.getInt(2));
          origins.computeIfAbsent(key, ignored -> new ArrayList<>()).add(new Origin(
              r.getString(3), r.getString(4), r.getString(5), r.getString(6),
              r.getBoolean(7), r.getBoolean(8)));
        });
    Map<Key,List<UUID>> links = new HashMap<>();
    db.query("""
        SELECT code,revision,profile_id FROM object_service_checklist_candidates ORDER BY profile_id
        """, r -> {
          var key = new Key(r.getString(1), r.getInt(2));
          links.computeIfAbsent(key, ignored -> new ArrayList<>()).add(r.getObject(3, UUID.class));
        });
    var proposals = db.query("""
        SELECT DISTINCT ON (code) code,revision,stage,title_vi,title_en,acceptance_vi,acceptance_en,
               media_type,image_criterion_vi
        FROM checklist_definition_versions ORDER BY code,revision DESC
        """, (r,i) -> {
          var key = new Key(r.getString(1), r.getInt(2));
          return new Proposal(key.code(), key.revision(), r.getString(3), r.getString(4),
              r.getString(5), r.getString(6), r.getString(7), r.getString(8), r.getString(9),
              origins.getOrDefault(key, List.of()), links.getOrDefault(key, List.of()));
        });
    return new View(config.types(), config.profiles(), config.cells(), proposals);
  }
}
