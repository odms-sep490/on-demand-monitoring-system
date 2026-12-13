package com.ondemandmonitoring.contract.template;

import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ContractTemplateSchema implements ApplicationRunner {
  private final DataSource dataSource;

  @Override
  public void run(ApplicationArguments args) throws Exception {
    try (var connection = dataSource.getConnection()) {
      if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) return;
    }
    new ResourceDatabasePopulator(new ClassPathResource(
        "seeddata/migrations/add_contract_templates.sql")).execute(dataSource);
  }
}
