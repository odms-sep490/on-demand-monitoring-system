import jakarta.persistence.Entity;
import jakarta.persistence.Converter;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

// Standalone metadata validation. No Spring application, schedulers or cloud clients.
class ValidateOrderSchema {
  public static void main(String[] args) throws Exception {
    if (!args[0].matches("[1-9][0-9]{3,4}") || !args[1].matches("odms_p501_(clean_)?copy"))
      throw new IllegalArgumentException("Disposable DB only");
    var registry = new StandardServiceRegistryBuilder()
        .applySetting("hibernate.connection.url", "jdbc:postgresql://127.0.0.1:" + args[0] + "/" + args[1])
        .applySetting("hibernate.connection.username", "postgres")
        .applySetting("hibernate.connection.password", System.getenv("P501_PASSWORD"))
        .applySetting("hibernate.hbm2ddl.auto", "validate")
        .build();
    try {
      var sources = new MetadataSources(registry);
      var scan = new ClassPathScanningCandidateComponentProvider(false);
      scan.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
      scan.addIncludeFilter(new AnnotationTypeFilter(Converter.class));
      for (var bean : scan.findCandidateComponents("com.ondemandmonitoring"))
        sources.addAnnotatedClass(Class.forName(bean.getBeanClassName()));
      var metadata = sources.getMetadataBuilder()
          .applyPhysicalNamingStrategy(new PhysicalNamingStrategySnakeCaseImpl()).build();
      var order = metadata.getEntityBinding("com.ondemandmonitoring.order.domain.Order");
      if (!order.getTable().getColumn(new org.hibernate.mapping.Column("service_id")).isNullable())
        throw new IllegalStateException("Order.service_id mapping must allow OBJECT_SERVICES");
      try (var factory = metadata.buildSessionFactory()) {
        System.out.println("Validated entities " + factory.getMetamodel().getEntities().size());
      }
    } finally {
      StandardServiceRegistryBuilder.destroy(registry);
    }
  }
}
