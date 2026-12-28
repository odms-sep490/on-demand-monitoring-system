package com.ondemandmonitoring.order.objectservice;

import static org.junit.jupiter.api.Assertions.*;

import com.ondemandmonitoring.order.catalog.ObjectCatalogSchema;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "ODMS_TEST_JDBC_URL",
    matches = "jdbc:postgresql://127[.]0[.]0[.]1:(?!5433/)[0-9]+/odms_(fixture_verification|p2_copy|p2_empty)")
class ObjectServicePostgresTest {
  private static String sql(String file) throws Exception {
    return new ClassPathResource("seeddata/migrations/" + file + ".sql")
        .getContentAsString(StandardCharsets.UTF_8);
  }

  @Test
  void isolatedSeedAndReplay() throws Exception {
    var ds = new DriverManagerDataSource(System.getenv("ODMS_TEST_JDBC_URL"),
        System.getenv("ODMS_TEST_DB_USER"), System.getenv("ODMS_TEST_DB_PASSWORD"));
    var db = new JdbcTemplate(ds);
    var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    var verify = sql("verify_object_services");
    tx.executeWithoutResult(status -> {
      status.setRollbackOnly();
      String schema = "p301_" + UUID.randomUUID().toString().replace("-", "");
      db.execute("CREATE SCHEMA " + schema);
      db.execute("SET LOCAL search_path TO " + schema + ",public");
      db.execute("""
          CREATE TABLE services(id varchar PRIMARY KEY, code text UNIQUE, is_active boolean);
          CREATE TABLE service_checklists(service_id varchar, checklist_id varchar);
          CREATE TABLE checklist_definitions(id varchar, is_active boolean, content text);
          CREATE TABLE service_deliverables(service_id varchar, deliverable_type_id varchar);
          CREATE TABLE deliverable_types(id varchar, is_active boolean, name text);
          INSERT INTO services VALUES ('legacy','AREA_MONITORING',true);
          INSERT INTO service_checklists VALUES ('legacy','c');
          INSERT INTO checklist_definitions VALUES ('c',true,'survey');
          INSERT INTO service_deliverables VALUES ('legacy','d');
          INSERT INTO deliverable_types VALUES ('d',true,'photo');
          """);
      var runner = new ObjectCatalogSchema(db);
      ReflectionTestUtils.setField(runner, "objectsAdmin", true);
      assertDoesNotThrow(() -> runner.run(null));
      assertNull(db.queryForObject("SELECT to_regclass(current_schema()||'.object_service_profiles')", String.class));
      ReflectionTestUtils.setField(runner, "servicesAdmin", true);
      assertDoesNotThrow(() -> runner.run(null));
      var repo = new ObjectServiceRepository(db);
      var c = repo.load();
      assertEquals(9, c.profiles().size());
      assertEquals(4, c.profiles().stream().filter(p -> p.pilot()).count());
      assertEquals(13, c.matrix().size());
      assertTrue(c.matrix().values().stream().allMatch(m -> m.size() == 4));
      assertEquals(1, c.profiles().stream().filter(p -> p.selectable()).count());
      assertEquals(1, c.profiles().stream().filter(p -> p.blockers().isEmpty()).count());
      db.update("UPDATE order_service_settings SET version=2, warning_percent=75");
      db.update("UPDATE object_service_profiles SET active=true,name_vi='Admin' WHERE catalog_service_id='legacy'");
      db.update("DELETE FROM monitoring_object_type_services WHERE object_type_code='BUILDING'");
      db.update("""
          INSERT INTO service_combination_rules(a,b,action,message_vi,message_en)
          SELECT x.id,y.id,'BLOCK','Không','No' FROM object_service_profiles x,object_service_profiles y
          WHERE x.code='AREA_MONITORING' AND y.code='ROOF_INSPECTION'
          """);
      assertDoesNotThrow(() -> runner.run(null));
      db.execute(verify);
      var replay = repo.load();
      assertEquals(75, replay.settings().limits().warningPercent());
      assertFalse(replay.matrix().containsKey("BUILDING"));
      var option = replay.options("FOREST").getFirst();
      assertTrue(option.profile().selectable());
      assertEquals("Admin", option.profile().nameVi());
      var key = replay.rules().keySet().iterator().next();
      assertTrue(replay.exception(key.b(),key.a()).isPresent());
      db.update("UPDATE checklist_definitions SET is_active=false");
      assertTrue(repo.load().profiles().stream().noneMatch(p -> p.selectable()));
      db.update("DELETE FROM services WHERE id='legacy'");
      assertTrue(repo.load().profiles().stream().allMatch(p -> p.catalogServiceId() == null));
      assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
          () -> db.update("UPDATE service_combination_rules SET a=b,b=a"));
    });
  }
}
