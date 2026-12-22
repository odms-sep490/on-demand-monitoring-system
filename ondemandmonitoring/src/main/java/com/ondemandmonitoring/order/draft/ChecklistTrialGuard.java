package com.ondemandmonitoring.order.draft;

import org.springframework.jdbc.core.JdbcTemplate;

final class ChecklistTrialGuard {
  private ChecklistTrialGuard() {}

  static boolean enabled(JdbcTemplate db) {
    return Boolean.TRUE.equals(db.queryForObject("""
        select current_database() like 'odms%copy%'
           and exists (select from pg_class t join pg_class o on o.relnamespace=t.relnamespace
                       where o.oid='orders'::regclass and t.oid=to_regclass('order_checklist_trial_handoffs'))
           and not exists (select from pg_constraint
                           where conrelid='orders'::regclass and conname='odms_live_order')
        """, Boolean.class));
  }
}
