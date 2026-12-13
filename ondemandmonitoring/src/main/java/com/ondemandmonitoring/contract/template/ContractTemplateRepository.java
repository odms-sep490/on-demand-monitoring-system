package com.ondemandmonitoring.contract.template;

import com.ondemandmonitoring.common.exception.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ContractTemplateRepository {
  private final JdbcTemplate db;
  private static final String SELECT = """
      SELECT t.id,t.version_number,t.name,t.description,t.change_note,t.status,
             t.original_file_name,t.file_size,t.checksum_sha256,t.version,
             coalesce(c.full_name,t.created_by) created_by,t.created_at,
             coalesce(u.full_name,t.updated_by) updated_by,t.updated_at,
             coalesce(a.full_name,t.activated_by) activated_by,t.activated_at,
             coalesce(r.full_name,t.archived_by) archived_by,t.archived_at
      FROM contract_templates t
      LEFT JOIN users c ON c.id=t.created_by
      LEFT JOIN users u ON u.id=t.updated_by
      LEFT JOIN users a ON a.id=t.activated_by
      LEFT JOIN users r ON r.id=t.archived_by
      """;
  private static final DataClassRowMapper<ContractTemplate> MAPPER =
      new DataClassRowMapper<>(ContractTemplate.class);

  List<ContractTemplate> list() {
    return db.query(SELECT + " ORDER BY t.version_number DESC", MAPPER);
  }

  ContractTemplate get(UUID id) {
    return db.query(SELECT + " WHERE t.id=?", MAPPER, id).stream().findFirst()
        .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
  }

  Optional<ContractTemplate> active(boolean lock) {
    return db.query(SELECT + " WHERE t.status='ACTIVE'" + (lock ? " FOR SHARE OF t" : ""), MAPPER)
        .stream().findFirst();
  }

  // Serialize publication even when there is no current version to lock.
  void lockPublication() {
    db.execute("LOCK TABLE contract_templates IN SHARE ROW EXCLUSIVE MODE");
  }

  void insert(UUID id, ContractTemplate.Details details, ContractDocxValidator.Document file,
              String bucket, String key, String actor) {
    db.update("""
        INSERT INTO contract_templates(id,name,description,change_note,original_file_name,s3_bucket,
          s3_key,content_type,file_size,checksum_sha256,created_by,updated_by)
        VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
        """, id, details.name().strip(), details.description(), details.changeNote(), file.name(),
        bucket, key, ContractDocxValidator.MIME, file.bytes().length, file.hash(), actor, actor);
  }

  void edit(UUID id, long version, ContractTemplate.Details details, String actor) {
    check(db.update("""
        UPDATE contract_templates SET name=?,description=?,change_note=?,updated_by=?,
          updated_at=clock_timestamp(),version=version+1 WHERE id=? AND version=? AND status='DRAFT'
        """, details.name().strip(), details.description(), details.changeNote(), actor, id, version));
  }

  void activate(UUID id, long version, String actor) {
    check(db.update("""
        UPDATE contract_templates SET status='ACTIVE',activated_by=?,activated_at=clock_timestamp(),
          updated_by=?,updated_at=clock_timestamp(),version=version+1
        WHERE id=? AND version=? AND status='DRAFT'
        """, actor, actor, id, version));
  }

  void archive(UUID id, long version, String actor) {
    check(db.update("""
        UPDATE contract_templates SET status='ARCHIVED',archived_by=?,archived_at=clock_timestamp(),
          updated_by=?,updated_at=clock_timestamp(),version=version+1
        WHERE id=? AND version=? AND status='ACTIVE'
        """, actor, actor, id, version));
  }

  private void check(int count) {
    if (count != 1) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
  }

  record Location(String bucket, String key) {}

  Location location(UUID id) {
    return db.queryForObject("SELECT s3_bucket,s3_key FROM contract_templates WHERE id=?",
        (rs, row) -> new Location(rs.getString(1), rs.getString(2)), id);
  }

  void event(UUID id, String actor, String action, String orderId) {
    db.update("INSERT INTO contract_template_events(template_id,actor_id,action,order_id) VALUES (?,?,?,?)",
        id, actor, action, orderId);
  }
}
