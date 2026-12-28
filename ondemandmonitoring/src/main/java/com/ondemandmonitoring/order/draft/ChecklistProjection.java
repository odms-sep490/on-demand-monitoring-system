package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.draft.DraftGeometry.require;
import static com.ondemandmonitoring.order.draft.ScopeRepository.json;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

final class ChecklistProjection {
    private ChecklistProjection() {}

    static void write(JdbcTemplate db,String order,long revision,String user,UUID sid,Map<?,?> doc,
                      UUID id,long version,UUID operation) {
      db.update("""
          insert into order_checklist_revisions(id,order_id,revision,actor_id,change_summary,created_at,version,
              payload_fingerprint,scope_revision_id,snapshot,draft_id,draft_version,operation_id)
          values(gen_random_uuid()::text,?,?,?,'Customer checklist snapshot',now(),0,?,?,?::jsonb,?,?,?)
          """,order,revision,user,ScopeRepository.digest(doc),sid,json(doc),id,version,operation);
      // File IDs come from the validated server draft. Pin staging before cleanup can detach them.
      for(Object raw:(List<?>)doc.get("photoFileIds")) {
        UUID file=UUID.fromString(raw.toString());
        require(!db.queryForList("""
            select file_id from order_draft_references where draft_id=? and file_id=? and status='LINKED' for share
            """,id,file).isEmpty(),"Ảnh không còn khả dụng.");
        db.update("insert into order_scope_files(file_id,order_id) values(?,?) on conflict(file_id) do nothing",file,order);
        require(!db.queryForList("select 1 from order_scope_files where file_id=? and order_id=?",file,order).isEmpty(),
            "Ảnh thuộc đơn khác.");
        db.update("insert into order_reference_revision_links(revision_id,file_id) values(?,?) on conflict do nothing",sid,file);
      }
      db.queryForList("select odms_project_checklist(?)",sid);
    }
}
