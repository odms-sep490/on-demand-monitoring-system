package com.ondemandmonitoring.order.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.support.TestPropertySourceUtils;

class ObjectCatalogGateTest {
  @ParameterizedTest
  @CsvSource({"false,false", "false,true", "true,false", "true,true"})
  void independentRegistration(boolean admin, boolean wizard) {
    try (var context = new AnnotationConfigApplicationContext()) {
      var db = mock(DataSource.class);
      context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(db));
      context.registerBean(ObjectCatalogService.class, () -> mock(ObjectCatalogService.class));
      TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
          context, "odms.objects.admin-enabled=" + admin, "odms.objects.wizard-enabled=" + wizard);
      context.register(
          ObjectCatalogSchema.class,
          AdminObjectCatalogController.class,
          CustomerObjectCatalogController.class);
      context.refresh();
      assertEquals(admin, !context.getBeansOfType(AdminObjectCatalogController.class).isEmpty());
      assertEquals(
          wizard, !context.getBeansOfType(CustomerObjectCatalogController.class).isEmpty());
      assertEquals(admin || wizard, !context.getBeansOfType(ObjectCatalogSchema.class).isEmpty());
      verifyNoInteractions(db);
    }
  }
}
