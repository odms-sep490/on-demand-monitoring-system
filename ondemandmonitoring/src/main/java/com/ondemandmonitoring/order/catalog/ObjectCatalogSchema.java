package com.ondemandmonitoring.order.catalog;

import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@ConditionalOnExpression(
    "${odms.objects.admin-enabled:false} or ${odms.objects.wizard-enabled:false} or ${odms.objects.scope-read-enabled:false}")
public class ObjectCatalogSchema implements ApplicationRunner {
  private final JdbcTemplate jdbc;

  @org.springframework.beans.factory.annotation.Value("${odms.object-services.admin-enabled:false}")
  private boolean servicesAdmin;

  @org.springframework.beans.factory.annotation.Value("${odms.objects.admin-enabled:false}")
  private boolean objectsAdmin;

  @org.springframework.beans.factory.annotation.Value("${odms.object-services.read-enabled:false}")
  private boolean servicesRead;

  @org.springframework.beans.factory.annotation.Value("${odms.object-checklists.enabled:false}")
  private boolean checklistCatalog;

  @Override
  @Transactional(rollbackFor = Exception.class)
  public void run(ApplicationArguments args) throws Exception {
    boolean postgres =
        jdbc.execute(
            (org.springframework.jdbc.core.ConnectionCallback<Boolean>)
                c -> "PostgreSQL".equals(c.getMetaData().getDatabaseProductName()));
    if (!postgres) return;
    jdbc.execute("SELECT pg_advisory_xact_lock(20148129)");
    jdbc.execute(
        new ClassPathResource("seeddata/migrations/add_monitoring_object_catalog.sql")
            .getContentAsString(StandardCharsets.UTF_8));
    jdbc.execute(
        new ClassPathResource("seeddata/migrations/add_order_drafts.sql")
            .getContentAsString(StandardCharsets.UTF_8));
    jdbc.execute(
        new ClassPathResource("seeddata/migrations/add_draft_object_origins.sql")
            .getContentAsString(StandardCharsets.UTF_8));
    jdbc.execute(
        new ClassPathResource("seeddata/migrations/add_osm_geometry_cache.sql")
            .getContentAsString(StandardCharsets.UTF_8));
    jdbc.execute(
        new ClassPathResource("seeddata/migrations/add_draft_references.sql")
            .getContentAsString(StandardCharsets.UTF_8));
    jdbc.execute(
        new ClassPathResource("seeddata/migrations/add_order_scopes.sql")
            .getContentAsString(StandardCharsets.UTF_8));
    if ((objectsAdmin && servicesAdmin) || servicesRead) {
      jdbc.execute(
          new ClassPathResource("seeddata/migrations/add_object_services.sql")
              .getContentAsString(StandardCharsets.UTF_8));
    }
    if (servicesRead) {
      if (checklistCatalog) {
        jdbc.execute(new ClassPathResource("seeddata/migrations/add_checklist_catalog_proposals.sql")
            .getContentAsString(StandardCharsets.UTF_8));
        jdbc.execute(new ClassPathResource("seeddata/migrations/add_service_checklist_rules.sql")
            .getContentAsString(StandardCharsets.UTF_8));
      }
      jdbc.execute(new ClassPathResource("seeddata/migrations/add_order_drafts_v2.sql")
          .getContentAsString(StandardCharsets.UTF_8));
      jdbc.execute(new ClassPathResource("seeddata/migrations/add_service_reference_links.sql")
          .getContentAsString(StandardCharsets.UTF_8));
      jdbc.execute(new ClassPathResource("seeddata/migrations/add_draft_recovery.sql")
          .getContentAsString(StandardCharsets.UTF_8));
      if (checklistCatalog) {
        jdbc.execute(new ClassPathResource("seeddata/migrations/add_order_drafts_v3.sql")
            .getContentAsString(StandardCharsets.UTF_8));
      }
      jdbc.execute(new ClassPathResource("seeddata/migrations/add_scope_services.sql")
          .getContentAsString(StandardCharsets.UTF_8));
      if (checklistCatalog) {
        jdbc.execute(new ClassPathResource("seeddata/migrations/add_monitoring_pois.sql")
            .getContentAsString(StandardCharsets.UTF_8));
        jdbc.execute(new ClassPathResource("seeddata/migrations/add_reference_annotations.sql")
            .getContentAsString(StandardCharsets.UTF_8));
        jdbc.execute(new ClassPathResource("seeddata/migrations/add_checklist_recovery.sql")
            .getContentAsString(StandardCharsets.UTF_8));
      }
      jdbc.execute(new ClassPathResource("seeddata/migrations/add_order_review_issues.sql")
          .getContentAsString(StandardCharsets.UTF_8));
    }
  }
}
